# BRIN and Hash Indexes

Previous: [GiST and SP-GiST Indexes](06-gist-and-sp-gist-indexes.md) | [Module 19 contents](README.md) | Next: [Index Maintenance](08-index-maintenance.md)

These two types are specialists. **BRIN** is almost unbelievably small, and is suitable for huge tables whose rows are stored in the order of a column, such as measurements and logs. **Hash** can do nothing but `=`, and is rarely better than a B-tree. It is good to know when each of them is worthwhile, and when not.

**You will learn to:**

- understand how BRIN excludes parts of a table
- check whether a column is suitable for BRIN
- adjust the precision
- decide when a hash index is worthwhile

## BRIN: only smallest and largest

BRIN stands for *Block Range Index*. It does not store an entry for each row, but one for each range of 128 pages: the smallest and the largest value in it. During a search, the database skips all ranges that cannot contain the value, and reads the others completely.

![With ordered values, one range remains. With scattered values, no range can be excluded.](images/brin-index.svg)

*Figure 1. BRIN depends on the order of the rows in the table.*

```sql
BEGIN;
CREATE INDEX orders_date_btree_idx ON large.orders (ordered_at);
CREATE INDEX orders_date_brin_idx ON large.orders USING brin (ordered_at);
SELECT pg_size_pretty(pg_relation_size('large.orders_date_btree_idx')) AS b_tree,
       pg_size_pretty(pg_relation_size('large.orders_date_brin_idx')) AS brin;
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
CREATE INDEX
 b_tree | brin
--------+-------
 21 MB  | 24 kB
(1 row)

ROLLBACK
```

Nearly a thousand times smaller. For a table with a billion rows, this is the difference between 21 GB and some 25 MB. The index practically always stays in memory, and hardly slows down inserting.

In return, it is less precise:

```sql
BEGIN;
CREATE INDEX ON large.orders USING brin (ordered_at);
EXPLAIN (ANALYZE, COSTS OFF, TIMING OFF, SUMMARY OFF, BUFFERS OFF)
SELECT sum(total) FROM large.orders
WHERE ordered_at >= '2024-06-01' AND ordered_at < '2024-06-02';
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
                                                                              QUERY PLAN
----------------------------------------------------------------------------------------------------------------------------------------------------------------------
 Aggregate (actual rows=1.00 loops=1)
   ->  Bitmap Heap Scan on orders (actual rows=960.00 loops=1)
         Recheck Cond: ((ordered_at >= '2024-06-01 00:00:00+00'::timestamp with time zone) AND (ordered_at < '2024-06-02 00:00:00+00'::timestamp with time zone))
         Rows Removed by Index Recheck: 14400
         Heap Blocks: lossy=128
         ->  Bitmap Index Scan on orders_ordered_at_idx (actual rows=1280.00 loops=1)
               Index Cond: ((ordered_at >= '2024-06-01 00:00:00+00'::timestamp with time zone) AND (ordered_at < '2024-06-02 00:00:00+00'::timestamp with time zone))
               Index Searches: 1
(8 rows)

ROLLBACK
```

For the 960 orders of one day, PostgreSQL had to read 128 pages with over 15,000 rows, and discard most of them (`Rows Removed by Index Recheck`). `lossy` means that the index returns only pages, and not rows. A B-tree would need 14 pages here. Without an index, it would be 8,334.

## Is the column suitable?

The decisive factor is whether the values follow the physical order of the rows. The statistics contain this as **correlation**. Values near 1 or -1 are good, and values around 0 are useless:

```sql
SELECT attname AS column_name, round(correlation::numeric, 1) AS correlation
FROM pg_stats
WHERE schemaname = 'large' AND tablename = 'orders' AND attname IN ('order_id', 'ordered_at', 'customer_id');
```

```text
 column_name | correlation
-------------+-------------
 order_id    |         1.0
 customer_id |         0.0
 ordered_at  |         1.0
(3 rows)
```

`ordered_at` is ideal. Orders are created one after the other, and written one after the other. `customer_id` is scattered. I nevertheless forced the use of a BRIN index on it. The result was that all 8,334 pages were read, plus the index, and the query took twice as long as without it.

| Good for BRIN | Poor for BRIN |
|---|---|
| Time stamps in tables that are only added to | Columns with random values, such as UUID version 4 |
| Consecutive numbers | Tables whose rows are often updated or deleted. New versions end up in any free place |
| Data loaded in sorted form | Queries for single rows |

> [!WARNING]
> Correlation can be lost. If you delete old rows, and vacuum frees their space, new rows fill the gaps at the beginning of the table. A range then contains old and new values, and can never be excluded again. For tables from which old data is removed regularly, partitions are the better solution ([Module 21](../21-query-tuning/05-table-partitioning.md)).

