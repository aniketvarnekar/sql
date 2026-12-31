# Vacuum, Bloat and Wraparound

Previous: [MVCC and Row Visibility](02-mvcc-and-row-visibility.md) | [Module 18 contents](README.md) | Next: [HOT Updates and Fillfactor](04-hot-updates-and-fillfactor.md)

Every `UPDATE` and `DELETE` leaves a dead row version behind. `VACUUM` clears them up. Usually this happens automatically, and you never notice. When it stops working, you notice it very clearly: tables grow to ten times their size, queries become slower every week, and in the extreme case the database refuses to write at all. This chapter explains how vacuum works, and how to see in time that something is wrong.

**You will learn to:**

- explain what `VACUUM` does, and what it does not do
- understand when autovacuum becomes active, and adjust it for large tables
- find the reasons for bloat, and remedy it
- understand why transaction ids have to be "frozen"

## What VACUUM does

![DELETE marks rows, VACUUM frees the space, and only VACUUM FULL makes the file smaller.](images/vacuum-steps.svg)

*Figure 1. An ordinary `VACUUM` makes space reusable, but does not return it.*

`VACUUM` has several tasks:

1. **Remove dead versions**, first from the indexes, and then from the table. The space is then available for new rows of the same table.
2. **Maintain the visibility map.** It marks pages whose rows are visible to everyone. This makes [index-only scans](../19-indexes/03-covering-indexes-and-index-only-scans.md) possible, and lets the next vacuum skip these pages.
3. **Freeze old rows** (see below).
4. With `VACUUM ANALYZE`, additionally **update the statistics** for the planner.

It runs alongside normal operation. Others can read and write in the meantime.

```sql
CREATE TEMP TABLE log_entries AS SELECT n AS entry_id, repeat('x', 60) AS note FROM generate_series(1, 100000) AS n;
SELECT pg_size_pretty(pg_relation_size('log_entries')) AS at_start;

DELETE FROM log_entries WHERE entry_id <= 50000;
VACUUM log_entries;
SELECT pg_size_pretty(pg_relation_size('log_entries')) AS first_half_deleted;

INSERT INTO log_entries SELECT n, repeat('x', 60) FROM generate_series(1, 50000) AS n;
SELECT pg_size_pretty(pg_relation_size('log_entries')) AS filled_again;

DELETE FROM log_entries WHERE entry_id > 90000;
VACUUM log_entries;
SELECT pg_size_pretty(pg_relation_size('log_entries')) AS end_deleted;
```

```text
SELECT 100000
 at_start
----------
 10 MB
(1 row)

DELETE 50000
VACUUM
 first_half_deleted
--------------------
 10 MB
(1 row)

INSERT 0 50000
 filled_again
--------------
 10 MB
(1 row)

DELETE 10000
VACUUM
 end_deleted
-------------
 8896 kB
(1 row)
```

After the first deletion, the file is just as large, but the new rows found room in it. In the second case, the deleted rows were at the *end* of the file. Empty pages there can be cut off, and the file shrinks.

## Autovacuum

A background process checks every minute which tables need cleaning. By default, a table is due when the number of dead rows exceeds this value:

```text
50 + 20% of the rows in the table       (at most 100 million, from version 18)
```

```sql
SELECT to_char(rows, '999,999,999,999') AS rows_in_table,
       to_char(least(50 + 0.2 * rows, 100000000), '999,999,999') AS dead_rows_before_vacuum
FROM (VALUES (1000::numeric), (100000), (10000000), (1000000000)) AS v (rows);
```

```text
  rows_in_table   | dead_rows_before_vacuum
------------------+-------------------------
            1,000 |          250
          100,000 |       20,050
       10,000,000 |    2,000,050
    1,000,000,000 |  100,000,000
(4 rows)
```

For small tables, this is right. For large ones, 20% is too much. Two million dead rows accumulate in a table with ten million rows before anything happens. Set a lower value for such tables:

