# Join Algorithms

Previous: [Scan Methods](03-scan-methods.md) | [Module 20 contents](README.md) | Next: [Statistics and Row Estimates](05-statistics-and-row-estimates.md)

You write `JOIN`, and the database has three completely different methods to choose from. If the choice is right, joining a million rows takes a fraction of a second. If it is wrong, the same query runs for hours. This chapter explains how the three work, and how you can tell from a plan whether the choice was right.

**You will learn to:**

- explain nested loop, hash join and merge join
- predict which one is suitable
- recognise a nested loop that has got out of control
- understand semi joins, anti joins and `Memoize` in plans

## Three methods

![A nested loop searches for each row. A hash join builds a table in memory. A merge join goes through two sorted inputs in parallel.](images/join-algorithms.svg)

*Figure 1. The three algorithms with the same data.*

### Nested loop

For each row of the outer side, the inner side is searched. With an index on the inner side, this is ideal for few rows:

```sql
BEGIN;
CREATE INDEX oc ON large.orders (customer_id);
EXPLAIN (ANALYZE, COSTS OFF, TIMING OFF, SUMMARY OFF, BUFFERS OFF)
SELECT o.order_id, o.total
FROM large.customers AS c
JOIN large.orders AS o ON o.customer_id = c.customer_id
WHERE c.email = 'user4711@example.com';
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
                           QUERY PLAN
-----------------------------------------------------------------
 Nested Loop (actual rows=10.00 loops=1)
   ->  Seq Scan on customers c (actual rows=1.00 loops=1)
         Filter: (email = 'user4711@example.com'::text)
         Rows Removed by Filter: 99999
   ->  Bitmap Heap Scan on orders o (actual rows=10.00 loops=1)
         Recheck Cond: (c.customer_id = customer_id)
         Heap Blocks: exact=10
         ->  Bitmap Index Scan on oc (actual rows=10.00 loops=1)
               Index Cond: (customer_id = c.customer_id)
               Index Searches: 1
(10 rows)

ROLLBACK
```

The upper of the two inputs is the *outer* one. The lower, *inner* one is executed again for each row (`loops`). The effort is therefore: outer rows × cost of one search.

### Hash join

PostgreSQL reads the smaller side, and builds a **hash table** from it in memory. Then it reads the larger side once, and looks up each row in the table. No index is needed:

```sql
EXPLAIN (COSTS OFF)
SELECT c.city, count(*)
FROM large.customers AS c
JOIN large.orders AS o ON o.customer_id = c.customer_id
GROUP BY c.city;
```

```text
                     QUERY PLAN
----------------------------------------------------
 HashAggregate
   Group Key: c.city
   ->  Hash Join
         Hash Cond: (o.customer_id = c.customer_id)
         ->  Seq Scan on orders o
         ->  Hash
               ->  Seq Scan on customers c
(7 rows)
```

The input under `Hash` is the one from which the table is built. Both sides are read only once. This makes it the best method for large amounts. It needs two things: a condition with `=`, and enough memory. If the hash table does not fit into memory, it is divided into *batches* and partly written to disk ([Chapter 6](06-sorting-memory-and-parallelism.md)).

### Merge join

Both sides are sorted by the join column, and are then gone through in parallel, like two sorted card indexes. If an index already delivers the order, no sorting is necessary:

```sql
BEGIN;
CREATE INDEX oc ON large.orders (customer_id);
EXPLAIN (COSTS OFF)
SELECT c.customer_id, c.email, o.total
FROM large.customers AS c
JOIN large.orders AS o ON o.customer_id = c.customer_id
ORDER BY c.customer_id
LIMIT 100;
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
                         QUERY PLAN
------------------------------------------------------------
 Limit
   ->  Merge Join
         Merge Cond: (c.customer_id = o.customer_id)
         ->  Index Scan using customers_pkey on customers c
         ->  Index Scan using oc on orders o
(5 rows)

ROLLBACK
```

Its result is also sorted, which helps with a following `ORDER BY`, `GROUP BY` or further merge join. You will see it more rarely than the other two.

## Comparison

