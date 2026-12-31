# Covering Indexes and Index-Only Scans

Previous: [Composite Indexes and Skip Scan](02-composite-indexes-and-skip-scan.md) | [Module 19 contents](README.md) | Next: [Partial and Expression Indexes](04-partial-and-expression-indexes.md)

An index quickly tells you *where* the rows are. After that, the database has to fetch each one from the table, and this is often the most expensive part. If the index already contains everything the query wants to know, this step is unnecessary. Such an index is called **covering**, and the access an **index-only scan**.

**You will learn to:**

- recognise when a query only needs the index
- add columns to an index with `INCLUDE`
- understand why vacuum is important for index-only scans
- decide when a covering index is worth its price

## The cost of the way to the table

The sum of all orders by 500 customers, 5,000 rows in total:

![Without a covering index, 4,494 table pages have to be read. With one, 23 index pages are enough.](images/covering-index.svg)

*Figure 1. The same query with two indexes.*

The orders of a customer are scattered over the whole table. For nearly every row, a different page has to be read. I measured 22.8 ms for the first way, and 0.65 ms for the second.

```sql
BEGIN;
CREATE INDEX ON large.orders (customer_id);
EXPLAIN (COSTS OFF)
SELECT sum(total) FROM large.orders WHERE customer_id BETWEEN 1 AND 500;
ROLLBACK;

BEGIN;
CREATE INDEX ON large.orders (customer_id) INCLUDE (total);
EXPLAIN (ANALYZE, COSTS OFF, TIMING OFF, SUMMARY OFF, BUFFERS OFF)
SELECT sum(total) FROM large.orders WHERE customer_id BETWEEN 1 AND 500;
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
                               QUERY PLAN
-------------------------------------------------------------------------
 Aggregate
   ->  Bitmap Heap Scan on orders
         Recheck Cond: ((customer_id >= 1) AND (customer_id <= 500))
         ->  Bitmap Index Scan on orders_customer_id_idx
               Index Cond: ((customer_id >= 1) AND (customer_id <= 500))
(5 rows)

ROLLBACK
BEGIN
CREATE INDEX
                                            QUERY PLAN
--------------------------------------------------------------------------------------------------
 Aggregate (actual rows=1.00 loops=1)
   ->  Index Only Scan using orders_customer_id_total_idx on orders (actual rows=5000.00 loops=1)
         Index Cond: ((customer_id >= 1) AND (customer_id <= 500))
         Heap Fetches: 0
         Index Searches: 1
(5 rows)

ROLLBACK
```

`Index Only Scan` and `Heap Fetches: 0` mean that the table was not needed at all.

## INCLUDE

There are two ways to add a column to an index:

| | `(customer_id, total)` | `(customer_id) INCLUDE (total)` |
|---|---|---|
| Sorted by `total` within a customer | Yes | No |
| Condition on `total` narrows the search | Yes | No, it is only checked |
| `total` in the upper levels of the tree | Possibly | No |
| Effect on `UNIQUE` | Applies to both columns together | Only `customer_id` must be unique |
| Types | Must be sortable | Any |

If you want to search or sort by the column, it belongs in the key. If it is only to be returned, use `INCLUDE`.

The last-but-one row is the most useful in practice. A unique index can carry further columns, without changing the rule:

```sql
BEGIN;
CREATE UNIQUE INDEX ON large.customers (email) INCLUDE (customer_id);
EXPLAIN (COSTS OFF)
SELECT customer_id FROM large.customers WHERE email = 'user500@example.com';
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
                             QUERY PLAN
--------------------------------------------------------------------
 Index Only Scan using customers_email_customer_id_idx on customers
   Index Cond: (email = 'user500@example.com'::text)
(2 rows)

ROLLBACK
```

This is a typical query when logging in: from the email address to the id.

## Which columns does the query need?

An index-only scan is possible only if **all** columns occur in the index, in every part of the query: `SELECT`, `WHERE`, `ORDER BY`, `GROUP BY`, `JOIN`. A single further column is enough to prevent it:

```sql
BEGIN;
CREATE INDEX ON large.orders (customer_id) INCLUDE (total);
EXPLAIN (COSTS OFF) SELECT order_id, total FROM large.orders WHERE customer_id = 4711;
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
                       QUERY PLAN
---------------------------------------------------------
 Bitmap Heap Scan on orders
   Recheck Cond: (customer_id = 4711)
   ->  Bitmap Index Scan on orders_customer_id_total_idx
         Index Cond: (customer_id = 4711)
(4 rows)

ROLLBACK
```

This is one more reason against `SELECT *`.

## Heap Fetches and vacuum

