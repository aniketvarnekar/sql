# B-tree Structure

Previous: [The Write-Ahead Log and Checkpoints](../18-storage-internals/06-write-ahead-log-and-checkpoints.md) | [Module 19 contents](README.md) | Next: [Composite Indexes and Skip Scan](02-composite-indexes-and-skip-scan.md)

Without an index, the database must read a table from beginning to end to find one row. An index is a second, sorted structure that leads directly to the right place, like the index at the back of a book. The right index often makes a query a thousand times faster, and no other measure comes close to this. This chapter covers the B-tree, the type that you will use in nine out of ten cases.

**You will learn to:**

- explain how a search in a B-tree works
- recognise which conditions can use a B-tree
- understand why the database sometimes ignores an index
- estimate the price of an index
- decide which columns to index

## The practice tables

The bookstore has 14 orders. At this size, no index is worthwhile. For this module, load three larger tables, which takes a few seconds:

```bash
docker compose up -d --wait
docker compose exec db psql -q -U student -d bookstore -f /performance/large-tables.sql
```

They are in a schema of their own, and do not touch the bookstore:

| Table | Rows | Contents |
|---|---|---|
| `large.orders` | 1,000,000 | `order_id`, `customer_id`, `status`, `ordered_at`, `total` |
| `large.customers` | 100,000 | `customer_id`, `email`, `city`, `joined_on` |
| `large.products` | 100,000 | `product_id`, `name`, `tags` (array), `attributes` (`jsonb`) |

Each customer has 10 orders. 94.5% of the orders are `delivered`, and only 1% are `pending`. Apart from the primary keys, there are no indexes. In the examples, each one is created in a transaction and then rolled back.

> [!NOTE]
> If the folder `/performance` is not found, your container is older than the entry in `docker-compose.yml`. The first command above creates it again, and your data is kept.

## With and without an index

`EXPLAIN` shows how PostgreSQL will execute a query. [Module 20](../20-query-planner/02-reading-explain-analyze.md) covers it in detail. For now, you need only a few terms:

```sql
EXPLAIN (COSTS OFF) SELECT * FROM large.orders WHERE customer_id = 4711;

BEGIN;
CREATE INDEX orders_customer_id_idx ON large.orders (customer_id);
EXPLAIN (COSTS OFF) SELECT * FROM large.orders WHERE customer_id = 4711;
ROLLBACK;
```

```text
           QUERY PLAN
--------------------------------
 Seq Scan on orders
   Filter: (customer_id = 4711)
(2 rows)

BEGIN
CREATE INDEX
                    QUERY PLAN
---------------------------------------------------
 Bitmap Heap Scan on orders
   Recheck Cond: (customer_id = 4711)
   ->  Bitmap Index Scan on orders_customer_id_idx
         Index Cond: (customer_id = 4711)
(4 rows)

ROLLBACK
```

| In the plan | Meaning |
|---|---|
| `Seq Scan` | Reads the whole table |
| `Index Scan` | Looks up in the index, and fetches each row from the table |
| `Bitmap Index Scan` and `Bitmap Heap Scan` | First collects all addresses from the index, and then reads the pages of the table in order |
| `Index Only Scan` | Reads only the index ([Chapter 3](03-covering-indexes-and-index-only-scans.md)) |
| `Index Cond` | The condition that was used for searching in the index |
| `Filter` | A condition that is checked afterwards for each row |

For this query, I measured:

| | Pages read | Time |
|---|---|---|
| Without index | 8,334 | 30 ms |
| With index | 13 | 0.6 ms |

## How a B-tree works

![The search leads from the root through an inner page to a leaf page, and from there to the table.](images/b-tree.svg)

*Figure 1. A B-tree is a tree of pages. In each page, the entries are sorted.*

- The **leaf pages** contain every value in sorted order, with the address of the row (`ctid`).
- The **pages above** contain only signposts: from this value on, go to that page.
- A search starts at the root, and goes down one page per level.

Each page has room for hundreds of entries, so the tree is very flat. This is the index of the primary key of a million orders:

