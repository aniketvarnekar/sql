# Index Maintenance

Previous: [BRIN and Hash Indexes](07-brin-and-hash-indexes.md) | [Module 19 contents](README.md) | Next: [How the Planner Works](../20-query-planner/01-how-the-planner-works.md)

Indexes are created quickly, and hardly ever deleted. After some years, a table has fifteen of them, of which five are used, two are identical and one is broken. This chapter shows how to look after them: create them without disturbing anyone, find unused and duplicate ones, and rebuild those that have grown too large.

**You will learn to:**

- create and drop indexes during normal operation
- find invalid, unused and redundant indexes
- recognise bloat, and remedy it
- choose keys that keep an index compact
- test whether an index is worthwhile before you create or drop it

## Creating during operation

An ordinary `CREATE INDEX` blocks all writes to the table until it is finished. For a large table, this can take minutes. [Module 14](../14-schema-migrations/02-ddl-locks-and-safe-changes.md#indexes-without-blocking) introduced the alternative:

```text
CREATE INDEX CONCURRENTLY orders_customer_id_idx ON large.orders (customer_id);
```

| | `CREATE INDEX` | `CREATE INDEX CONCURRENTLY` |
|---|---|---|
| Reading | Possible | Possible |
| Writing | Blocked | Possible |
| Duration | Shorter | Longer, as the table is read twice |
| Within a transaction | Yes | No |
| After an error | No trace | An invalid index remains |

It waits for all older transactions that could still be using the table. A forgotten open transaction can hold it up indefinitely. You can follow the progress in `pg_stat_progress_create_index`.

Building is faster with more memory (`maintenance_work_mem`) and several processes (`max_parallel_maintenance_workers`).

### Invalid indexes

If the process is interrupted, or a unique index finds duplicates, an **invalid** index remains. It is not used for queries, but is still updated with each write, if it got that far. I tried this with a table containing a duplicate value:

```text
CREATE UNIQUE INDEX CONCURRENTLY dup_idx ON dup (a);
ERROR:  could not create unique index "dup_idx"
DETAIL:  Key (a)=(1) is duplicated.
```

This query finds such leftovers. It should always return zero rows:

```sql
SELECT indexrelid::regclass AS index_name, indrelid::regclass AS table_name
FROM pg_index
WHERE NOT indisvalid;
```

```text
 index_name | table_name
------------+------------
(0 rows)
```

Remove it with `DROP INDEX CONCURRENTLY`, solve the cause, and try again. In migrations, do not rely on `IF NOT EXISTS`. An invalid index exists too, and the migration would report success.

## Unused indexes

PostgreSQL counts how often each index is used:

```text
SELECT relname AS table_name, indexrelname AS index_name,
       idx_scan AS times_used, last_idx_scan,
       pg_size_pretty(pg_relation_size(indexrelid)) AS size
FROM pg_stat_user_indexes AS s
JOIN pg_index AS i USING (indexrelid)
WHERE idx_scan = 0
  AND NOT i.indisunique
ORDER BY pg_relation_size(indexrelid) DESC;
```

Before you drop anything, check these points:

1. **How old are the statistics?** `stats_reset` in `pg_stat_database` shows since when they have been counting. After a restart following a crash, they are empty.
2. **Are there rare tasks?** A report at the end of the year needs its index once a year.
3. **Are there standby servers?** Each server counts for itself. An index may be used only on the standby server for reports.
4. **Does the index enforce a rule?** Unique indexes and those for constraints are needed, even if nobody searches with them.
5. **Does it serve a foreign key?** It may then only be needed when deleting in the parent table.

## Redundant indexes

`(customer_id)` is redundant next to `(customer_id, ordered_at)`. This query finds B-tree indexes whose columns are the beginning of another index on the same table:

```sql
BEGIN;
CREATE INDEX orders_customer_idx ON large.orders (customer_id);
CREATE INDEX orders_customer_date_idx ON large.orders (customer_id, ordered_at);

SELECT a.indexrelid::regclass AS redundant, b.indexrelid::regclass AS covered_by
FROM pg_index AS a
JOIN pg_index AS b
    ON b.indrelid = a.indrelid
   AND b.indexrelid <> a.indexrelid
   AND (b.indkey::text || ' ') LIKE (a.indkey::text || ' %')
JOIN pg_class AS ca ON ca.oid = a.indexrelid
JOIN pg_class AS cb ON cb.oid = b.indexrelid
WHERE NOT a.indisunique
  AND a.indpred IS NULL AND b.indpred IS NULL
  AND a.indexprs IS NULL AND b.indexprs IS NULL
  AND ca.relam = cb.relam
  AND ca.relam = (SELECT oid FROM pg_am WHERE amname = 'btree')
  AND a.indrelid::regclass::text NOT LIKE 'pg\_%';
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
CREATE INDEX
         redundant         |           covered_by
---------------------------+--------------------------------
 large.orders_customer_idx | large.orders_customer_date_idx
(1 row)

ROLLBACK
```

It leaves out partial and expression indexes. It also does not take into account operator classes, sort directions, and whether a column is only in `INCLUDE`. Treat the result as a list of suspects, and not as a list for deletion. The smaller index can still be useful if it is used constantly and the other is much larger.

## Testing the drop

`DROP INDEX` is quick, but creating a large index again can take hours. In a test environment, you can try out the effect in a transaction:

```sql
BEGIN;
CREATE INDEX orders_customer_idx ON large.orders (customer_id);
EXPLAIN (COSTS OFF) SELECT * FROM large.orders WHERE customer_id = 4711;
SAVEPOINT with_index;
DROP INDEX large.orders_customer_idx;
EXPLAIN (COSTS OFF) SELECT * FROM large.orders WHERE customer_id = 4711;
ROLLBACK TO with_index;
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
                   QUERY PLAN
------------------------------------------------
 Bitmap Heap Scan on orders
   Recheck Cond: (customer_id = 4711)
   ->  Bitmap Index Scan on orders_customer_idx
         Index Cond: (customer_id = 4711)
(4 rows)

SAVEPOINT
DROP INDEX
           QUERY PLAN
--------------------------------
 Seq Scan on orders
   Filter: (customer_id = 4711)
(2 rows)

ROLLBACK
ROLLBACK
```

> [!WARNING]
> Do not do this in production. `DROP INDEX` takes an exclusive lock on the table, and holds it until the end of the transaction. There, use `DROP INDEX CONCURRENTLY`, and keep the statement for creating the index at hand.

The opposite question, "would an index help?", is answered by the extension `hypopg`, which has to be installed separately. It creates indexes that exist only for the planner, without building them. `EXPLAIN` then shows whether they would be used.

## Bloat

If many rows are deleted or changed, the pages of an index are only partly filled. Vacuum removes the entries, but returns only pages that are completely empty for reuse. I deleted 90% of the rows from a table with a million numbers, evenly distributed:

| | Size of the index | Average filling |
|---|---|---|
| Before | 21 MB | 90% |
| After `DELETE` and `VACUUM` | 21 MB | 9% |
| After `REINDEX` | 2.2 MB | 90% |

You can measure the filling with the extension `pgstattuple`:

```sql
BEGIN;
CREATE EXTENSION pgstattuple;
SELECT pg_size_pretty(index_size) AS size, round(avg_leaf_density::numeric) AS filled_percent
FROM pgstatindex('large.orders_pkey');
ROLLBACK;
```

```text
BEGIN
CREATE EXTENSION
 size  | filled_percent
-------+----------------
 21 MB |             90
(1 row)

ROLLBACK
```

90% is the target value for a new index (`fillfactor`). 60 to 70% is normal for an index in operation. Below 30 to 40%, rebuilding may be worthwhile:

```text
REINDEX INDEX CONCURRENTLY orders_customer_id_idx;
REINDEX TABLE CONCURRENTLY large.orders;
```

`CONCURRENTLY` builds a new index alongside, and then swaps the two. It needs space for both, and can also leave an invalid index behind after an interruption, with the ending `_ccnew`.

Reindexing regularly "as a precaution" is unnecessary. If the same index is bloated again and again, look for the cause: a [long transaction](../18-storage-internals/03-vacuum-bloat-and-wraparound.md#when-cleaning-does-not-work), too little vacuum, or a table that is used as a queue, with constant inserts and deletes.

### Random keys

The order of new values also influences the size. I inserted one million UUIDs into each of two tables:

| Key | Size of the index | Time for inserting |
|---|---|---|
| `gen_random_uuid()` (version 4) | 38 MB | 2.9 s |
| `uuidv7()` | 30 MB | 1.7 s |

Version 4 inserts each value in a random place. Full pages have to be split in the middle, and remain partly empty. Version 7 begins with the time, so new values are always added at the end. With indexes that no longer fit into memory, the difference becomes much larger, because each insert then has to read a page from the disk. [Module 11](../11-tables-and-constraints/02-primary-keys-and-key-choice.md) covers the choice of keys.

## After an upgrade of the operating system

The sort order of text usually comes from a library of the operating system. If a new version sorts some characters differently, existing indexes on text columns are in the wrong order. Searches then fail to find rows, and unique indexes let duplicates through. PostgreSQL warns about this with `collation version mismatch`. Run `REINDEX` on the affected indexes, and then `ALTER DATABASE ... REFRESH COLLATION VERSION`.

If you suspect an error, the extension `amcheck` checks whether an index is intact.

## A regular check

```mermaid
flowchart TD
    A["Every few months"] --> B{"Invalid indexes?"}
    B -->|yes| C["Drop, solve the<br/>cause, recreate"]
    B -->|no| D{"Unused or<br/>redundant?"}
    D -->|yes| E["Check the five points,<br/>then drop concurrently"]
    D -->|no| F{"Filling far<br/>below 50%?"}
    F -->|yes| G["REINDEX CONCURRENTLY,<br/>look for the cause"]
    F -->|no| H["Foreign keys without index?<br/>Slow queries?"]
```

## Differences in other databases

- **MySQL** can create most indexes without blocking (*online DDL*). With *invisible indexes*, you can switch an index off as a test, before you drop it.
- **Oracle** also has invisible indexes, and `CREATE INDEX ... ONLINE`.
- **SQL Server** has `ONLINE = ON` in some editions, `DISABLE` for indexes, and a view with suggestions for missing indexes.
- PostgreSQL has no command for switching an index off. `hypopg` can hide one from the planner in your own session.

## Common mistakes

- **`CREATE INDEX` without `CONCURRENTLY`** on a large table in production.
- **Not noticing invalid indexes.**
- **Dropping an index because of `idx_scan = 0`**, without checking standby servers and constraints.
- **Creating indexes in advance**, and never checking whether they are used.
- **Regular `REINDEX` without a reason.**

## Interview questions

<details>
<summary><strong>1. How do you create an index on a large table in production?</strong></summary>

With `CREATE INDEX CONCURRENTLY`, outside a transaction, with a `lock_timeout`, and at a quiet time. Afterwards, check that the index is valid, and that queries use it. After a failure, drop the invalid index and try again.

</details>

<details>
<summary><strong>2. How do you find out whether an index can be dropped?</strong></summary>

By `idx_scan` and `last_idx_scan` over a sufficiently long period, on all servers including the standby servers. It must not support a constraint or be needed for a foreign key. Then drop it with `CONCURRENTLY`, observe, and keep the definition for recreating it.

</details>

<details>
<summary><strong>3. What is index bloat, and what do you do about it?</strong></summary>

Pages that are only partly filled after many deletions and updates. The index becomes larger than necessary, and uses more memory. `REINDEX CONCURRENTLY` builds it again. If it recurs, the cause has to be found, such as long transactions or an autovacuum that runs too rarely.

</details>

<details>
<summary><strong>4. Why are random UUIDs unfavourable as a primary key?</strong></summary>

New entries are spread over the entire index. This causes page splits, partly filled pages, more WAL, and poor use of the cache. Keys that increase over time, such as UUID version 7 or an identity column, are added at the end.

</details>

## Exercises

**1.** A migration runs `CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_a ON t (a)`. It was interrupted yesterday, and today it reports success. Is everything all right?

<details>
<summary>Show answer</summary>

Not necessarily. The interruption may have left an invalid index with this name. `IF NOT EXISTS` only checks the name, and skips the creation. Check `pg_index.indisvalid`. A safe migration runs `DROP INDEX CONCURRENTLY IF EXISTS idx_a` first.

</details>

**2.** Show the number and total size of the indexes for each table in the schema `large`.

<details>
<summary>Show answer</summary>

```sql
SELECT relid::regclass AS table_name,
       count(*) AS indexes,
       pg_size_pretty(sum(pg_relation_size(indexrelid))) AS total_size
FROM pg_stat_user_indexes
WHERE schemaname = 'large'
GROUP BY relid
ORDER BY sum(pg_relation_size(indexrelid)) DESC;
```

```text
   table_name    | indexes | total_size
-----------------+---------+------------
 large.orders    |       1 | 21 MB
 large.customers |       1 | 2208 kB
 large.products  |       1 | 2208 kB
(3 rows)
```

</details>

**3.** A table has these indexes: `PRIMARY KEY (id)`, `(id)`, `(customer_id)`, `(customer_id, created_at)`, `(created_at)`, `UNIQUE (email)`, `(email)`. Which are redundant?

<details>
<summary>Show answer</summary>

`(id)` duplicates the primary key, and `(email)` the unique index. `(customer_id)` is the beginning of `(customer_id, created_at)`. `(created_at)` is not redundant, because this column is only in second place in the other index. Three of the seven indexes can go.

</details>

## Summary

- Create and drop indexes in production with `CONCURRENTLY`, and look for invalid leftovers.
- `idx_scan` shows which indexes are used. Check constraints, standby servers and rare tasks before you drop one.
- An index whose columns are the beginning of another is usually redundant.
- `REINDEX CONCURRENTLY` remedies bloat. If it recurs, look for the cause.
- Keys that increase over time keep indexes compact.

---

Previous: [BRIN and Hash Indexes](07-brin-and-hash-indexes.md) | [Module 19 contents](README.md) | Next: [How the Planner Works](../20-query-planner/01-how-the-planner-works.md)