There is a catch. An index does not know which [row version](../18-storage-internals/02-mvcc-and-row-visibility.md) is visible to you, because `xmin` and `xmax` are only in the table. PostgreSQL therefore uses the **visibility map**: one bit per page of the table, which says "everything here is visible to everyone". Only if this bit is set can the visit to the table be skipped.

```mermaid
flowchart LR
    A["Entry in the index"] --> B{"Page marked as<br/>all-visible?"}
    B -->|yes| C["Use the value<br/>from the index"]
    B -->|no| D["Look up the row in the table<br/>(Heap Fetch)"]
```

Each change to a page deletes the bit, and `VACUUM` sets it again:

```sql
CREATE TEMP TABLE scores AS SELECT n AS player_id, n % 100 AS score FROM generate_series(1, 50000) AS n;
CREATE INDEX ON scores (player_id) INCLUDE (score);
VACUUM ANALYZE scores;
EXPLAIN (ANALYZE, COSTS OFF, TIMING OFF, SUMMARY OFF, BUFFERS OFF)
SELECT sum(score) FROM scores WHERE player_id <= 1000;

UPDATE scores SET score = score + 1 WHERE player_id <= 1000;
EXPLAIN (ANALYZE, COSTS OFF, TIMING OFF, SUMMARY OFF, BUFFERS OFF)
SELECT sum(score) FROM scores WHERE player_id <= 1000;

VACUUM scores;
EXPLAIN (ANALYZE, COSTS OFF, TIMING OFF, SUMMARY OFF, BUFFERS OFF)
SELECT sum(score) FROM scores WHERE player_id <= 1000;
```

```text
SELECT 50000
CREATE INDEX
VACUUM
                                           QUERY PLAN
------------------------------------------------------------------------------------------------
 Aggregate (actual rows=1.00 loops=1)
   ->  Index Only Scan using scores_player_id_score_idx on scores (actual rows=1000.00 loops=1)
         Index Cond: (player_id <= 1000)
         Heap Fetches: 0
         Index Searches: 1
(5 rows)

UPDATE 1000
                                           QUERY PLAN
------------------------------------------------------------------------------------------------
 Aggregate (actual rows=1.00 loops=1)
   ->  Index Only Scan using scores_player_id_score_idx on scores (actual rows=1000.00 loops=1)
         Index Cond: (player_id <= 1000)
         Heap Fetches: 2000
         Index Searches: 1
(5 rows)

VACUUM
                                           QUERY PLAN
------------------------------------------------------------------------------------------------
 Aggregate (actual rows=1.00 loops=1)
   ->  Index Only Scan using scores_player_id_score_idx on scores (actual rows=1000.00 loops=1)
         Index Cond: (player_id <= 1000)
         Heap Fetches: 0
         Index Searches: 1
(5 rows)
```

After the `UPDATE`, the plan still says `Index Only Scan`, but `Heap Fetches` gives it away. There are 2,000 of them for 1,000 rows, because the index contains the old and the new version of each row, and both have to be checked. For the larger example above, I carried out the same test:

| State | Pages read | Time |
|---|---|---|
| Freshly cleaned | 23 | 0.65 ms |
| After updating these rows | 10,032 | 14.7 ms |
| After `VACUUM` | 42 | 0.61 ms |

> [!TIP]
> If `Heap Fetches` is high, the table needs to be vacuumed more often. Lower `autovacuum_vacuum_scale_factor`, and for tables that are only added to, `autovacuum_vacuum_insert_scale_factor`.

## When is it worthwhile?

| Good candidates | Poor candidates |
|---|---|
| Queries that read many rows, but few columns | Queries for a single row. One page more hardly matters |
| Frequent lookups from one key to another, such as email to id | Queries that need many columns |
| Junction tables with two columns | Tables that change constantly |
| `count(*)` and `EXISTS` with a condition | Large `text` columns in `INCLUDE` |

A covering index is larger, and duplicates data:

```sql
BEGIN;
CREATE INDEX orders_plain_idx ON large.orders (customer_id);
CREATE INDEX orders_covering_idx ON large.orders (customer_id) INCLUDE (total);
SELECT pg_size_pretty(pg_relation_size('large.orders_plain_idx')) AS plain,
       pg_size_pretty(pg_relation_size('large.orders_covering_idx')) AS covering;
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
CREATE INDEX
  plain  | covering
---------+----------
 9256 kB | 30 MB
(1 row)

ROLLBACK
```

Part of the difference comes from the fact that equal values are not combined in indexes with `INCLUDE`. In addition, each update of `total` now has to change the index too, and is [no longer HOT](../18-storage-internals/04-hot-updates-and-fillfactor.md). So do not include columns that change often.

### Counting

