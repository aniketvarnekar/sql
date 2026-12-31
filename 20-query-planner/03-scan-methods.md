# Scan Methods

Previous: [Reading EXPLAIN ANALYZE](02-reading-explain-analyze.md) | [Module 20 contents](README.md) | Next: [Join Algorithms](04-join-algorithms.md)

At the bottom of every plan, tables are read. There are four main ways of doing this, and each is the best in certain situations. Many people believe that `Index Scan` is good and `Seq Scan` is bad. This is wrong, and this chapter proves it with measurements.

**You will learn to:**

- distinguish between the four scan methods
- predict which one the planner will choose
- understand why the order of the rows matters
- recognise the trap with `ORDER BY` and `LIMIT`

## Four ways

![A sequential scan reads all pages in order. An index scan jumps. A bitmap scan reads the necessary pages in order. An index-only scan does not need the table.](images/scan-methods.svg)

*Figure 1. The same table, read in four ways.*

| Method | Procedure | Good for |
|---|---|---|
| `Seq Scan` | Read all pages, check each row | Small tables, or a large share of the rows |
| `Index Scan` | Search in the index, and fetch each row immediately | Few rows, or if the order of the index is needed |
| `Bitmap Heap Scan` | Collect all addresses first, sort them by page, and then read | A medium number of rows |
| `Index Only Scan` | Read only the index | All columns are in the index |

The planner decides anew for each value. The same query, with a different number of rows:

```sql
BEGIN;
CREATE INDEX oc ON large.orders (customer_id);
CREATE INDEX od ON large.orders (ordered_at);
EXPLAIN (COSTS OFF) SELECT sum(total) FROM large.orders WHERE order_id = 5;
EXPLAIN (COSTS OFF) SELECT sum(total) FROM large.orders WHERE customer_id <= 1000;
EXPLAIN (COSTS OFF) SELECT sum(total) FROM large.orders WHERE customer_id <= 80000;
EXPLAIN (COSTS OFF) SELECT count(customer_id) FROM large.orders WHERE customer_id <= 1000;
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
CREATE INDEX
                  QUERY PLAN
----------------------------------------------
 Aggregate
   ->  Index Scan using orders_pkey on orders
         Index Cond: (order_id = 5)
(3 rows)

                   QUERY PLAN
-------------------------------------------------
 Aggregate
   ->  Bitmap Heap Scan on orders
         Recheck Cond: (customer_id <= 1000)
         ->  Bitmap Index Scan on oc
               Index Cond: (customer_id <= 1000)
(5 rows)

               QUERY PLAN
----------------------------------------
 Aggregate
   ->  Seq Scan on orders
         Filter: (customer_id <= 80000)
(3 rows)

                QUERY PLAN
-------------------------------------------
 Aggregate
   ->  Index Only Scan using oc on orders
         Index Cond: (customer_id <= 1000)
(3 rows)

ROLLBACK
```

## Where is the limit?

I forced each method for different shares of the table, and measured the time. All pages were in memory:

| Share of rows | `Index Scan` | `Bitmap Heap Scan` | `Seq Scan` |
|---|---|---|---|
| 0.1% | **0.2 ms** | 0.4 ms | 29 ms |
| 1% | **3.7 ms** | 5.2 ms | 28 ms |
| 5% | 48 ms | **13 ms** | 31 ms |
| 10% | 53 ms | **18 ms** | 34 ms |
| 20% | 110 ms | **31 ms** | 45 ms |
| 40% | 221 ms | **43 ms** | 44 ms |

- The index scan is unbeatable with few rows. At 5%, it is already slower than reading everything.
- The bitmap scan reads each page only once, and is therefore good over a wide range.
- The sequential scan always takes about the same time. From some 40 to 60%, it is the best.

The exact limits depend on the width of the rows, the disk and the cache. Left to itself, the planner chose the bitmap scan in all six cases. So it was wrong twice by a small margin, and right in the four cases where it mattered.

## The order of the rows

The orders of a customer are scattered over the whole table. The orders of one day, on the other hand, are next to each other, as they were inserted in this order. This is a great advantage for an index scan. It then reads each page only once, and in sequence:

```sql
BEGIN;
CREATE INDEX od ON large.orders (ordered_at);
EXPLAIN (COSTS OFF) SELECT sum(total) FROM large.orders WHERE ordered_at < '2024-01-01';
EXPLAIN (COSTS OFF) SELECT sum(total) FROM large.orders WHERE ordered_at < '2025-06-01';
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
                                      QUERY PLAN
---------------------------------------------------------------------------------------
 Aggregate
   ->  Index Scan using od on orders
         Index Cond: (ordered_at < '2024-01-01 00:00:00+00'::timestamp with time zone)
(3 rows)

                                    QUERY PLAN
-----------------------------------------------------------------------------------
 Aggregate
   ->  Seq Scan on orders
         Filter: (ordered_at < '2025-06-01 00:00:00+00'::timestamp with time zone)
(3 rows)

ROLLBACK
```