| | Nested loop | Hash join | Merge join |
|---|---|---|---|
| Good for | Few outer rows, index inside | Many rows, no index | Both sides already sorted |
| Conditions | Any, including `<`, `LIKE`, `&&` | Only `=` | Practically only `=` |
| Memory | Hardly any | Hash table of the smaller side | For sorting, if necessary |
| First row | Immediately | After the hash table has been built | After sorting |
| Danger | Many outer rows | Too little memory | Large sorts |

I forced each method, and measured with an index on `large.orders (customer_id)`:

| Customers joined | Nested loop | Hash join | Merge join |
|---|---|---|---|
| 1 | 7 ms | 37 ms | **3 ms** |
| 100 | 7 ms | 39 ms | **6 ms** |
| 10,000 | **42 ms** | 53 ms | 80 ms |
| 100,000 (all) | 341 ms | **167 ms** | 756 ms |

For the nested loop, some 5 ms are for reading the customers. The merge join was so fast in the first two rows because these customers had the smallest ids, so it could stop early.

Even with all rows, the nested loop was only twice as slow here. The reason is that the index and all pages were in memory. **Without an index, or with pages on the disk, the difference is dramatic.**

## When a nested loop gets out of control

If there is no index on the inner side, the *whole inner table* is read for each outer row. This is harmless with one outer row, and a disaster with thousands. For large tables, no planner chooses this knowingly. It happens when the estimate is wrong:

```text
 Nested Loop  (cost=0.00..1184.01 rows=1 width=0) (actual time=0.017..981.771 rows=1000.00 loops=1)
   Join Filter: (s.shop_id = t.shop_id)
   Rows Removed by Join Filter: 999000
   ->  Seq Scan on shops s  (cost=0.00..592.00 rows=1 width=4) (actual time=0.012..1.290 rows=1000.00 loops=1)
   ->  Seq Scan on staff t  (cost=0.00..592.00 rows=1 width=4) (actual time=0.001..0.935 rows=1000.00 loops=1000)
```