`count(*)` needs no column at all. PostgreSQL can therefore read the smallest index instead of the table, if the visibility map is up to date. It still has to go through every entry. A count over a million rows remains a matter of tens of milliseconds, and not of microseconds. [Module 21](../21-query-tuning/04-counting-and-reporting-queries.md) covers alternatives.

### Junction tables

For a many-to-many relationship, two indexes serve both directions, and both are covering:

```text
CREATE TABLE book_authors (
    book_id   integer NOT NULL,
    author_id integer NOT NULL,
    PRIMARY KEY (book_id, author_id)          -- authors of a book
);
CREATE INDEX ON book_authors (author_id, book_id);   -- books of an author
```

## Differences in other databases

- **SQL Server** has had `INCLUDE` for a long time, with the same syntax.
- **MySQL (InnoDB)** has no `INCLUDE`, so you append the columns to the key. As each secondary index contains the primary key, it is always covered too. `EXPLAIN` shows `Using index`.
- **Oracle** has no `INCLUDE` either. In its plans, you recognise the access by the missing step `TABLE ACCESS BY INDEX ROWID`.
- In MySQL and Oracle, visibility is checked in a different way, and there is no visibility map.

## Common mistakes

- **`SELECT *`**, which makes any index-only scan impossible.
- **Ignoring `Heap Fetches`.**
- **Too many columns in `INCLUDE`**, until the index is almost a copy of the table.
- **Columns that change often** in `INCLUDE`.
- **A column in `INCLUDE` that is needed for searching.**

## Interview questions

<details>
<summary><strong>1. What is a covering index?</strong></summary>

An index that contains all columns that a query needs. The database can answer the query from the index alone, without reading the table. This saves the most if many rows scattered over the table are needed.

</details>

<details>
<summary><strong>2. What is the difference between a key column and an <code>INCLUDE</code> column?</strong></summary>

Key columns determine the order, and can be used for searching, sorting and uniqueness. `INCLUDE` columns are only stored in the leaves, and returned. With a unique index, they do not take part in the check.

</details>

<details>
<summary><strong>3. The plan shows <code>Index Only Scan</code>, but the query is slow. What could be the reason?</strong></summary>

A high value for `Heap Fetches`. The visibility map is not up to date, and the rows still have to be checked in the table. `VACUUM` helps, and permanently, a more frequent autovacuum. Or the scan simply reads a very large number of entries.

</details>

<details>
<summary><strong>4. What speaks against covering every query?</strong></summary>

Each index occupies space and memory, and slows down writing. Changes to included columns are no longer HOT. For queries with few rows, the advantage is hardly noticeable. It is worthwhile for a few frequent or expensive queries.

</details>

## Exercises

**1.** The query `SELECT ordered_at, status FROM large.orders WHERE customer_id = ? ORDER BY ordered_at DESC LIMIT 10` is executed thousands of times per second. Which index covers it?

<details>
<summary>Show answer</summary>

`(customer_id, ordered_at) INCLUDE (status)`. The first two columns are for searching and sorting, and `status` is only returned. As a status changes several times in the life of an order, compare the benefit with the cost of the updates.

</details>

**2.** Check your index with `EXPLAIN`.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE INDEX ON large.orders (customer_id, ordered_at) INCLUDE (status);
EXPLAIN (COSTS OFF)
SELECT ordered_at, status FROM large.orders WHERE customer_id = 4711 ORDER BY ordered_at DESC LIMIT 10;
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
                                       QUERY PLAN
-----------------------------------------------------------------------------------------
 Limit
   ->  Index Only Scan Backward using orders_customer_id_ordered_at_status_idx on orders
         Index Cond: (customer_id = 4711)
(3 rows)

ROLLBACK
```

</details>

**3.** A unique index on `(email, customer_id)` is meant to guarantee that each email address occurs only once. What is wrong with this?

<details>
<summary>Show answer</summary>

It only guarantees that the *pair* is unique. Two customers with the same address would be allowed, as their ids are different. The correct form is `UNIQUE (email) INCLUDE (customer_id)`, which is also possible as a constraint in `CREATE TABLE`.

</details>

## Summary

- A covering index contains all columns of a query, and saves the way to the table.
- `INCLUDE` adds columns that are only returned.
- The visibility map must be up to date, otherwise the table is read after all. Pay attention to `Heap Fetches`.
- It is worthwhile for queries with many rows and few columns, and for frequent lookups.
- The price is a larger index, and more expensive updates.

---

Previous: [Composite Indexes and Skip Scan](02-composite-indexes-and-skip-scan.md) | [Module 19 contents](README.md) | Next: [Partial and Expression Indexes](04-partial-and-expression-indexes.md)