The first condition applies to 35% of the rows. With `customer_id`, an index scan would be five times slower than a full scan at this share. Here it is the best choice.

The planner knows the difference from the `correlation` in the statistics, which you know from [BRIN indexes](../19-indexes/07-brin-and-hash-indexes.md#is-the-column-suitable). You can create such an order once with `CLUSTER table USING index`. This rewrites the table under a lock, and later changes gradually destroy the order again.

## Bitmap scans in detail

A bitmap scan always consists of at least two steps. The lower one collects addresses from the index, and the upper one reads the pages. Its strength is that it can **combine several indexes**:

```sql
BEGIN;
CREATE INDEX oc ON large.orders (customer_id);
CREATE INDEX ot ON large.orders (total);
EXPLAIN (COSTS OFF)
SELECT * FROM large.orders WHERE customer_id BETWEEN 1 AND 2000 AND total BETWEEN 100 AND 102;
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
CREATE INDEX
                                                         QUERY PLAN
----------------------------------------------------------------------------------------------------------------------------
 Bitmap Heap Scan on orders
   Recheck Cond: ((total >= '100'::numeric) AND (total <= '102'::numeric) AND (customer_id >= 1) AND (customer_id <= 2000))
   ->  BitmapAnd
         ->  Bitmap Index Scan on ot
               Index Cond: ((total >= '100'::numeric) AND (total <= '102'::numeric))
         ->  Bitmap Index Scan on oc
               Index Cond: ((customer_id >= 1) AND (customer_id <= 2000))
(7 rows)

ROLLBACK
```

It has two characteristics that you should know:

- **It loses the order.** The rows come in the order of the table. If you need `ORDER BY`, a `Sort` is added.
- **It needs memory.** If the bitmap does not fit into `work_mem`, PostgreSQL only remembers the page instead of the row (`lossy`), and has to check all rows of this page again. For 200,000 rows and only 64 kB of `work_mem`, I saw `Heap Blocks: exact=576 lossy=7758` and 744,497 rows checked in vain. The query took twice as long. This is what `Recheck Cond` is for.

## The trap with ORDER BY and LIMIT

If a query has a condition and a sort order with `LIMIT`, the planner has two options:

1. Find all matching rows, and sort them.
2. Go through an index in the *desired order*, check each row, and stop when there are enough.

The second is ideal if there are many matches. But the planner assumes that they are **evenly distributed**. An example with 51 matches in a million rows:

```text
EXPLAIN ANALYZE SELECT * FROM large.orders WHERE total = 5.55 ORDER BY ordered_at LIMIT 10;

 Limit  (cost=0.42..7219.44 rows=10 width=31) (actual time=1.949..36.445 rows=10.00 loops=1)
   Buffers: shared hit=1624 read=535
   ->  Index Scan using od on orders  (cost=0.42..36817.43 rows=51 width=31) (actual time=1.949..36.440 rows=10.00 loops=1)
         Filter: (total = 5.55)
         Rows Removed by Filter: 194785
```

It had to discard 194,785 rows in order to find ten. Here, the distribution really was even, and it worked as calculated. Had all matches been at the end of the table, it would have gone through nearly the whole table, row by row through the index.

You recognise the trap by a high `Rows Removed by Filter` below a `Limit`. The remedy is a [composite index](../19-indexes/02-composite-indexes-and-skip-scan.md#avoiding-a-sort) for condition and order: `(total, ordered_at)`. If this is not possible, you can prevent the use of the index for sorting with an expression: `ORDER BY ordered_at + interval '0'`.

## The setting random_page_cost

The planner assumes that a page at any place costs four times as much as the next one. On an SSD, the real difference is smaller. With a lower value, index scans become more attractive:

```sql
BEGIN;
CREATE INDEX oc ON large.orders (customer_id);
EXPLAIN (COSTS OFF) SELECT sum(total) FROM large.orders WHERE customer_id <= 60000;
SET LOCAL random_page_cost = 1.1;
EXPLAIN (COSTS OFF) SELECT sum(total) FROM large.orders WHERE customer_id <= 60000;
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
               QUERY PLAN
----------------------------------------
 Aggregate
   ->  Seq Scan on orders
         Filter: (customer_id <= 60000)
(3 rows)

SET
                 QUERY PLAN
--------------------------------------------
 Aggregate
   ->  Index Scan using oc on orders
         Index Cond: (customer_id <= 60000)
(3 rows)

ROLLBACK
```

In this case, the change is for the worse. With the default, the query took 52 ms. With 1.1, it took 352 ms, although all pages were in memory. So 1.1 is not simply "the right value for SSDs". The setting helps if the planner avoids index scans that would be faster. Change it on the basis of measurements with your own queries, first in one session, and then for the whole database.

## Other scans

| In the plan | Meaning |
|---|---|
| `Tid Scan` | Direct access by `ctid` |
| `Function Scan` | Rows from a function such as `generate_series` |
| `Values Scan` | Rows from a `VALUES` list |
| `CTE Scan` | Reads the stored result of a `MATERIALIZED` CTE |
| `Subquery Scan` | Result of a subquery that could not be merged |
| `Parallel Seq Scan` | Several processes share the table ([Chapter 6](06-sorting-memory-and-parallelism.md)) |
| `Foreign Scan` | Data from another server ([Module 26](../26-scaling-and-ecosystem/03-foreign-data-wrappers.md)) |
| `Append` | Several inputs one after the other: partitions, `UNION ALL` |

## Differences in other databases

- **MySQL (InnoDB)**: the primary key *is* the table. `ALL` in the plan means a full scan, `ref` and `range` are index access, and `Using index` is an index-only scan. A step similar to the bitmap scan is called *multi-range read*.
- **SQL Server**: *Clustered Index Scan*, *Index Seek* and *Key Lookup*.
- **Oracle**: *Table Access Full*, *Index Range Scan* and *Table Access by Index Rowid*. Bitmaps exist there also as a separate index type.

## Common mistakes

- **Regarding `Seq Scan` as an error in principle.**
- **Setting `enable_seqscan = off`** instead of looking for the reason.
- **Overlooking a high `Rows Removed by Filter`** with an index scan. The index is then used, but does not fit.
- **Adopting `random_page_cost = 1.1` without testing.**
- **Expecting a bitmap scan to return sorted rows.**

## Interview questions

<details>
<summary><strong>1. When is a sequential scan better than an index scan?</strong></summary>

If a large share of the rows is needed, or the table is small. An index scan reads the pages in any order, and possibly several times. A sequential scan reads each page once, and in sequence. If rows are scattered over the table, the limit is already at a few per cent.

</details>

<details>
<summary><strong>2. What is a bitmap scan?</strong></summary>

It first collects the addresses of all matches from one or several indexes, sorts them by page, and then reads each page only once. It lies between an index scan and a sequential scan, and can combine several indexes with `AND` and `OR`. The order of the index is lost.

</details>

<details>
<summary><strong>3. Why can a query with <code>LIMIT 10</code> be slower than the same without <code>LIMIT</code>?</strong></summary>

With `LIMIT`, the planner often chooses an index in the desired order, and hopes to find ten matches soon. If the matches are rare or all at the end, it has to check a very large number of rows. Without `LIMIT`, it would have used the index for the condition. A composite index solves the problem.

</details>

<details>
<summary><strong>4. What does the physical order of rows have to do with the speed of an index?</strong></summary>

If the rows follow the order of the index, neighbouring entries are in the same pages, and few pages are read. If they are scattered, nearly every entry needs a different page. PostgreSQL stores this as correlation, and takes it into account in the cost.

</details>

## Exercises

**1.** Which scan do you expect for these queries on `large.customers` (primary key only)? (a) `WHERE customer_id = 7`, (b) `WHERE city = 'Paris'`, (c) `SELECT count(*)`, (d) `SELECT customer_id ... WHERE customer_id < 100`

<details>
<summary>Show answer</summary>

(a) `Index Scan`. (b) `Seq Scan`, as there is no index on `city`. (c) `Seq Scan` or `Index Only Scan` on the primary key, whichever is cheaper. (d) `Index Only Scan`.

```sql
EXPLAIN (COSTS OFF) SELECT count(*) FROM large.customers;
EXPLAIN (COSTS OFF) SELECT customer_id FROM large.customers WHERE customer_id < 100;
```

```text
         QUERY PLAN
-----------------------------
 Aggregate
   ->  Seq Scan on customers
(2 rows)

                    QUERY PLAN
---------------------------------------------------
 Index Only Scan using customers_pkey on customers
   Index Cond: (customer_id < 100)
(2 rows)
```

</details>

**2.** An `Index Scan` shows `rows=12` and `Rows Removed by Filter: 480000`. What is wrong?

<details>
<summary>Show answer</summary>

The index leads to 480,012 rows, of which nearly all are discarded. The condition under `Filter` is the selective one, but is not in the index. Create an index that begins with this column, or add it as a further column.

</details>

**3.** `cities` has 200 rows, and an index on `name`. `EXPLAIN SELECT * FROM cities WHERE name = 'Paris'` shows a `Seq Scan`. Is this a problem?

<details>
<summary>Show answer</summary>

No. 200 rows fit into two or three pages. An index scan would have to read at least one page of the index and one of the table, so nothing would be gained.

</details>

## Summary

- `Seq Scan` for large shares, `Index Scan` for few rows, `Bitmap Heap Scan` in between, and `Index Only Scan` if the index is enough.
- If the rows follow the order of the index, an index scan is good even for large shares.
- Bitmap scans can combine indexes, but lose the order.
- With `ORDER BY` and `LIMIT`, watch out for many removed rows.
- `random_page_cost` influences the choice. Test before you change it.

---

Previous: [Reading EXPLAIN ANALYZE](02-reading-explain-analyze.md) | [Module 20 contents](README.md) | Next: [Join Algorithms](04-join-algorithms.md)
