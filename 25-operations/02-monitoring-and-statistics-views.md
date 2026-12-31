# Monitoring and Statistics Views

Previous: [Server Configuration](01-server-configuration.md) | [Module 25 contents](README.md) | Next: [Backup and Point-in-Time Recovery](03-backup-and-point-in-time-recovery.md)

Most outages announce themselves: the disk fills up over weeks, a replication slot is forgotten, a query gets a little slower every day. Monitoring means noticing this before your users do. PostgreSQL provides all the necessary numbers in views.

**You will learn to:**

- find the right view for a question
- interpret cumulative counters correctly
- decide what should trigger an alert
- proceed systematically when "the database is slow"

## The most important views

| Question | View |
|---|---|
| What is happening right now? | `pg_stat_activity`, `pg_locks` |
| Which queries cost the most? | `pg_stat_statements` ([Module 21](../21-query-tuning/01-finding-slow-queries.md)) |
| How is each database doing? | `pg_stat_database` |
| How are tables and indexes used? | `pg_stat_user_tables`, `pg_stat_user_indexes` |
| Who reads and writes, and how much? | `pg_stat_io` (from version 16) |
| Checkpoints and WAL | `pg_stat_checkpointer`, `pg_stat_wal` |
| Is the archive working? | `pg_stat_archiver` |
| Are the standbys keeping up? | `pg_stat_replication`, `pg_replication_slots` |
| How far has a long operation got? | `pg_stat_progress_vacuum`, `..._create_index`, `..._copy`, `..._basebackup` |

The role for monitoring does not need to be a superuser. Membership of `pg_monitor` is sufficient.

## Counters only ever rise

Most views contain **totals since the last reset**. A single value says little. An invented example:

```text
 datname   | xact_commit | blks_read | temp_files | deadlocks
-----------+-------------+-----------+------------+-----------
 bookstore |    81204417 |  11830022 |       2114 |        37
```

Are 37 deadlocks many? In one hour, yes. In two years, no. A monitoring system therefore queries the values regularly, and calculates the **difference** per second or minute. When you look yourself, take two measurements with some time in between.

One consequence concerns the *cache hit ratio*, which many tools display prominently:

```text
SELECT round(100.0 * blks_hit / nullif(blks_hit + blks_read, 0), 1) AS hit_percent
FROM pg_stat_database WHERE datname = 'bookstore';
```

The value is the average over the entire period, and hides today's change. In addition, a "read" page may have come from the operating system's cache. As an alert, it is not suitable. A sudden drop in its *course* is an interesting hint.

## What is going on right now?

Two sessions want to change the same row, and a third one looks at them. The example uses the course database with the practice accounts of [Module 22](../22-transactions-and-concurrency/README.md), which `\i /concurrency/reset.sql` creates:

```sql
-- Session A
BEGIN;
UPDATE lab.accounts SET balance = 0 WHERE account_id = 1;
-- Session B
UPDATE lab.accounts SET balance = 50 WHERE account_id = 1;
-- Session C
SELECT state, wait_event_type, wait_event, left(query, 45) AS query
FROM pg_stat_activity
WHERE query LIKE 'UPDATE lab%'
ORDER BY state DESC;
-- Session A
ROLLBACK;
```

```text
-- Session A
BEGIN
UPDATE 1

-- Session B
(waits)

-- Session C
        state        | wait_event_type |  wait_event   |                     query
---------------------+-----------------+---------------+-----------------------------------------------
 idle in transaction | Client          | ClientRead    | UPDATE lab.accounts SET balance = 0 WHERE acc
 active              | Lock            | transactionid | UPDATE lab.accounts SET balance = 50 WHERE ac
(2 rows)

-- Session A
ROLLBACK

-- Session B continues
UPDATE 1
```

| Column | Meaning |
|---|---|
| `state` | `active`, `idle`, `idle in transaction` |
| `wait_event_type` | What an active session is waiting for. Empty means that it is calculating |
| `xact_start`, `query_start` | How long the transaction and the statement have been running |
| `query` | The current statement, or with `idle` the **last** one |

The waiting column quickly points in the right direction:

| `wait_event_type` | Usual meaning |
|---|---|
| (empty) | Calculating. Many of them: the processor is the bottleneck |
| `IO` | Reading or writing. Many of them: too much is read, or the disk is too slow |
| `Lock` | Waiting for another transaction ([Module 22](../22-transactions-and-concurrency/06-table-level-locks.md)) |
| `LWLock` | Internal contention, for example with too many connections |
| `Client` | Waiting for the application |
| `IPC` | Waiting for another process, such as parallel helpers or a synchronous standby |

## Space