### Settings

- **`pages_per_range`**: 128 is the default. With 16, the index is larger, but more precise. I measured 32 kB instead of 24 kB for the million orders.
- **`autosummarize = on`**: new ranges are only summarised during a vacuum, or with this option soon after they are filled. Ranges that have not been summarised must always be read.
- **Operator classes**: `timestamptz_minmax_multi_ops` stores several intervals per range, and copes with a few outliers. The `bloom` classes serve `=` for columns that are not in order.

```sql
BEGIN;
CREATE INDEX ON large.orders USING brin (ordered_at) WITH (pages_per_range = 16, autosummarize = on);
EXPLAIN (ANALYZE, COSTS OFF, TIMING OFF, SUMMARY OFF, BUFFERS OFF)
SELECT sum(total) FROM large.orders
WHERE ordered_at >= '2024-06-01' AND ordered_at < '2024-06-02';
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
                                                                              QUERY PLAN
----------------------------------------------------------------------------------------------------------------------------------------------------------------------
 Aggregate (actual rows=1.00 loops=1)
   ->  Bitmap Heap Scan on orders (actual rows=960.00 loops=1)
         Recheck Cond: ((ordered_at >= '2024-06-01 00:00:00+00'::timestamp with time zone) AND (ordered_at < '2024-06-02 00:00:00+00'::timestamp with time zone))
         Rows Removed by Index Recheck: 960
         Heap Blocks: lossy=16
         ->  Bitmap Index Scan on orders_ordered_at_idx (actual rows=160.00 loops=1)
               Index Cond: ((ordered_at >= '2024-06-01 00:00:00+00'::timestamp with time zone) AND (ordered_at < '2024-06-02 00:00:00+00'::timestamp with time zone))
               Index Searches: 1
(8 rows)

ROLLBACK
```

Far fewer rows were read in vain.

### When is it worthwhile?

A BRIN index is worthwhile if the table has at least tens of millions of rows, is mainly added to, and is evaluated by date ranges. For smaller tables, a B-tree is not a problem, and always faster. Both together are also possible: a B-tree for the recent rows (partial), and BRIN for the rest.

## Hash indexes

A hash index stores a 4-byte hash code for each value. It can only be used for `=`:

| | B-tree | Hash |
|---|---|---|
| `=`, `IN` | Yes | Yes |
| `<`, `>`, `BETWEEN`, `LIKE` | Yes | No |
| `ORDER BY` | Yes | No |
| `UNIQUE` | Yes | No |
| Several columns | Yes | No |
| Index-only scan | Yes | No |
| Length of the value | Up to about 2,700 bytes | Any |

The advantage lies in the size with long values, because only the hash code is stored. For 100,000 web addresses with about 130 characters:

```sql
CREATE TEMP TABLE links AS
SELECT 'https://example.com/a/rather/long/path/that/is/typical/for/web/pages/' || md5(n::text) || '/' || md5((n + 1)::text) AS url
FROM generate_series(1, 100000) AS n;
CREATE INDEX links_btree_idx ON links (url);
CREATE INDEX links_hash_idx ON links USING hash (url);
CREATE INDEX links_md5_idx ON links (md5(url));
SELECT pg_size_pretty(pg_relation_size('links_btree_idx')) AS b_tree,
       pg_size_pretty(pg_relation_size('links_hash_idx')) AS hash,
       pg_size_pretty(pg_relation_size('links_md5_idx')) AS b_tree_on_md5;
```

```text
SELECT 100000
CREATE INDEX
CREATE INDEX
CREATE INDEX
 b_tree |  hash   | b_tree_on_md5
--------+---------+---------------
 17 MB  | 4112 kB | 5792 kB
(1 row)
```

For short values such as numbers, the advantage disappears. Hash indexes have been safe after a crash since version 10. Older texts that warn against them refer to the time before that.

If you also need **uniqueness** for long values, use a unique B-tree on `md5(url)`. In that case, the query must contain the same expression.

So: B-tree is the default. Choose hash only for long values that you search for exclusively with `=`, and if the size matters.

## All types at a glance

| Type | For | Size | Remark |
|---|---|---|---|
| B-tree | `=`, ranges, sorting, uniqueness | Medium | The default |
| GIN | Elements in arrays, `jsonb`, text | Medium to large | Slow to write |
| GiST | Overlap, distance, exclusion | Medium | Also for your own types |
| SP-GiST | Points, prefixes, networks | Medium | One column only |
| BRIN | Ranges in very large, ordered tables | Tiny | Depends on the order of the rows |
| Hash | `=` with long values | Small | Rarely necessary |

