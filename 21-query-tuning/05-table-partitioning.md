# Table Partitioning

Previous: [Counting and Reporting Queries](04-counting-and-reporting-queries.md) | [Module 21 contents](README.md) | Next: [Tuning Case Studies](06-tuning-case-studies.md)

A partitioned table looks like one table, but consists of several, for example one for each month. This is often recommended as a remedy for slow queries. My measurements show that this is not its real strength. It is excellent at something else: getting rid of old data, and keeping very large tables maintainable.

**You will learn to:**

- create a partitioned table, and understand which partitions are read
- judge when partitioning helps, and when it does harm
- add, detach and remove partitions
- divide an existing table

## Structure

![A query for one day in February reads only the partition for February.](images/partition-pruning.svg)

*Figure 1. The upper table is only a shell. The rows are in the partitions.*

```sql
BEGIN;
CREATE TABLE page_views (
    view_id   bigint GENERATED ALWAYS AS IDENTITY,
    viewed_at timestamptz NOT NULL,
    page      text NOT NULL,
    PRIMARY KEY (view_id, viewed_at)
) PARTITION BY RANGE (viewed_at);

CREATE TABLE page_views_2025_01 PARTITION OF page_views
    FOR VALUES FROM ('2025-01-01') TO ('2025-02-01');
CREATE TABLE page_views_2025_02 PARTITION OF page_views
    FOR VALUES FROM ('2025-02-01') TO ('2025-03-01');
CREATE TABLE page_views_2025_03 PARTITION OF page_views
    FOR VALUES FROM ('2025-03-01') TO ('2025-04-01');

INSERT INTO page_views (viewed_at, page)
SELECT '2025-01-01'::timestamptz + n * interval '5 minutes', '/books/' || n % 12
FROM generate_series(0, 25919) AS n;

SELECT tableoid::regclass AS partition, count(*) FROM page_views GROUP BY 1 ORDER BY 1;

EXPLAIN (COSTS OFF)
SELECT count(*) FROM page_views WHERE viewed_at >= '2025-02-10' AND viewed_at < '2025-02-11';
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
CREATE TABLE
CREATE TABLE
CREATE TABLE
INSERT 0 25920
     partition      | count
--------------------+-------
 page_views_2025_01 |  8928
 page_views_2025_02 |  8064
 page_views_2025_03 |  8928
(3 rows)

                                                                        QUERY PLAN
----------------------------------------------------------------------------------------------------------------------------------------------------------
 Aggregate
   ->  Seq Scan on page_views_2025_02 page_views
         Filter: ((viewed_at >= '2025-02-10 00:00:00+00'::timestamp with time zone) AND (viewed_at < '2025-02-11 00:00:00+00'::timestamp with time zone))
(3 rows)

ROLLBACK
```

You insert into the upper table, and PostgreSQL finds the right partition. When reading, it excludes the partitions that cannot contain a match. This is called **partition pruning**.

The upper limit does not belong to the partition, so there are neither gaps nor overlaps. With `timestamptz`, the limits are interpreted in the time zone of the session when creating, so fix it.

### Three types

| Type | Division | Typical use |
|---|---|---|
| `RANGE` | Ranges | Time: months, days |
| `LIST` | Individual values | Country, tenant |
| `HASH` | By a hash value, evenly | Division without a natural limit |

```sql
BEGIN;
CREATE TABLE offices (office_id int, country text) PARTITION BY LIST (country);
CREATE TABLE offices_eu PARTITION OF offices FOR VALUES IN ('France', 'Germany');
CREATE TABLE offices_asia PARTITION OF offices FOR VALUES IN ('India', 'Japan');

CREATE TABLE sessions (session_id int) PARTITION BY HASH (session_id);
CREATE TABLE sessions_0 PARTITION OF sessions FOR VALUES WITH (MODULUS 2, REMAINDER 0);
CREATE TABLE sessions_1 PARTITION OF sessions FOR VALUES WITH (MODULUS 2, REMAINDER 1);
EXPLAIN (COSTS OFF) SELECT * FROM offices WHERE country = 'India';
EXPLAIN (COSTS OFF) SELECT * FROM sessions WHERE session_id = 7;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
CREATE TABLE
CREATE TABLE
CREATE TABLE
CREATE TABLE
CREATE TABLE
             QUERY PLAN
-------------------------------------
 Seq Scan on offices_asia offices
   Filter: (country = 'India'::text)
(2 rows)

           QUERY PLAN
---------------------------------
 Seq Scan on sessions_1 sessions
   Filter: (session_id = 7)
(2 rows)

ROLLBACK
```