```sql
BEGIN;
CREATE TABLE sensor_readings (reading_id bigint, value numeric);
ALTER TABLE sensor_readings SET (
    autovacuum_vacuum_scale_factor = 0.01,
    autovacuum_analyze_scale_factor = 0.01
);
SELECT reloptions FROM pg_class WHERE relname = 'sensor_readings';
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
ALTER TABLE
                                 reloptions
----------------------------------------------------------------------------
 {autovacuum_vacuum_scale_factor=0.01,autovacuum_analyze_scale_factor=0.01}
(1 row)

ROLLBACK
```

> [!IMPORTANT]
> If autovacuum disturbs normal operation, the answer is almost never to switch it off, but to let it run **more often**. Then there is less to do each time. Switched off, the problem only grows.

Autovacuum pauses regularly in order not to overload the disks. If it cannot keep up with a large system, increase `autovacuum_vacuum_cost_limit` and the number of processes. It does not process temporary tables. Run `ANALYZE` yourself after filling one.

New rows are counted separately. After about 1,000 inserts plus 20% of the table, autovacuum also runs for a table that is only added to, mainly to keep the visibility map up to date.

After a mass change, start `VACUUM ANALYZE` yourself instead of waiting for autovacuum.

## When cleaning does not work

The most common cause is not vacuum itself, but something that forces it to keep old versions. I changed 100,000 rows while another session had an open transaction with an older snapshot:

```text
VACUUM VERBOSE q;
tuples: 0 removed, 200000 remain, 100000 are dead but not yet removable
```

After the end of the other transaction:

```text
VACUUM VERBOSE q;
tuples: 100000 removed, 100000 remain, 0 are dead but not yet removable
```

"Dead but not yet removable" is the key phrase. These can be the reasons:

| Cause | How to find it |
|---|---|
| Long or forgotten transaction | `pg_stat_activity`, columns `backend_xmin` (snapshot) and `backend_xid` (has changed something) |
| Transaction in the state `idle in transaction` | `pg_stat_activity`, column `state` |
| [Replication slot](../25-operations/04-replication.md#replication-slots), a bookmark for a standby server, whose recipient has disappeared | `pg_replication_slots` |
| Prepared transaction of a [two-phase commit](../26-scaling-and-ecosystem/02-sharding.md#transactions) that was never completed | `pg_prepared_xacts` |
| Long query on a standby server with `hot_standby_feedback` | On the standby server |

This query shows the sessions that are holding back the cleaning:

```text
SELECT pid, state, greatest(age(backend_xid), age(backend_xmin)) AS transactions_behind,
       now() - xact_start AS open_for, left(query, 60) AS query
FROM pg_stat_activity
WHERE backend_xid IS NOT NULL OR backend_xmin IS NOT NULL
ORDER BY transactions_behind DESC
LIMIT 5;
```

As a precaution, set `idle_in_transaction_session_timeout`, for example to one minute. PostgreSQL then ends sessions that leave a transaction open and do nothing.

## Bloat

**Bloat** is the space that a table or an index occupies beyond what it needs. A little is normal and even useful, as new rows find room there. It becomes a problem when most of a table is empty. Every full scan reads the empty space too.

I continued the example from the previous chapter, a table with one million rows that was updated three times:

| Step | Table | Index |
|---|---|---|
| After three updates | 386 MB | 47 MB |
| After `VACUUM` | 386 MB, of which 75% free | 47 MB |
| After a fourth update | 386 MB | |
| After `VACUUM FULL` | 96 MB | 21 MB |

The fourth update did not enlarge the table any more, as there was enough free space. With regular vacuum, it would never have become so large. In a second test, I ran `VACUUM` after each of four updates of all rows. The table doubled with the first update, and then stayed at this size.

To find candidates, begin with the statistics:

```text
SELECT relname, n_live_tup, n_dead_tup,
       round(100.0 * n_dead_tup / nullif(n_live_tup + n_dead_tup, 0), 1) AS dead_percent,
       last_autovacuum, last_autoanalyze
FROM pg_stat_user_tables
ORDER BY n_dead_tup DESC
LIMIT 10;
```

This shows dead rows, but not free space. The extension `pgstattuple` measures the actual state. It reads the whole table to do this:

```sql
BEGIN;
CREATE EXTENSION pgstattuple;
CREATE TEMP TABLE t AS SELECT n, repeat('x', 60) AS pad FROM generate_series(1, 10000) AS n;
DELETE FROM t WHERE n % 4 <> 0;
SELECT tuple_count, dead_tuple_count, dead_tuple_percent, free_percent FROM pgstattuple('t');
ROLLBACK;
```

```text
BEGIN
CREATE EXTENSION
SELECT 10000
DELETE 7500
 tuple_count | dead_tuple_count | dead_tuple_percent | free_percent
-------------+------------------+--------------------+--------------
        2500 |             7500 |              63.66 |         1.22
(1 row)

ROLLBACK
```

### Remedies

| Method | Lock | Effect |
|---|---|---|
| `VACUUM` | None that disturbs | Space becomes reusable. Usually enough |
| `VACUUM FULL` | `ACCESS EXCLUSIVE`: nobody can read or write | New, compact file. Needs space for a second copy |
| `REINDEX CONCURRENTLY` | None that disturbs | New, compact index |
| Extension `pg_repack` | Only briefly | Like `VACUUM FULL`, during operation |

`VACUUM FULL` is not a routine measure. If a table regularly reaches the same size again, it needs this space. Use it after a one-off mass deletion, in a maintenance window. If you regularly delete large amounts by date, partitions are the better solution ([Module 21](../21-query-tuning/05-table-partitioning.md)).

## Transaction id wraparound

Transaction ids have 32 bits, so there are about 4 billion. Then the count starts again from the beginning. PostgreSQL compares them in a circle: 2 billion ids are considered to be "in the past", and 2 billion "in the future".

Without a countermeasure, a row that is more than 2 billion transactions old would suddenly be in the future, and disappear. The countermeasure is **freezing**. Vacuum marks old versions as "visible to everyone for ever". Their `xmin` then no longer matters.

```mermaid
flowchart TD
    A["Row is new"] -->|"50 million transactions"| B["Frozen when vacuum<br/>visits the page"]
    B -->|"200 million"| C["Autovacuum is forced,<br/>even if it is switched off"]
    C -->|"1.6 billion"| D["Emergency: vacuum without pauses,<br/>indexes are skipped"]
    D -->|"about 2.1 billion"| E["The database accepts<br/>no more writes"]
```

Normally, you will never get beyond the forced autovacuum, which is harmless. The last two steps occur only if vacuum has been prevented for weeks, for the reasons in the table above. Monitor the age of the oldest unfrozen transaction:

```text
SELECT datname, age(datfrozenxid) AS age,
       round(100.0 * age(datfrozenxid) / 2147483647, 1) AS percent
FROM pg_database
ORDER BY age DESC;
```

An alarm at 500 million gives you enough time. The cure is always the same: remove whatever is holding back vacuum, and then run `VACUUM` on the affected tables, not `VACUUM FULL`.

Two practical notes:

- Each transaction with a change uses up an id. Combining a million single inserts into batches saves not only time, but ids as well.
- An autovacuum with the note *to prevent wraparound* is not a malfunction. Do not cancel it.

## Differences in other databases

- **MySQL (InnoDB)** and **Oracle** keep old versions in the undo log, where a background process clears them. Tables can still become fragmented, and `OPTIMIZE TABLE` or a reorganisation helps.
- **SQL Server** removes deleted rows with a *ghost cleanup* process, and has index reorganisation.
- **SQLite** has a command `VACUUM`, which corresponds to `VACUUM FULL`.

## Common mistakes

- **Switching off autovacuum.**
- **Running `VACUUM FULL` every night.**
- **Expecting the disk to have more space after `DELETE`.**
- **Leaving the 20% threshold** for tables with hundreds of millions of rows.
- **Forgotten replication slots and open transactions.**
- **Cancelling an anti-wraparound vacuum.**

## Interview questions

<details>
<summary><strong>1. What does <code>VACUUM</code> do, and why does PostgreSQL need it?</strong></summary>

PostgreSQL keeps old row versions in the table. `VACUUM` removes those that no transaction can see any more, and makes their space reusable. It also maintains the visibility map, and freezes old rows. Without it, tables grow without limit, and transaction ids run out.

</details>

<details>
<summary><strong>2. What is the difference between <code>VACUUM</code> and <code>VACUUM FULL</code>?</strong></summary>

`VACUUM` works during normal operation, and frees space within the file, which usually keeps its size. `VACUUM FULL` writes the table again without gaps, returns the space to the operating system, but locks the table completely.

</details>

<details>
<summary><strong>3. A table keeps growing, although autovacuum is running. What do you check?</strong></summary>

Whether dead rows "cannot yet be removed": long transactions, `idle in transaction`, replication slots, prepared transactions. Then whether autovacuum starts often enough for the size of the table, and is not constantly interrupted or too slow. And finally whether the table simply has more rows.

</details>

<details>
<summary><strong>4. What is transaction id wraparound?</strong></summary>

Transaction ids are 32-bit numbers and are reused in a circle. Without freezing, very old rows would appear to be in the future. Vacuum therefore marks old rows as frozen. If this is prevented for too long, PostgreSQL stops accepting writes in order to protect the data.

</details>

## Exercises

**1.** A table has 200 million rows, and 2 million are updated each day. How often does autovacuum run with the defaults? And with a scale factor of 0.01?

<details>
<summary>Show answer</summary>

The default threshold is 40 million dead rows, which is reached after 20 days. With 0.01 it is 2 million, so once a day. The table then contains much less waste, and each run is shorter.

</details>

**2.** After deleting 90% of a table with 300 GB, the disk is still full. What are your options?

<details>
<summary>Show answer</summary>

`VACUUM` makes the space reusable, but does not return it. `VACUUM FULL` or `pg_repack` need space for the new table of about 30 GB, and `VACUUM FULL` locks the table. An alternative is to create a new table with the remaining rows, and to swap them. If the table fills up again soon, nothing needs to be done. For the future: partition by date, and drop old partitions.

</details>

**3.** Create a temporary table with 10,000 rows, delete every second one, and run `VACUUM`. Does the file become smaller? What if you use `VACUUM FULL`?

<details>
<summary>Show answer</summary>

```sql
CREATE TEMP TABLE t AS SELECT n, repeat('x', 60) AS pad FROM generate_series(1, 10000) AS n;
SELECT pg_relation_size('t') / 8192 AS pages;
DELETE FROM t WHERE n % 2 = 0;
VACUUM t;
SELECT pg_relation_size('t') / 8192 AS after_vacuum;
VACUUM FULL t;
SELECT pg_relation_size('t') / 8192 AS after_vacuum_full;
```

```text
SELECT 10000
 pages
-------
   128
(1 row)

DELETE 5000
VACUUM
 after_vacuum
--------------
          128
(1 row)

VACUUM
 after_vacuum_full
-------------------
                62
(1 row)
```

Every page still contains live rows, so none can be cut off. Only the new file is half the size.

</details>

## Summary

- `VACUUM` makes the space of dead versions reusable. The file usually keeps its size.
- Autovacuum begins at 20% dead rows. Lower this value for large tables.
- If dead rows cannot be removed, look for old transactions and replication slots.
- `VACUUM FULL` shrinks a table, but locks it. Use it only in exceptional cases.
- Freezing prevents old rows from being lost when transaction ids are reused. Monitor the age.

---

Previous: [MVCC and Row Visibility](02-mvcc-and-row-visibility.md) | [Module 18 contents](README.md) | Next: [HOT Updates and Fillfactor](04-hot-updates-and-fillfactor.md)