A full disk is the most common avoidable outage. If there is no space for the WAL, the server stops. This query shows the largest tables, here in the schema of the [large practice tables](../database/README.md#large-practice-tables):

```sql
SELECT relname AS table_name,
       pg_size_pretty(pg_table_size(c.oid)) AS data,
       pg_size_pretty(pg_indexes_size(c.oid)) AS indexes
FROM pg_class AS c
WHERE relkind = 'r' AND relnamespace = 'large'::regnamespace
ORDER BY pg_total_relation_size(c.oid) DESC;
```

```text
 table_name |  data   | indexes
------------+---------+---------
 orders     | 65 MB   | 21 MB
 products   | 17 MB   | 2208 kB
 customers  | 6712 kB | 2208 kB
(3 rows)
```

If the disk fills up although the tables hardly grow, these are the usual suspects:

1. **A replication slot** whose recipient no longer exists. It holds back WAL without limit ([Chapter 4](04-replication.md#replication-slots)).
2. **A failing `archive_command`.** WAL that could not be archived is not deleted.
3. **Bloat**, because an old transaction prevents cleaning up.
4. **Temporary files** of huge sorts. Limit them with `temp_file_limit`.
5. **The server log**, if nobody deletes old files.

> [!WARNING]
> Never delete files in the folder `pg_wal` by hand to gain space. The database can then no longer start. Remove the cause, for example the forgotten slot, and PostgreSQL deletes the files itself.

## What should trigger an alert?

An alert that nobody has to react to is soon ignored. Restrict them to what endangers operation, and look at the rest on a dashboard.

| Alert | Suggested threshold | Why |
|---|---|---|
| A test query does not work | 1 minute | The database is not available |
| Disk space | Over 80%, or full in less than 3 days | It takes time to react |
| Connections | Over 80% of `max_connections` | After that, there are errors |
| Oldest transaction | Over 1 hour | Prevents cleaning up everywhere |
| Replication lag | Over 1 minute, or 1 GB | The standby is outdated |
| WAL held back by a slot | Over 10 GB | The disk fills up |
| Archiving errors | `failed_count` rises | The backup has gaps |
| Last successful backup | Older than 26 hours | Nobody notices otherwise |
| Transaction id age | Over 500 million | [Wraparound](../18-storage-internals/03-vacuum-bloat-and-wraparound.md#transaction-id-wraparound) |
| Error rate and response time | Depends on the application | What users notice |

Two of them as queries. The oldest transaction:

```text
SELECT pid, usename, state, now() - xact_start AS duration, left(query, 60) AS query
FROM pg_stat_activity
WHERE xact_start < now() - interval '1 hour'
ORDER BY xact_start;
```

And the age of the transaction ids, as a percentage of the limit:

```sql
SELECT datname, round(100.0 * age(datfrozenxid) / 2147483647, 0) AS percent_used
FROM pg_database
WHERE datallowconn
ORDER BY datname;
```

```text
  datname  | percent_used
-----------+--------------
 bookstore |            0
 postgres  |            0
 template1 |            0
(3 rows)
```

## Long operations

`CREATE INDEX` or `VACUUM` on a large table can take an hour. The progress views show how far they have got. The output could look like this:

```text
SELECT pid, phase, round(100.0 * blocks_done / nullif(blocks_total, 0), 1) AS percent
FROM pg_stat_progress_create_index;

  pid  |             phase              | percent
-------+--------------------------------+---------
 48213 | building index: scanning table |    37.4
```

## "The database is slow"

A fixed order prevents you from guessing under pressure:

```mermaid
flowchart TD
    A["Is it really the database?"] -->|"compare response time and<br/>time in pg_stat_statements"| B{"What are active<br/>sessions waiting for?"}
    B -->|Lock| C["Find the blocker with<br/>pg_blocking_pids"]
    B -->|IO| D["Which query reads<br/>the most pages?"]
    B -->|nothing| E["Which query uses<br/>the most time?"]
    B -->|Client| F["Application or<br/>network"]
    C --> G["What has changed?<br/>Deployment, volume of data,<br/>statistics, plan"]
    D --> G
    E --> G
```

1. **Is it the database?** If a page takes 3 seconds, but its queries take 20 ms, look elsewhere.
2. **What are the active sessions waiting for?** Group `pg_stat_activity` by `wait_event_type`.
3. **Is one query responsible, or all?** One: look at its plan. All: a shared resource is exhausted, such as the processor, disk, memory or locks.
4. **What is different from yesterday?** Most sudden problems follow a deployment, an import or a changed plan.
5. **Write down what you see before you intervene.** After a restart, the evidence is gone.

In an emergency, `pg_cancel_backend(pid)` cancels a statement, and `pg_terminate_backend(pid)` ends the connection. Never use `kill -9` on a PostgreSQL process: the entire server then restarts.

## Tools

| Tool | Task |
|---|---|
| `postgres_exporter`, Prometheus, Grafana | Collect values, dashboards, alerts |
| pgwatch, pganalyze, Datadog and others | Ready-made monitoring for PostgreSQL |
| pgBadger | Evaluates the server log as a report |
| `auto_explain` | Writes the plans of slow queries to the log |
| The cloud provider's dashboard | Often includes everything for the start |

You do not have to build anything yourself. It is more important that somebody looks at it, and that alerts reach a person.

## Differences in other databases

- **MySQL** has `performance_schema` and the easier `sys` schema, along with `SHOW ENGINE INNODB STATUS`.
- **SQL Server** has *Dynamic Management Views* (`sys.dm_...`) and the *Query Store*, which also keeps old plans. PostgreSQL has no built-in equivalent for the latter.
- **Oracle** has `V$` views and AWR reports, for which a licence is required.

## Common mistakes

- **Looking at totals** without calculating differences.
- **Too many alerts**, so that the important one is missed.
- **Only monitoring whether the process is running**, and not whether a query works.
- **Not monitoring backups.**
- **Restarting first**, and investigating later without evidence.
- **Deleting files in `pg_wal`.**

## Interview questions

<details>
<summary><strong>1. The application is suddenly slow. What do you look at first?</strong></summary>

<code>pg_stat_activity</code>, grouped by state and wait event. It shows within seconds whether the sessions are waiting for locks, the disk or nothing, and whether transactions have been open for long. Next, <code>pg_stat_statements</code> for the queries with the most time, and what was changed recently.

</details>

<details>
<summary><strong>2. The disk with the database is filling up, but the tables are not growing. What are possible causes?</strong></summary>

WAL that is held back: by an abandoned replication slot, a failing <code>archive_command</code>, or a standby that lags far behind. Also temporary files, bloat, or the server log. I check <code>pg_replication_slots</code> and <code>pg_stat_archiver</code> first.

</details>

<details>
<summary><strong>3. Which values trigger an alert at night?</strong></summary>

Only those that need action before the morning: the database does not respond, the disk will soon be full, connections are almost exhausted, replication or archiving has stopped, or the error rate is high. Everything else belongs on a dashboard or in a message during working hours.

</details>

<details>
<summary><strong>4. Why is the cache hit ratio a poor alert?</strong></summary>

It is an average since the last reset, so it reacts slowly. It counts pages from the operating system's cache as misses. And a query that unnecessarily reads millions of cached pages even improves it. Response times and pages per query are more meaningful.

</details>

## Exercises

**1.** At 10:00, `pg_stat_database` shows `xact_commit = 5,000,000` and `deadlocks = 40`. At 10:05, it is 5,090,000 and 43. How many transactions per second are there, and is the number of deadlocks worrying?

<details>
<summary>Show answer</summary>

90,000 / 300 s = 300 transactions per second. Three deadlocks in five minutes are one per 30,000 transactions. If the application repeats them, users do not notice. Nevertheless, it is worth looking in the log to see which statements are involved, because the number usually grows with the load.

</details>

**2.** Write a query that counts the sessions by `state` and `wait_event_type`, without PostgreSQL's background processes and your own session.

<details>
<summary>Show answer</summary>

```text
SELECT state, coalesce(wait_event_type, 'calculating') AS waiting_for, count(*)
FROM pg_stat_activity
WHERE backend_type = 'client backend' AND pid <> pg_backend_pid()
GROUP BY state, waiting_for
ORDER BY count(*) DESC;
```

With `idle`, `Client` is normal: the session is waiting for the application's next statement. Only look at `active` for problems.

</details>

**3.** Monitoring shows: 95 of 100 connections, 90 of them `idle in transaction`, all by the same application, since a deployment 20 minutes ago. What has probably happened, and what do you do?

<details>
<summary>Show answer</summary>

The new version does not end its transactions, for example after an error, or it waits for another service in the middle of one. Immediately: roll back the deployment, and end the hanging sessions with `pg_terminate_backend`. Permanently: `idle_in_transaction_session_timeout`, and an alert for the oldest transaction. Raising `max_connections` would only have delayed the outage.

</details>

## Summary

- The `pg_stat_...` views answer almost every question. Their counters need differences over time.
- `wait_event_type` shows what active sessions are waiting for.
- Alert on disk space, connections, old transactions, replication, archiving and backups.
- Watch out for abandoned replication slots, and never delete files in `pg_wal`.
- When the database is slow, proceed in a fixed order, and secure the evidence before intervening.

---

Previous: [Server Configuration](01-server-configuration.md) | [Module 25 contents](README.md) | Next: [Backup and Point-in-Time Recovery](03-backup-and-point-in-time-recovery.md)