```sql
BEGIN;
CREATE EXTENSION pageinspect;
SELECT level AS levels_above_the_leaves FROM bt_metap('large.orders_pkey');

SELECT CASE type WHEN 'r' THEN 'root' WHEN 'i' THEN 'inner' ELSE 'leaf' END AS kind,
       count(*) AS pages,
       round(avg(live_items)) AS entries_per_page
FROM generate_series(1, pg_relation_size('large.orders_pkey') / 8192 - 1) AS page,
     bt_page_stats('large.orders_pkey', page)
GROUP BY type
ORDER BY count(*);
ROLLBACK;
```

```text
BEGIN
CREATE EXTENSION
 levels_above_the_leaves
-------------------------
                       2
(1 row)

 kind  | pages | entries_per_page
-------+-------+------------------
 root  |     1 |               10
 inner |    10 |              274
 leaf  |  2733 |              367
(3 rows)

ROLLBACK
```

Three pages lead to any of the million entries. With this number of entries per page, three levels are enough for some 27 million rows, and four for several billion. **The time for a search therefore hardly grows with the table.** This is the real strength of the B-tree.

## What a B-tree can do

Everything follows from the fact that the entries are sorted:

| Condition or clause | Can use the index on `x`? |
|---|---|
| `x = 5`, `x IN (5, 7)` | Yes |
| `x > 5`, `x BETWEEN 5 AND 9` | Yes: find the beginning, and then read on |
| `x IS NULL`, `x IS NOT NULL` | Yes |
| `ORDER BY x`, `ORDER BY x DESC` | Yes, forwards or backwards, without sorting |
| `min(x)`, `max(x)` | Yes, one entry is enough |
| `x LIKE 'abc%'` | Only with a suitable [operator class](04-partial-and-expression-indexes.md#like-and-operator-classes) |
| `x LIKE '%abc'` | No. Use [trigrams](../17-json-and-text-search/05-fuzzy-search-with-trigrams.md#like-with-a-leading-percent-sign) |
| `x <> 5` | No. Nearly all rows match |
| `x + 1 = 5`, `lower(x) = 'a'` | No, the index contains `x` and not the result ([Chapter 4](04-partial-and-expression-indexes.md)) |

```sql
BEGIN;
CREATE INDEX ON large.orders (customer_id);
EXPLAIN (COSTS OFF) SELECT * FROM large.orders WHERE customer_id = 5 - 1;
EXPLAIN (COSTS OFF) SELECT * FROM large.orders WHERE customer_id + 1 = 5;
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
                    QUERY PLAN
---------------------------------------------------
 Bitmap Heap Scan on orders
   Recheck Cond: (customer_id = 4)
   ->  Bitmap Index Scan on orders_customer_id_idx
         Index Cond: (customer_id = 4)
(4 rows)

            QUERY PLAN
-----------------------------------
 Seq Scan on orders
   Filter: ((customer_id + 1) = 5)
(2 rows)

ROLLBACK
```

Both conditions mean the same to you. But only in the first is the column alone on one side.

### Sorting

`ORDER BY ... LIMIT` benefits especially, because the database can stop after a few entries:

```sql
EXPLAIN (COSTS OFF) SELECT * FROM large.orders ORDER BY ordered_at DESC LIMIT 10;

BEGIN;
CREATE INDEX ON large.orders (ordered_at);
EXPLAIN (COSTS OFF) SELECT * FROM large.orders ORDER BY ordered_at DESC LIMIT 10;
ROLLBACK;
```

```text
            QUERY PLAN
-----------------------------------
 Limit
   ->  Sort
         Sort Key: ordered_at DESC
         ->  Seq Scan on orders
(4 rows)

BEGIN
CREATE INDEX
                           QUERY PLAN
-----------------------------------------------------------------
 Limit
   ->  Index Scan Backward using orders_ordered_at_idx on orders
(2 rows)

ROLLBACK
```

In the second plan, there is no `Sort`. Four pages were enough, instead of the whole table.

## Why is my index not used?

Sometimes there is a suitable index, and the plan still shows `Seq Scan`. In most cases, the database is right:

```sql
BEGIN;
CREATE INDEX ON large.orders (customer_id);
EXPLAIN (COSTS OFF) SELECT * FROM large.orders WHERE customer_id < 1000;
EXPLAIN (COSTS OFF) SELECT * FROM large.orders WHERE customer_id > 50000;
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
                    QUERY PLAN
---------------------------------------------------
 Bitmap Heap Scan on orders
   Recheck Cond: (customer_id < 1000)
   ->  Bitmap Index Scan on orders_customer_id_idx
         Index Cond: (customer_id < 1000)
(4 rows)

           QUERY PLAN
---------------------------------
 Seq Scan on orders
   Filter: (customer_id > 50000)
(2 rows)

ROLLBACK
```

The second condition applies to half the table. To fetch 500,000 rows one by one, the database would have to jump to and fro between the pages of the table. Reading everything once is faster. The proportion of rows that a condition selects is called its **selectivity**. An index is worthwhile if this proportion is small. There is no fixed limit. It depends on the width of the rows, their order in the table, and the kind of scan. For this table, the full scan wins at somewhere between 40 and 60%. If each row were fetched singly, it would already win at under 5%. [Module 20](../20-query-planner/03-scan-methods.md) contains the measurements.

Check in this order:

1. **Is the table small?** With a few pages, reading everything is always fastest.
2. **Does the condition select many rows?** Then the index does not help.
3. **Is the column inside a function or a calculation?** Then rewrite the condition.
4. **Do the types match?** `WHERE customer_id = 4711.0` converts the column to `numeric`, and the index is useless.
5. **Are the statistics out of date?** Run `ANALYZE` on the table ([Module 20](../20-query-planner/05-statistics-and-row-estimates.md#cause-3-outdated-statistics)).

## The price

An index is not free. Each `INSERT` must add an entry to every index, in the right place. I inserted 300,000 rows into a table with six integer columns:

| Number of indexes | Time |
|---|---|
| 0 | 0.14 s |
| 1 | 0.28 s |
| 3 | 1.15 s |
| 6 | 2.10 s |

With six indexes, inserting took 15 times as long, and the indexes were three times as large as the table itself (49 MB and 15 MB). Added to this are more [WAL](../18-storage-internals/06-write-ahead-log-and-checkpoints.md), more work for vacuum, and fewer [HOT updates](../18-storage-internals/04-hot-updates-and-fillfactor.md).

So every index needs a reason. The reason is a query that is executed often, or that has to be fast.

## Which columns?

```mermaid
flowchart TD
    A["Column in a frequent<br/>WHERE, JOIN or ORDER BY?"] -->|no| B["No index"]
    A -->|yes| C{"Primary key or<br/>UNIQUE?"}
    C -->|yes| D["The index already exists"]
    C -->|no| E{"Does it select<br/>few rows?"}
    E -->|yes| F["Create an index"]
    E -->|no| G["Combine it with other columns,<br/>or index only the rare values"]
```

- **Primary key and `UNIQUE`** create their index themselves. Do not add a second one.
- **Foreign keys** do not get an index automatically. They nearly always need one, for two reasons. You often join by them, and when a row is deleted in the referenced table, PostgreSQL must look for references to it.

I measured the second reason. I deleted 10 customers without orders. The table with the foreign key had a million rows:

| | Time for the check |
|---|---|
| Without index on the foreign key | 290 ms |
| With index | 0.3 ms |

Without the index, the whole table is read once for each deleted customer.

- **A column with few different values**, such as `status` or a `boolean`, is rarely useful on its own. The exception is searching for a rare value. For this, a [partial index](04-partial-and-expression-indexes.md) is better.

## Equal values

If a value occurs often, the index stores it once with a list of addresses (*deduplication*). The index on `status` for a million orders therefore needs only 6.9 MB. Without this technique, it would be 30 MB.

## Differences in other databases

- **MySQL (InnoDB)** stores the whole table in the B-tree of the primary key. All other indexes contain the primary key instead of an address, so that a search needs two steps. Foreign keys are given an index automatically.
- **SQL Server** has one *clustered* index per table, which determines the order of the rows, and any number of *non-clustered* ones.
- **Oracle** uses B-trees too, but does not store rows whose indexed columns are all `NULL`. `IS NULL` therefore cannot use such an index.

## Common mistakes

- **Indexing every column.**
- **Forgetting foreign keys.**
- **A second index on the primary key.**
- **Functions around the column** in the condition.
- **Testing with an almost empty table**, and concluding from this that the index does not work.

## Interview questions

<details>
<summary><strong>1. How does a B-tree index work?</strong></summary>

It is a balanced tree of pages. The leaves contain all values in sorted order, with the address of the row. The levels above lead to the right leaf. As each page has hundreds of entries, three or four levels are enough for hundreds of millions of rows. It supports equality, ranges and sorting.

</details>

<details>
<summary><strong>2. Why might the database not use an existing index?</strong></summary>

Because the condition selects too many rows, the table is small, the column is inside an expression, the types do not match, the leading column of the index is missing, or the statistics are out of date. In the first two cases, a full scan really is faster.

</details>

<details>
<summary><strong>3. What are the disadvantages of indexes?</strong></summary>

They slow down inserts, and updates and deletes to some extent, occupy disk space and memory, create additional WAL, and have to be maintained by vacuum. An index on a frequently changed column also prevents HOT updates.

</details>

<details>
<summary><strong>4. Should you index foreign keys?</strong></summary>

Nearly always. PostgreSQL does not do it automatically. Without the index, joins from the parent table are slow, and each deletion or key change in the parent table reads the whole child table. It is unnecessary only if the child table is small, or parents are never deleted and never joined.

</details>

## Exercises

**1.** Which of these queries can use an index on `large.orders (ordered_at)`? (a) `WHERE ordered_at >= '2024-06-01'`, (b) `WHERE extract(year FROM ordered_at) = 2024`, (c) `ORDER BY ordered_at LIMIT 5`, (d) `SELECT max(ordered_at)`

<details>
<summary>Show answer</summary>

(a), (c) and (d). In (b), the column is inside a function. Write it as a range: `ordered_at >= '2024-01-01' AND ordered_at < '2025-01-01'`.

</details>

**2.** Check (b) and its rewritten version with `EXPLAIN` for one day in place of a year.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE INDEX ON large.orders (ordered_at);
EXPLAIN (COSTS OFF) SELECT * FROM large.orders WHERE ordered_at::date = '2024-06-01';
EXPLAIN (COSTS OFF) SELECT * FROM large.orders WHERE ordered_at >= '2024-06-01' AND ordered_at < '2024-06-02';
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
                     QUERY PLAN
-----------------------------------------------------
 Seq Scan on orders
   Filter: ((ordered_at)::date = '2024-06-01'::date)
(2 rows)

                                                                        QUERY PLAN
----------------------------------------------------------------------------------------------------------------------------------------------------------
 Index Scan using orders_ordered_at_idx on orders
   Index Cond: ((ordered_at >= '2024-06-01 00:00:00+00'::timestamp with time zone) AND (ordered_at < '2024-06-02 00:00:00+00'::timestamp with time zone))
(2 rows)

ROLLBACK
```

</details>

**3.** Find all foreign keys in the bookstore whose first column is not the first column of any index.

<details>
<summary>Show answer</summary>

```sql
SELECT c.conrelid::regclass AS table_name, a.attname AS column_name
FROM pg_constraint AS c
JOIN pg_attribute AS a ON a.attrelid = c.conrelid AND a.attnum = c.conkey[1]
WHERE c.contype = 'f'
  AND c.connamespace = 'public'::regnamespace
  AND NOT EXISTS (
      SELECT 1
      FROM pg_index AS i
      WHERE i.indrelid = c.conrelid AND i.indkey[0] = c.conkey[1]
  )
ORDER BY 1, 2;
```

```text
   table_name    | column_name
-----------------+-------------
 categories      | parent_id
 books           | category_id
 book_authors    | author_id
 orders          | customer_id
 order_items     | book_id
 payments        | order_id
 reviews         | customer_id
 employees       | manager_id
 stock_movements | book_id
 stock_movements | order_id
(10 rows)
```

In a database with 14 orders, this does no harm. In a real shop, these would be the first indexes to create.

</details>

## Summary

- A B-tree is sorted and flat. A search reads three or four pages, even in very large tables.
- It helps with equality, ranges, sorting, `min` and `max`, if the column stands alone.
- If a condition selects many rows, a full scan is faster, and the database chooses it.
- Each index makes writing more expensive. It needs a query as its reason.
- Index your foreign keys.

---

Previous: [The Write-Ahead Log and Checkpoints](../18-storage-internals/06-write-ahead-log-and-checkpoints.md) | [Module 19 contents](README.md) | Next: [Composite Indexes and Skip Scan](02-composite-indexes-and-skip-scan.md)