The planner expected `rows=1` on both sides, and got 1,000. The inner scan was executed 1,000 times. With correct estimates, the same query takes a few milliseconds. The [next chapter](05-statistics-and-row-estimates.md#an-expensive-error) shows how to repair it.

Look out for this pattern:

- `Nested Loop` with a high `loops` value on the inner side
- a `Seq Scan` on the inner side
- `Join Filter` with many `Rows Removed by Join Filter`
- an estimate of `rows=1` that is far from the actual value

## Conditions without equality

If the condition contains no `=`, only the nested loop is possible:

```sql
EXPLAIN (COSTS OFF) SELECT a.title, b.title FROM books AS a JOIN books AS b ON a.price < b.price;
```

```text
             QUERY PLAN
------------------------------------
 Nested Loop
   Join Filter: (a.price < b.price)
   ->  Seq Scan on books a
   ->  Materialize
         ->  Seq Scan on books b
(5 rows)
```

`Materialize` means that the inner side is kept in memory, and does not have to be read again each time. Nevertheless, all combinations are checked: with 10,000 rows on each side, 100 million. So add an equality if you can. For overlaps of periods, a [GiST index](../19-indexes/06-gist-and-sp-gist-indexes.md) on the inner side helps.

A frequent cause is a condition with `OR`: `ON a.x = b.x OR a.y = b.y`. Neither a hash join nor a merge join can use this. Two joins, combined with `UNION`, are usually much faster ([Module 21](../21-query-tuning/02-query-rewriting.md#or-across-two-tables)).

## Semi and anti joins

`EXISTS` and `IN` only ask *whether* there is a match. For this, there are variants of all three methods ([Module 7](../07-joins/05-semi-and-anti-joins.md)):

```sql
EXPLAIN (COSTS OFF)
SELECT * FROM large.customers AS c
WHERE EXISTS (SELECT 1 FROM large.orders AS o WHERE o.customer_id = c.customer_id AND o.total > 199);

EXPLAIN (COSTS OFF)
SELECT * FROM large.customers AS c
WHERE NOT EXISTS (SELECT 1 FROM large.orders AS o WHERE o.customer_id = c.customer_id);

EXPLAIN (COSTS OFF)
SELECT * FROM large.customers AS c
WHERE c.customer_id NOT IN (SELECT o.customer_id FROM large.orders AS o);
```

```text
                   QUERY PLAN
------------------------------------------------
 Hash Semi Join
   Hash Cond: (c.customer_id = o.customer_id)
   ->  Seq Scan on customers c
   ->  Hash
         ->  Seq Scan on orders o
               Filter: (total > '199'::numeric)
(6 rows)

                  QUERY PLAN
----------------------------------------------
 Hash Anti Join
   Hash Cond: (c.customer_id = o.customer_id)
   ->  Seq Scan on customers c
   ->  Hash
         ->  Seq Scan on orders o
(5 rows)

                       QUERY PLAN
--------------------------------------------------------
 Seq Scan on customers c
   Filter: (NOT (ANY (customer_id = (SubPlan 1).col1)))
   SubPlan 1
     ->  Materialize
           ->  Seq Scan on orders o
(5 rows)
```

The first two are efficient joins. The third is not. `NOT IN` has a [special rule for `NULL`](../08-subqueries-ctes-and-set-operations/03-exists-in-any-and-all.md), and version 18 cannot convert it into an anti join. If the list is too large for memory, it is searched from the beginning for each customer, until a match is found. For only 1,000 customers, this took 1.0 second, so for all 100,000 it would take about a minute and a half. `NOT EXISTS` needed 0.11 seconds for all of them. A customer without orders makes it even worse, because the whole list then has to be searched. Use `NOT EXISTS`. (With a small list, the plan shows `hashed SubPlan`, and is fast. But lists grow.)

## Memoize

If the same value occurs many times on the outer side, the same search would be repeated on the inner side. `Memoize` keeps the results:

```sql
CREATE TEMP TABLE visits AS SELECT 1 + (n % 50) * 1999 AS customer_id FROM generate_series(1, 2000) AS n;
ANALYZE visits;
EXPLAIN (ANALYZE, COSTS OFF, TIMING OFF, SUMMARY OFF, BUFFERS OFF)
SELECT count(c.city) FROM visits AS v JOIN large.customers AS c ON c.customer_id = v.customer_id;
```

```text
SELECT 2000
ANALYZE
                                          QUERY PLAN
----------------------------------------------------------------------------------------------
 Aggregate (actual rows=1.00 loops=1)
   ->  Nested Loop (actual rows=2000.00 loops=1)
         ->  Seq Scan on visits v (actual rows=2000.00 loops=1)
         ->  Memoize (actual rows=1.00 loops=2000)
               Cache Key: v.customer_id
               Cache Mode: logical
               Hits: 1950  Misses: 50  Evictions: 0  Overflows: 0  Memory Usage: 6kB
               ->  Index Scan using customers_pkey on customers c (actual rows=1.00 loops=50)
                     Index Cond: (customer_id = v.customer_id)
                     Index Searches: 50
(10 rows)
```

Only 50 of 2,000 searches were carried out. The other 1,950 were answered from the cache (`Hits`).

## The order

With several tables, the best order is usually the one that reduces the number of rows as early as possible. As a reader of a plan, ask yourself at each step: do the rows become fewer or more? If a join in the middle produces millions of rows that a later step discards again, a condition or a better estimate is missing.

```mermaid
flowchart TD
    A["How many rows on<br/>the outer side?"] -->|few| B{"Index on the join<br/>column inside?"}
    B -->|yes| C["Nested loop"]
    B -->|no| D["Create an index?<br/>Otherwise hash join"]
    A -->|many| E{"Both sides<br/>already sorted?"}
    E -->|yes| F["Merge join"]
    E -->|no| G["Hash join"]
```

What you can do for good joins:

1. Index foreign keys.
2. Use the same type on both sides. `integer = text` is not possible, and `integer = numeric` prevents the use of the index.
3. Keep statistics up to date.
4. Filter early, and ask only for the necessary columns, so that hash tables remain small.

## Differences in other databases

- **MySQL** knew only the nested loop for a long time. Since version 8.0.18, there is a hash join, which is used mainly without an index. A merge join does not exist.
- **SQL Server** and **Oracle** have all three. SQL Server can decide between nested loop and hash join during execution (*adaptive join*).
- **SQLite** has only the nested loop, with automatically created temporary indexes if necessary.

## Common mistakes

- **Joining by a foreign key without an index**, for few outer rows.
- **`NOT IN` with a large subquery.**
- **`OR` in the join condition.**
- **Functions around the join column**, such as `lower(a.email) = lower(b.email)`, without a suitable expression index.
- **Regarding a nested loop as bad in principle.** With few rows, it is the best method.

## Interview questions

<details>
<summary><strong>1. Explain the three join algorithms.</strong></summary>

A nested loop searches the inner side for each outer row. It is good with few outer rows and an index. A hash join builds a hash table from the smaller side, and checks each row of the larger one against it. It is good for large, unsorted amounts and needs equality. A merge join goes through two sorted inputs in parallel, and is good if the order already exists.

</details>

<details>
<summary><strong>2. A query was fast for months, and has suddenly been taking minutes. The plan shows a nested loop. What do you suspect?</strong></summary>

A wrong estimate. The planner expects few outer rows, but there are many, for example because the statistics are out of date after a large import, or because conditions depend on each other. I compare estimated with actual rows, run `ANALYZE`, and check whether an index is missing on the inner side.

</details>

<details>
<summary><strong>3. Why can a hash join not process a condition such as <code>a.x &lt; b.x</code>?</strong></summary>

A hash function distributes values without any order. It can only find equal values. For comparisons of size, the only general method is to check all combinations with a nested loop, possibly supported by an index.

</details>

<details>
<summary><strong>4. From which side does PostgreSQL build the hash table?</strong></summary>

Preferably from the one that is estimated to be smaller, so that it fits into memory. If the estimate is wrong, and the side is in reality very large, several batches are created on the disk. In the plan, it is the input below the `Hash` node.

</details>

## Exercises

**1.** Which method do you expect? (a) One order with its 5 items, with an index. (b) All orders of the year with all customers. (c) Two tables joined by overlapping periods.

<details>
<summary>Show answer</summary>

(a) Nested loop. (b) Hash join. (c) Nested loop, if possible with a GiST index inside.

</details>

**2.** Check with `EXPLAIN` which method PostgreSQL uses for the bookstore's `orders` and `order_items`, for one order and for all orders.

<details>
<summary>Show answer</summary>

```sql
EXPLAIN (COSTS OFF)
SELECT * FROM orders AS o JOIN order_items AS i ON i.order_id = o.order_id WHERE o.order_id = 6;
EXPLAIN (COSTS OFF)
SELECT * FROM orders AS o JOIN order_items AS i ON i.order_id = o.order_id;
```

```text
           QUERY PLAN
---------------------------------
 Nested Loop
   ->  Seq Scan on orders o
         Filter: (order_id = 6)
   ->  Seq Scan on order_items i
         Filter: (order_id = 6)
(5 rows)

               QUERY PLAN
----------------------------------------
 Hash Join
   Hash Cond: (i.order_id = o.order_id)
   ->  Seq Scan on order_items i
   ->  Hash
         ->  Seq Scan on orders o
(5 rows)
```

Both tables fit into one page each. The planner therefore does not use any index.

</details>

**3.** A join has the condition `ON c.email = i.email OR c.phone = i.phone`, and takes forever. How do you rewrite it?

<details>
<summary>Show answer</summary>

Into two joins with one equality each, combined with `UNION`, which also removes the pairs that match in both ways:

```text
SELECT c.customer_id, i.import_id FROM customers AS c JOIN imports AS i ON c.email = i.email
UNION
SELECT c.customer_id, i.import_id FROM customers AS c JOIN imports AS i ON c.phone = i.phone;
```

Each part can now use a hash join.

</details>

## Summary

- Nested loop for few outer rows with an index, hash join for large amounts, merge join for sorted inputs.
- Only the nested loop can process conditions without `=`.
- A nested loop with an unexpected number of outer rows is the most frequent cause of extremely slow queries.
- Use `NOT EXISTS` instead of `NOT IN`.
- Index foreign keys, and keep the types the same.

---

Previous: [Scan Methods](03-scan-methods.md) | [Module 20 contents](README.md) | Next: [Statistics and Row Estimates](05-statistics-and-row-estimates.md)
