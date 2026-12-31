# Composite Indexes and Skip Scan

Previous: [B-tree Structure](01-b-tree-structure.md) | [Module 19 contents](README.md) | Next: [Covering Indexes and Index-Only Scans](03-covering-indexes-and-index-only-scans.md)

Real queries rarely have only one condition: the pending orders of last week, the latest three orders of a customer. An index can contain several columns. But their order decides whether it helps, a lot, a little, or not at all. This is the most important skill in designing indexes, and there is a simple rule for it.

**You will learn to:**

- predict which queries a composite index can serve
- choose the order of the columns
- avoid sorting with the right index
- understand what a skip scan is, and when it helps
- decide between one composite index and several single ones

## Sorted like a telephone directory

A telephone directory is sorted by last name, and within the same last name by first name. You can quickly find "Rao, Asha" and everyone called "Rao". For everyone called "Asha", you would have to read the whole book. An index on `(status, ordered_at)` behaves in exactly the same way:

![The index is sorted by status, and within each status by date.](images/composite-index.svg)

*Figure 1. The same index helps one query a lot, and another not at all.*

The basic rule: an index on `(a, b, c)` serves conditions on `a`, on `a` and `b`, and on all three. This is called the **leftmost prefix**.

## The order of the columns

> [!IMPORTANT]
> First the columns that are compared with `=`, then the one with a range or for sorting.

Why? With `=`, all matching entries are next to each other. After a range, this is no longer so. An example: pending orders from the year 2024. I created an index in each order, and measured:

| Index | Pages read in the index | Total pages | Time |
|---|---|---|---|
| `(status, ordered_at)` | about 20 | 2,951 | 2.8 ms |
| `(ordered_at, status)` | about 1,700 | 4,659 | 7.8 ms |

With the first index, the 3,514 entries are in one place. With the second, the database has to go through all 350,000 orders of the year in the index in order to find the pending ones among them. The other pages were read in the table, and there the two are the same.

In the plan, both look alike, because both conditions appear under `Index Cond`:

```sql
BEGIN;
CREATE INDEX ON large.orders (ordered_at, status);
EXPLAIN (COSTS OFF)
SELECT * FROM large.orders
WHERE status = 'pending' AND ordered_at >= '2024-06-01' AND ordered_at < '2024-06-08';
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
                                                                                       QUERY PLAN
-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------
 Index Scan using orders_ordered_at_status_idx on orders
   Index Cond: ((ordered_at >= '2024-06-01 00:00:00+00'::timestamp with time zone) AND (ordered_at < '2024-06-08 00:00:00+00'::timestamp with time zone) AND (status = 'pending'::text))
(2 rows)

ROLLBACK
```