## Does it make queries faster?

I divided the million orders into 35 monthly partitions, and compared them with an ordinary table with indexes:

| Query | Ordinary table | 35 partitions |
|---|---|---|
| Turnover of one month | 2.5 ms (index) | 2.1 ms (one partition completely) |
| Turnover of one customer | 0.02 ms | 0.18 ms |
| Turnover of all orders | 44 ms | 36 ms |

- **With the partition key** in the condition, it is about as fast as a good index.
- **Without the partition key**, it is slower, because every partition has to be searched. Here, by a factor of nine.

A B-tree hardly gets slower with size: a hundred times as many rows are one or two levels more. So partitioning does not replace an index. It helps with reading in special cases: if large parts of a partition are read, if the indexes of the current partition fit into memory and those of the whole table do not, or if the rows are not stored in the order of time, so that a [BRIN index](../19-indexes/07-brin-and-hash-indexes.md#is-the-column-suitable) is not suitable.

## Where it is really good

Deleting a month from the million orders:

| Method | Time | Afterwards |
|---|---|---|
| `DELETE` | 20 to 39 ms | 29,760 dead rows, and change log for each one |
| then `VACUUM` | 29 to 35 ms | The file remains 65 MB in size |
| Detach and drop the partition | **2.5 ms** | The space is free immediately |

With a million rows, this seems harmless. With a billion, `DELETE` takes hours, and puts a strain on the log, the replicas and vacuum. Dropping a partition always takes about the same time, as only files are deleted.

Other advantages for very large tables:

- `VACUUM`, `REINDEX` and `CREATE INDEX` work in manageable pieces.
- Old partitions no longer change, and hardly have to be vacuumed.
- Old partitions can be on cheaper storage, or be archived individually.

## Rules and limits

### The primary key contains the partition key

```sql
BEGIN;
CREATE TABLE events (event_id bigint, happened_at timestamptz NOT NULL) PARTITION BY RANGE (happened_at);
CREATE UNIQUE INDEX ON events (event_id);
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
ERROR:  unique constraint on partitioned table must include all partitioning columns
DETAIL:  UNIQUE constraint on table "events" lacks column "happened_at" which is part of the partition key.
ROLLBACK
```

Each partition has its own index. PostgreSQL has no index over all partitions, and can therefore only guarantee uniqueness if the partition key is included. `PRIMARY KEY (event_id, happened_at)` allows the same `event_id` with two different times. For generated ids, this is no problem in practice. For an email address that must be unique, it is.

For the same reason, a foreign key that refers to a partitioned table must contain both columns.

### Missing partitions

```sql
BEGIN;
CREATE TABLE events (event_id bigint, happened_at timestamptz NOT NULL) PARTITION BY RANGE (happened_at);
CREATE TABLE events_2025_01 PARTITION OF events FOR VALUES FROM ('2025-01-01') TO ('2025-02-01');
INSERT INTO events VALUES (1, '2025-02-01');
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
CREATE TABLE
ERROR:  no partition of relation "events" found for row
DETAIL:  Partition key of the failing row contains (happened_at) = (2025-02-01 00:00:00+00).
ROLLBACK
```

If nobody creates the partition for the next month, all inserts fail at midnight on the first. So:

- Create partitions well in advance with a scheduled job, and **monitor** that they exist.
- The extension `pg_partman` does this for you.
- A `DEFAULT` partition catches rows without a match. But if it contains rows for a new month, you cannot create this month's partition any more, until they have been moved:

```sql
BEGIN;
CREATE TABLE events (event_id bigint, happened_at timestamptz NOT NULL) PARTITION BY RANGE (happened_at);
CREATE TABLE events_default PARTITION OF events DEFAULT;
INSERT INTO events VALUES (1, '2025-02-01');
CREATE TABLE events_2025_02 PARTITION OF events FOR VALUES FROM ('2025-02-01') TO ('2025-03-01');
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
CREATE TABLE
INSERT 0 1
ERROR:  updated partition constraint for default partition "events_default" would be violated by some row
ROLLBACK
```

### Pruning needs the bare column

Just as with indexes, `date_trunc('month', viewed_at) = ...` prevents the exclusion. All partitions are then read. If the value is not known when planning, the partitions are excluded during execution. With a [generic plan](../20-query-planner/01-how-the-planner-works.md#custom-and-generic-plans), you then see `Subplans Removed`. With values from a join, the partitions that were left out are marked `(never executed)`.

### Not too many

Planning time, memory and the number of locks grow with the number of partitions. Some dozens to a few hundred are fine. With thousands, every query that does not contain the key becomes expensive. Daily partitions for ten years are 3,650. Months are usually enough.

## Maintenance

| Task | Command |
|---|---|
| New partition | `CREATE TABLE ... PARTITION OF ...` |
| Remove, but keep the data | `ALTER TABLE t DETACH PARTITION p CONCURRENTLY` |
| Delete | then `DROP TABLE p` |
| Index on all partitions | `CREATE INDEX ON t (...)`, also applies to future ones |
| Index without blocking | `CREATE INDEX ... ON ONLY t`, then `CONCURRENTLY` on each partition, and `ALTER INDEX ... ATTACH PARTITION` |
| Overview | `\d+ t`, or `pg_partition_tree('t')` |
| Statistics for the whole table | `ANALYZE t`, as autovacuum only does the partitions |

`DROP TABLE` on an attached partition blocks the whole table for a moment. `DETACH ... CONCURRENTLY` first avoids this. It cannot run inside a transaction, and is not possible if there is a `DEFAULT` partition.

## Dividing an existing table

An ordinary table cannot be converted. But it can become a partition of a new one. This avoids copying:

```sql
BEGIN;
CREATE TABLE visits (visit_id bigint, visited_at timestamptz NOT NULL);
INSERT INTO visits SELECT n, '2025-01-01'::timestamptz + n * interval '1 hour' FROM generate_series(0, 2000) AS n;

ALTER TABLE visits ADD CONSTRAINT visits_range
    CHECK (visited_at >= '2025-01-01' AND visited_at < '2025-04-01');

ALTER TABLE visits RENAME TO visits_until_2025_03;
CREATE TABLE visits (LIKE visits_until_2025_03) PARTITION BY RANGE (visited_at);
ALTER TABLE visits ATTACH PARTITION visits_until_2025_03
    FOR VALUES FROM ('2025-01-01') TO ('2025-04-01');
CREATE TABLE visits_2025_04 PARTITION OF visits FOR VALUES FROM ('2025-04-01') TO ('2025-05-01');

INSERT INTO visits VALUES (9999, '2025-04-02');
SELECT tableoid::regclass AS partition, count(*) FROM visits GROUP BY 1 ORDER BY 1;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 2001
ALTER TABLE
ALTER TABLE
CREATE TABLE
ALTER TABLE
CREATE TABLE
INSERT 0 1
      partition       | count
----------------------+-------
 visits_until_2025_03 |  2001
 visits_2025_04       |     1
(2 rows)

ROLLBACK
```

The `CHECK` constraint proves that all rows are in the range. Without it, `ATTACH` would read the whole table, while blocking all access to it, even reading. In production, create it with `NOT VALID` and validate it afterwards, as in [Module 14](../14-schema-migrations/02-ddl-locks-and-safe-changes.md). Primary keys, foreign keys and identity columns need additional steps, so practise the change on a copy.

## Should you partition?

```mermaid
flowchart TD
    A{"Is old data deleted<br/>or archived regularly?"} -->|yes| B{"Many millions<br/>of rows?"}
    B -->|yes| P["Partition by time"]
    B -->|no| D["DELETE in batches<br/>is enough"]
    A -->|no| E{"Does the table exceed the<br/>memory, or does vacuum<br/>take too long?"}
    E -->|yes| F{"Do nearly all queries<br/>contain the key?"}
    F -->|yes| P2["Partitioning<br/>can help"]
    F -->|no| N["Rather not"]
    E -->|no| G["An index is enough"]
```

As a rule of thumb, think about it from about 100 GB, or when the table is larger than the server's memory. If you know from the start that a table grows without limit and only recent data is needed (logs, measurements, events), do it right away. It is much easier then than later.

## Differences in other databases

- **MySQL** has `RANGE`, `LIST`, `HASH` and `KEY`. Every unique key must contain the partition key there too, and foreign keys are not possible with partitioned tables.
- **Oracle** and **SQL Server** offer indexes over all partitions (*global indexes*), and thus uniqueness without the key. Dropping a partition is more complex as a result.
- **Oracle** can create new partitions automatically (*interval partitioning*).
- **TimescaleDB**, an extension for PostgreSQL, does this for time series, and compresses old sections.

## Common mistakes

- **Partitioning in place of an index.**
- **A key that is missing in most queries.**
- **Forgetting future partitions.**
- **Thousands of tiny partitions.**
- **Relying on the uniqueness of the id alone.**
- **Confusing partitioning with sharding.** Partitions are in the same database on the same server. Sharding distributes data over several servers ([Module 26](../26-scaling-and-ecosystem/02-sharding.md)).

## Interview questions

<details>
<summary><strong>1. What is partition pruning?</strong></summary>

The planner compares the condition with the limits of the partitions, and leaves out those that cannot contain a match. For this, the partition key has to appear in the condition without a function. If the value only becomes known during execution, as with a generic plan or a join, it happens then.

</details>

<details>
<summary><strong>2. When do you partition a table, and when not?</strong></summary>

I do when old data is removed regularly, or when the table is so large that maintenance and memory become a problem, and the queries contain the key. I do not when only individual queries are slow. An index is simpler, and just as fast.

</details>

<details>
<summary><strong>3. Why does the primary key have to contain the partition key?</strong></summary>

Indexes exist per partition. To check uniqueness over all partitions, PostgreSQL would have to look into each one when inserting. If the key is included, equal values can only be in the same partition.

</details>

<details>
<summary><strong>4. How do you remove data older than 12 months from a table with a billion rows?</strong></summary>

If it is partitioned by month: detach the oldest partition with `DETACH ... CONCURRENTLY`, archive it if necessary, and drop it. This takes a moment, and leaves no dead rows. If it is not partitioned: delete in small batches, and plan to change to partitions.

</details>

## Exercises

**1.** Suggest a partitioning, or explain why there should be none: (a) sensor readings, 50 million per day, kept for 90 days. (b) 200,000 customers. (c) orders, 10 million, kept for ever, queried by customer.

<details>
<summary>Show answer</summary>

(a) `RANGE` by day, about 90 partitions, and one is dropped each day. (b) None, the table is small. (c) None. Queries do not contain the date, so all partitions would have to be searched. An index on `customer_id` is right.

</details>

**2.** Create a table `logs` with partitions for January and February 2025, insert one row for each month, detach January, and check what `logs` still contains.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE TABLE logs (logged_at timestamptz NOT NULL, message text) PARTITION BY RANGE (logged_at);
CREATE TABLE logs_2025_01 PARTITION OF logs FOR VALUES FROM ('2025-01-01') TO ('2025-02-01');
CREATE TABLE logs_2025_02 PARTITION OF logs FOR VALUES FROM ('2025-02-01') TO ('2025-03-01');
INSERT INTO logs VALUES ('2025-01-15', 'January'), ('2025-02-15', 'February');
ALTER TABLE logs DETACH PARTITION logs_2025_01;
SELECT message FROM logs;
SELECT message FROM logs_2025_01;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
CREATE TABLE
CREATE TABLE
INSERT 0 2
ALTER TABLE
 message
----------
 February
(1 row)

 message
---------
 January
(1 row)

ROLLBACK
```

The detached partition continues to exist as an independent table.

</details>

**3.** Write a statement that generates the `CREATE TABLE` commands for all months of 2026.

<details>
<summary>Show answer</summary>

```sql
SELECT format('CREATE TABLE page_views_%s PARTITION OF page_views FOR VALUES FROM (%L) TO (%L);',
              to_char(m, 'YYYY_MM'), m::date, (m + interval '1 month')::date) AS command
FROM generate_series('2026-01-01'::timestamp, '2026-12-01', '1 month') AS m
LIMIT 3;
```

```text
                                                  command
-----------------------------------------------------------------------------------------------------------
 CREATE TABLE page_views_2026_01 PARTITION OF page_views FOR VALUES FROM ('2026-01-01') TO ('2026-02-01');
 CREATE TABLE page_views_2026_02 PARTITION OF page_views FOR VALUES FROM ('2026-02-01') TO ('2026-03-01');
 CREATE TABLE page_views_2026_03 PARTITION OF page_views FOR VALUES FROM ('2026-03-01') TO ('2026-04-01');
(3 rows)
```

Without `LIMIT`, all twelve appear. In `psql`, end the query with `\gexec` in place of the semicolon, and the commands are executed immediately.

</details>

## Summary

- A partitioned table consists of independent tables, divided by range, list or hash.
- Its greatest strength is removing old data in milliseconds.
- For individual queries, it is seldom faster than an index, and slower without the key.
- Primary keys have to contain the partition key.
- Create future partitions automatically, and monitor this.

---

Previous: [Counting and Reporting Queries](04-counting-and-reporting-queries.md) | [Module 21 contents](README.md) | Next: [Tuning Case Studies](06-tuning-case-studies.md)