```mermaid
flowchart TD
    A["Table"] --> B{"Very large, only added to,<br/>search by ranges?"}
    B -->|yes| C["BRIN"]
    B -->|no| D{"Only = , with<br/>long values?"}
    D -->|yes| E["Hash, or B-tree<br/>on md5"]
    D -->|no| F{"Elements or<br/>overlaps?"}
    F -->|yes| G["GIN or GiST"]
    F -->|no| H["B-tree"]
```

Extensions add further types: `bloom` for any combination of many columns with `=`, and `pgvector` with `hnsw` and `ivfflat` for searching by meaning ([Module 26](../26-scaling-and-ecosystem/04-extensions.md#two-index-types)).

## Differences in other databases

- **Oracle** has a similar technique called *zone maps*. Column stores such as **ClickHouse**, **Snowflake** and the format **Parquet** use it throughout.
- **MySQL (InnoDB)** has no hash index that you can create. It builds an *adaptive hash index* in memory by itself.
- **SQL Server** offers hash indexes for tables held in memory, and *columnstore* indexes for evaluations.

## Common mistakes

- **BRIN on a column without correlation.**
- **BRIN for single rows**, such as a search by id.
- **Hash "because it is faster"**. The difference to a B-tree is hardly measurable with short values.
- **Expecting uniqueness from a hash index.**

## Interview questions

<details>
<summary><strong>1. How does a BRIN index work?</strong></summary>

It stores a summary for each range of consecutive pages, usually the minimum and maximum. When searching, ranges that cannot contain a match are skipped, and the others are read completely. It is tiny, but only useful if the values follow the physical order of the rows.

</details>

<details>
<summary><strong>2. A log table has 2 billion rows, and is evaluated by day. B-tree or BRIN?</strong></summary>

BRIN on the time stamp, if the rows are written in the order of time and not deleted singly. It needs only megabytes in place of about 40 GB, and hardly slows down writing. If old data is to be deleted regularly, additionally partition by time. For queries about single entries, a B-tree on another column is also needed.

</details>

<details>
<summary><strong>3. When is a hash index better than a B-tree?</strong></summary>

With long values that are only compared with `=`, as it stores only a hash code and is therefore smaller. It supports neither sorting nor ranges nor uniqueness. In most cases, the B-tree is the better choice.

</details>

<details>
<summary><strong>4. What does "lossy" mean in a plan?</strong></summary>

The index, or a bitmap that has become too large, provides only pages and not individual rows. PostgreSQL has to check the condition again for each row on these pages. This is shown as `Recheck Cond` and `Rows Removed by Index Recheck`.

</details>

## Exercises

**1.** Which index do you choose for these columns of a table with 500 million measurements? (a) `measured_at`, evaluated by day, (b) `sensor_id` together with a period, (c) `measurement_id`, single lookups

<details>
<summary>Show answer</summary>

(a) BRIN. (b) B-tree on `(sensor_id, measured_at)`. The rows of a sensor are scattered over the table, so BRIN does not help. (c) B-tree, which exists already as the primary key.

</details>

**2.** Create a temporary table with the same dates twice, once in order and once shuffled, and compare the correlation.

<details>
<summary>Show answer</summary>

```sql
CREATE TEMP TABLE in_order AS
SELECT date '2020-01-01' + n / 10 AS day FROM generate_series(1, 20000) AS n;
CREATE TEMP TABLE shuffled AS
SELECT date '2020-01-01' + (n * 7919 % 20000) / 10 AS day FROM generate_series(1, 20000) AS n;
ANALYZE in_order, shuffled;
SELECT tablename, abs(correlation) > 0.99 AS good_for_brin
FROM pg_stats
WHERE tablename IN ('in_order', 'shuffled')
ORDER BY tablename;
```

```text
SELECT 20000
SELECT 20000
ANALYZE
 tablename | good_for_brin
-----------+---------------
 in_order  | t
 shuffled  | f
(2 rows)
```

</details>

**3.** How could you make a BRIN index useful for `customer_id` in `large.orders`? What is the disadvantage?

<details>
<summary>Show answer</summary>

By sorting the table physically by `customer_id`: `CLUSTER large.orders USING ...`, or by creating it again with `ORDER BY customer_id`. This locks the table, applies only once, and is not maintained for new rows. At the same time, the correlation of `ordered_at` is lost. For a single customer, a B-tree remains the right index.

</details>

## Summary

- BRIN stores only minimum and maximum per range of pages. It is tiny and imprecise.
- It needs values in the physical order of the table. Check the `correlation`.
- It is suitable for very large tables that are only added to, with queries about ranges.
- A hash index can only do `=`. Its advantage is the size with long values.
- If in doubt, use a B-tree.

---

Previous: [GiST and SP-GiST Indexes](06-gist-and-sp-gist-indexes.md) | [Module 19 contents](README.md) | Next: [Index Maintenance](08-index-maintenance.md)