You can only recognise the difference by the number of pages (`BUFFERS`, [Module 20](../20-query-planner/02-reading-explain-analyze.md#buffers)).

> [!NOTE]
> An old piece of advice is "the most selective column first". If all columns are compared with `=`, the order makes practically no difference to this one query. More important is which *other* queries can use the index as well. Put the column first that also occurs alone.

## Avoiding a sort

After the columns with `=`, the index is sorted by the next one. A query such as "the latest three orders of this customer" reads just three entries:

```sql
BEGIN;
CREATE INDEX ON large.orders (customer_id);
EXPLAIN (COSTS OFF)
SELECT * FROM large.orders WHERE customer_id = 4711 ORDER BY ordered_at DESC LIMIT 3;
ROLLBACK;

BEGIN;
CREATE INDEX ON large.orders (customer_id, ordered_at);
EXPLAIN (COSTS OFF)
SELECT * FROM large.orders WHERE customer_id = 4711 ORDER BY ordered_at DESC LIMIT 3;
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
                          QUERY PLAN
---------------------------------------------------------------
 Limit
   ->  Sort
         Sort Key: ordered_at DESC
         ->  Bitmap Heap Scan on orders
               Recheck Cond: (customer_id = 4711)
               ->  Bitmap Index Scan on orders_customer_id_idx
                     Index Cond: (customer_id = 4711)
(7 rows)

ROLLBACK
BEGIN
CREATE INDEX
                                 QUERY PLAN
-----------------------------------------------------------------------------
 Limit
   ->  Index Scan Backward using orders_customer_id_ordered_at_idx on orders
         Index Cond: (customer_id = 4711)
(3 rows)

ROLLBACK
```

The first plan fetches all orders of the customer, and sorts them. The second needs no `Sort`. With 10 orders, this hardly matters. For a customer with 100,000, it is decisive.

This is the ideal index for lists with pages ([keyset pagination](../04-query-fundamentals/06-limit-offset-and-keyset-pagination.md)), and for [the latest rows per group](../10-query-patterns/01-top-n-per-group.md).

### Directions and NULL

An index can be read in both directions. For `ORDER BY a DESC, b DESC`, an index on `(a, b)` is therefore enough. With mixed directions, it is not:

```sql
BEGIN;
CREATE INDEX ON large.orders (customer_id, ordered_at);
EXPLAIN (COSTS OFF) SELECT * FROM large.orders ORDER BY customer_id DESC, ordered_at DESC LIMIT 5;
EXPLAIN (COSTS OFF) SELECT * FROM large.orders ORDER BY customer_id, ordered_at DESC LIMIT 5;

CREATE INDEX ON large.orders (customer_id, ordered_at DESC);
EXPLAIN (COSTS OFF) SELECT * FROM large.orders ORDER BY customer_id, ordered_at DESC LIMIT 5;
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
                                 QUERY PLAN
-----------------------------------------------------------------------------
 Limit
   ->  Index Scan Backward using orders_customer_id_ordered_at_idx on orders
(2 rows)

                                QUERY PLAN
--------------------------------------------------------------------------
 Limit
   ->  Incremental Sort
         Sort Key: customer_id, ordered_at DESC
         Presorted Key: customer_id
         ->  Index Scan using orders_customer_id_ordered_at_idx on orders
(5 rows)

CREATE INDEX
                             QUERY PLAN
---------------------------------------------------------------------
 Limit
   ->  Index Scan using orders_customer_id_ordered_at_idx1 on orders
(2 rows)

ROLLBACK
```

`Incremental Sort` is a compromise. The data is already sorted by the first column, and only small groups have to be sorted. This is often fast enough.

The same applies to `NULL`. An ordinary index has `NULL` at the end, and read backwards at the beginning. For `ORDER BY published_year DESC NULLS LAST`, create it with the same specification: `(published_year DESC NULLS LAST)`.

## Skip scan

What if the first column is missing from the condition? Up to version 17, the index was practically useless then. From version 18, PostgreSQL can jump from one value of the first column to the next, and search within each one. This is called a **skip scan**:

```sql
BEGIN;
CREATE INDEX ON large.orders (status, ordered_at);
EXPLAIN (ANALYZE, COSTS OFF, TIMING OFF, SUMMARY OFF, BUFFERS OFF)
SELECT * FROM large.orders WHERE ordered_at = '2024-01-01 00:00:00+00';
ROLLBACK;

BEGIN;
CREATE INDEX ON large.orders (customer_id, ordered_at);
EXPLAIN (ANALYZE, COSTS OFF, TIMING OFF, SUMMARY OFF, BUFFERS OFF)
SELECT * FROM large.orders WHERE ordered_at = '2024-01-01 00:00:00+00';
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
                                     QUERY PLAN
------------------------------------------------------------------------------------
 Index Scan using orders_status_ordered_at_idx on orders (actual rows=1.00 loops=1)
   Index Cond: (ordered_at = '2024-01-01 00:00:00+00'::timestamp with time zone)
   Index Searches: 9
(3 rows)

ROLLBACK
BEGIN
CREATE INDEX
                                 QUERY PLAN
-----------------------------------------------------------------------------
 Seq Scan on orders (actual rows=1.00 loops=1)
   Filter: (ordered_at = '2024-01-01 00:00:00+00'::timestamp with time zone)
   Rows Removed by Filter: 999999
(3 rows)

ROLLBACK
```

`status` has four values. `Index Searches: 9` shows that PostgreSQL started nine searches in the index, instead of one. There are more than four, because it also has to find out what the next status is. This took 0.1 ms. `customer_id`, on the other hand, has 100,000 values. That many searches are more expensive than reading the table, so the second plan is a `Seq Scan`, at 42 ms.

So a skip scan is useful if the missing column has **few different values**. It saves you an additional index for rare queries. For frequent and important ones, a suitable index is still better.

## One index or several?

For `WHERE a = 1 AND b = 2`, there are two possibilities:

| | Advantage | Disadvantage |
|---|---|---|
| One index on `(a, b)` | Leads directly to the matching rows | Does not help with `b` alone (or only with a skip scan) |
| Two indexes on `(a)` and `(b)` | Each also serves other queries | PostgreSQL must combine two results, or use only one and filter |

PostgreSQL can combine several indexes in one query, for example for an `OR` across two columns:

```sql
BEGIN;
CREATE INDEX ON large.orders (customer_id);
EXPLAIN (COSTS OFF) SELECT * FROM large.orders WHERE customer_id = 7 OR order_id = 9;
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
                       QUERY PLAN
---------------------------------------------------------
 Bitmap Heap Scan on orders
   Recheck Cond: ((customer_id = 7) OR (order_id = 9))
   ->  BitmapOr
         ->  Bitmap Index Scan on orders_customer_id_idx
               Index Cond: (customer_id = 7)
         ->  Bitmap Index Scan on orders_pkey
               Index Cond: (order_id = 9)
(7 rows)

ROLLBACK
```

Such a combination (`BitmapOr`, `BitmapAnd`) is flexible, but slower than one index that fits exactly. A rule of thumb: a composite index for frequent, fixed combinations, and single indexes if users can combine filters freely.

### Which index is redundant?

An index on `(customer_id)` is unnecessary if there is one on `(customer_id, ordered_at)`. The larger one can do everything the smaller one can, although it is somewhat larger. Conversely, `(ordered_at, customer_id)` does not replace it. [Chapter 8](08-index-maintenance.md) shows how to find redundant indexes.

## A method for designing

```mermaid
flowchart TD
    A["Collect the frequent and<br/>the slow queries"] --> B["Per query: columns with =<br/>come first"]
    B --> C["Then the column for<br/>ORDER BY or a range"]
    C --> D["Same beginning in<br/>several indexes? Merge them"]
    D --> E["Test with realistic data<br/>and EXPLAIN"]
    E --> F["Drop the indexes that<br/>are now redundant"]
```

An example with three queries on orders:

1. `WHERE customer_id = ? ORDER BY ordered_at DESC LIMIT 20`
2. `WHERE customer_id = ? AND status = ?`
3. `WHERE status = 'pending' ORDER BY ordered_at LIMIT 50`

One index on `(customer_id, ordered_at)` serves the first two. In the second query, the few orders of the customer are simply filtered by status. The third needs an index of its own, ideally a [partial one](04-partial-and-expression-indexes.md). So two indexes are enough for three queries.

More than three or four columns are rarely sensible. Beyond that, the index becomes large, and the additional benefit small.

## Differences in other databases

- The rule of the leftmost prefix applies in all systems with B-trees.
- **Oracle** has had an *index skip scan* for a long time, and **MySQL** since 8.0, with restrictions. **SQL Server** does not have one.
- **MySQL** accepts `DESC` in an index, and really uses it, only since version 8.0.
- Combining several indexes is called *index merge* in MySQL.

## Common mistakes

- **The range column before the `=` columns.**
- **A single index for each column**, when the queries always use the same combination.
- **Indexes on `(a)` and `(a, b)` at the same time.**
- **Relying on a skip scan** when the first column has many values.
- **Mixed sort directions** without a suitable index.

## Interview questions

<details>
<summary><strong>1. There is an index on <code>(a, b, c)</code>. Which conditions can use it well?</strong></summary>

`a`; `a, b`; `a, b, c`; and `a` with a range on `b`. With `a` and `c`, only `a` narrows the search down fully, and `c` is then checked within the index. `b` alone or `c` alone cannot use it efficiently, except with a skip scan if `a` has few values.

</details>

<details>
<summary><strong>2. In which order do you arrange the columns?</strong></summary>

First those with equality, then the one for sorting or a range. Among several with equality, the one that is also used alone in other queries comes first.

</details>

<details>
<summary><strong>3. A query filters by <code>customer_id</code> and sorts by <code>ordered_at DESC</code> with <code>LIMIT 10</code>. Which index is best, and why?</strong></summary>

`(customer_id, ordered_at)`. All entries of the customer are next to each other and sorted by date. The database reads the last ten backwards, and stops. No sorting is necessary, and the number of orders per customer does not matter. `DESC` in the index is not necessary.

</details>

<details>
<summary><strong>4. What is a skip scan?</strong></summary>

A search in a composite index without a condition on the first column. The database carries out a separate search for each value of this column. PostgreSQL can do this from version 18. It is worthwhile if the first column has few different values.

</details>

## Exercises

**1.** Design one index for: `SELECT * FROM large.orders WHERE status = 'shipped' AND customer_id = 88 AND ordered_at >= '2024-01-01'`. Which columns, in which order?

<details>
<summary>Show answer</summary>

`(customer_id, status, ordered_at)` or `(status, customer_id, ordered_at)`. Both are equally good for this query. The first also helps with queries by customer alone, and is therefore usually preferable. As a customer has only 10 orders, `(customer_id, ordered_at)` would also be good enough.

</details>

**2.** Does an index on `(status, ordered_at)` help with `WHERE status IN ('pending', 'shipped') ORDER BY ordered_at LIMIT 10`? Check it.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE INDEX ON large.orders (status, ordered_at);
EXPLAIN (COSTS OFF)
SELECT * FROM large.orders WHERE status IN ('pending', 'shipped') ORDER BY ordered_at LIMIT 10;
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
                                  QUERY PLAN
------------------------------------------------------------------------------
 Limit
   ->  Sort
         Sort Key: ordered_at
         ->  Bitmap Heap Scan on orders
               Recheck Cond: (status = ANY ('{pending,shipped}'::text[]))
               ->  Bitmap Index Scan on orders_status_ordered_at_idx
                     Index Cond: (status = ANY ('{pending,shipped}'::text[]))
(7 rows)

ROLLBACK
```

Only with the search, but not with the sorting. Within each status, the dates are sorted, but not across both. All 30,000 rows have to be fetched and sorted. A trick is to query each status separately with `LIMIT 10`, to combine the results with `UNION ALL`, and to sort these 20 rows.

</details>

**3.** Check this trick with `EXPLAIN`.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE INDEX ON large.orders (status, ordered_at);
EXPLAIN (COSTS OFF)
SELECT * FROM (
    (SELECT * FROM large.orders WHERE status = 'pending' ORDER BY ordered_at LIMIT 10)
    UNION ALL
    (SELECT * FROM large.orders WHERE status = 'shipped' ORDER BY ordered_at LIMIT 10)
) AS t
ORDER BY ordered_at
LIMIT 10;
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
                                     QUERY PLAN
------------------------------------------------------------------------------------
 Limit
   ->  Merge Append
         Sort Key: orders.ordered_at
         ->  Limit
               ->  Index Scan using orders_status_ordered_at_idx on orders
                     Index Cond: (status = 'pending'::text)
         ->  Limit
               ->  Index Scan using orders_status_ordered_at_idx on orders orders_1
                     Index Cond: (status = 'shipped'::text)
(9 rows)

ROLLBACK
```

PostgreSQL even recognises that both parts are sorted, and merges them (`Merge Append`). Only a few index entries are read.

</details>

## Summary

- A composite index is sorted by the first column, then by the second, and so on.
- First the columns with `=`, then sorting or range.
- The right index makes sorting unnecessary, which is especially valuable with `LIMIT`.
- A skip scan helps if the missing first column has few values.
- One index can serve several queries. `(a)` is redundant next to `(a, b)`.

---

Previous: [B-tree Structure](01-b-tree-structure.md) | [Module 19 contents](README.md) | Next: [Covering Indexes and Index-Only Scans](03-covering-indexes-and-index-only-scans.md)
