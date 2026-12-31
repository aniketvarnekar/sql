# Finding Slow Queries

Previous: [Sorting, Memory and Parallelism](../20-query-planner/06-sorting-memory-and-parallelism.md) | [Module 21 contents](README.md) | Next: [Query Rewriting](02-query-rewriting.md)

Before you improve a query, you have to know which one. Guessing is seldom right: the query everyone complains about is often not the one that burdens the server. This chapter shows how to find the right one with numbers, and how to work so that you can prove an improvement.

**You will learn to:**

- find the most expensive queries with `pg_stat_statements`
- log slow queries, and see what is running right now
- recognise tables that lack an index
- proceed in small, measurable steps

## Total time, not longest time

![A query of 2 ms with 400,000 calls costs more in total than a report of 9 seconds that runs twice.](images/total-time.svg)

*Figure 1. An example with invented numbers. The total decides how busy the server is.*

There are two different questions:

| Question | Sort by |
|---|---|
| What burdens the server? | Total time = calls × average time |
| What do users have to wait for? | Average time, or the slowest 5% |

If a query of 2 ms runs 400,000 times an hour, a saving of 1 ms helps more than halving the report. And perhaps it should not be executed so often in the first place.

## pg_stat_statements

This extension counts, for each type of query, how often it ran, and how long it took. It is the most important tool for this task. It is included with PostgreSQL, but has to be loaded when the server starts. In this course, `docker-compose.yml` does this:

```text
command: ["postgres", "-c", "shared_preload_libraries=pg_stat_statements"]
```

> [!NOTE]
> If your container has been running since before this module was added, execute `docker compose up -d --wait` once. The container is recreated, and your data is preserved. Without Docker, set `shared_preload_libraries` in `postgresql.conf` and restart the server.

The view is then created in each database in which you want to use it, with `CREATE EXTENSION pg_stat_statements`. Here, we do so inside a transaction, so that nothing remains:

```sql
BEGIN;
CREATE EXTENSION pg_stat_statements;
SELECT pg_stat_statements_reset() IS NOT NULL AS reset;

SELECT count(*) FROM large.orders WHERE customer_id = 5;
SELECT count(*) FROM large.orders WHERE customer_id = 6;
SELECT count(*) FROM large.orders WHERE customer_id = 7;
SELECT status FROM large.orders WHERE order_id = 1;
SELECT status FROM large.orders WHERE order_id IN (1, 2, 3);
SELECT status FROM large.orders WHERE order_id IN (1, 2, 3, 4, 5);

SELECT query, calls, rows, shared_blks_hit + shared_blks_read AS pages
FROM pg_stat_statements
WHERE query LIKE '%large.orders%'
ORDER BY pages DESC;
ROLLBACK;
```

```text
BEGIN
CREATE EXTENSION
 reset
-------
 t
(1 row)

 count
-------
    10
(1 row)

 count
-------
    10
(1 row)

 count
-------
    10
(1 row)

 status
---------
 shipped
(1 row)

  status
-----------
 shipped
 delivered
 cancelled
(3 rows)

  status
-----------
 shipped
 delivered
 cancelled
 delivered
 delivered
(5 rows)

                               query                               | calls | rows | pages
-------------------------------------------------------------------+-------+------+-------
 SELECT count(*) FROM large.orders WHERE customer_id = $1          |     3 |    3 | 25002
 SELECT status FROM large.orders WHERE order_id IN ($1 /*, ... */) |     2 |    8 |     8
 SELECT status FROM large.orders WHERE order_id = $1               |     1 |    1 |     4
(3 rows)

ROLLBACK
```

The values were replaced by `$1`, so that the same query with different values counts as one. Lists of different lengths are also combined (since version 18).

The first line is conspicuous at once: three calls, three rows in the result, and 25,002 pages. An index is missing.

The columns you need most often:

| Column | Meaning |
|---|---|
| `calls` | Number of executions |
| `total_exec_time`, `mean_exec_time` | Total and average time in ms |
| `max_exec_time`, `stddev_exec_time` | Longest time, and spread |
| `rows` | Rows returned or changed, in total |
| `shared_blks_hit`, `shared_blks_read` | Pages from memory, and from outside |
| `temp_blks_written` | Temporary files: sorts or hash tables were too large |
| `wal_bytes` | Amount of change log produced |

A query for daily use:

```text
SELECT round(total_exec_time::numeric / 1000) AS total_seconds,
       calls,
       round(mean_exec_time::numeric, 1) AS mean_ms,
       round((100 * total_exec_time / sum(total_exec_time) OVER ())::numeric, 1) AS percent,
       round((shared_blks_hit + shared_blks_read)::numeric / calls) AS pages_per_call,
       round(rows::numeric / calls, 1) AS rows_per_call,
       left(query, 80) AS query
FROM pg_stat_statements
ORDER BY total_exec_time DESC
LIMIT 20;
```

How to read it:

| You see | Suspicion |
|---|---|
| Many pages, few rows per call | A missing index |
| Extremely many calls, each one fast | A loop in the application ([Module 23](../23-application-integration/03-orms-and-the-n-plus-one-problem.md#the-n1-problem)), or a missing cache |
| Many rows per call | The application fetches more than it shows |
| High spread | Different values, waiting for locks, or a cold cache |
| Temporary files | See [`work_mem`](../20-query-planner/06-sorting-memory-and-parallelism.md#work_mem) |

The numbers are totals since the last reset. To examine a problem of today, compare two points in time, or reset the statistics before a test.

## Logging slow queries

`pg_stat_statements` shows averages. For single outliers with their real values, use the server's log:

```text
ALTER SYSTEM SET log_min_duration_statement = '500ms';
SELECT pg_reload_conf();
```

From then on, every statement that takes longer than 500 ms is written to the log, with its duration. Start with a high limit, and lower it gradually. `auto_explain` additionally writes the [plan](../20-query-planner/02-reading-explain-analyze.md#plans-from-production).

> [!WARNING]
> The log then contains the values of the queries, and thus possibly personal data. Treat it accordingly.

Also helpful: `log_lock_waits = on` (off by default) and `log_temp_files = 0`.

## What is running now?

If the server is slow right now, look at `pg_stat_activity`:

```text
SELECT pid, now() - query_start AS running_for, state, wait_event_type, wait_event, left(query, 60) AS query
FROM pg_stat_activity
WHERE state <> 'idle' AND pid <> pg_backend_pid()
ORDER BY query_start;
```

| `wait_event_type` | Meaning |
|---|---|
| empty | Is using the processor |
| `IO` | Is waiting for the disk |
| `Lock` | Is waiting for another transaction. Then the query itself is not the problem ([Module 22](../22-transactions-and-concurrency/06-table-level-locks.md#finding-the-cause-of-a-blockage)) |
| `Client` | Is waiting for the application |

A query can be stopped with `SELECT pg_cancel_backend(pid)`. For web applications, set a limit, so that a single query cannot block everything: `ALTER ROLE app SET statement_timeout = '10s'`.

## Tables that are often read completely

The statistics of the tables show where indexes could be missing:

```text
SELECT relname, seq_scan, seq_tup_read, idx_scan, n_live_tup
FROM pg_stat_user_tables
WHERE n_live_tup > 10000
ORDER BY seq_tup_read DESC
LIMIT 10;
```

A large table with many `seq_scan` and a high `seq_tup_read` is a candidate. Then use `pg_stat_statements` to find the query belonging to it.

## A method

```mermaid
flowchart LR
    A["Measure the<br/>current state"] --> B["Find the most<br/>expensive query"]
    B --> C["Read its plan with<br/>typical values"]
    C --> D["Change<br/>one thing"]
    D --> E["Measure again"]
    E -->|better| F["Keep, and check<br/>in production"]
    E -->|not better| G["Undo"]
    G --> C
    F --> B
```

1. **Set a goal.** "The list should appear in 100 ms" can be checked, and "faster" cannot. It also tells you when to stop.
2. **Use realistic data.** With 100 rows, every query is fast. The plan can be completely different with a million.
3. **Use typical and extreme values.** The customer with one order, and the one with 50,000.
4. **Measure several times**, and discard the first run. Compare the number of pages (`BUFFERS`) too, which fluctuates far less than the time.
5. **Change one thing at a time.** Otherwise, you do not know what helped.
6. **Undo what did not help.** An index without a benefit slows down every write.

Which measure first? This order has proved useful:

| Step | Effort | Typical gain |
|---|---|---|
| Do not execute the query at all, or less often | small | everything |
| Update statistics | small | large, if they were wrong |
| Suitable index | small | very large |
| Rewrite the query | medium | large |
| Prepare the result (summary table) | medium | very large for reports |
| Change the schema, partitions | large | depends |
| Larger server | money | rarely more than 2 to 4 times |

## Differences in other databases

- **MySQL**: the *slow query log* and the `performance_schema`, clearly presented in the schema `sys`.
- **SQL Server**: the *Query Store* also keeps older plans, and shows when a plan has become worse.
- **Oracle**: AWR reports and `V$SQL`.
- Cloud providers usually have their own displays for PostgreSQL that are based on `pg_stat_statements`.

## Common mistakes

- **Optimising the query that is slowest once**, and not the one with the greatest total time.
- **Testing on a small development database.**
- **Changing five things at once.**
- **Regarding the time in the database as the whole time.** The network, the connection pool and the application also need time.
- **Not checking afterwards in production.**

## Interview questions

<details>
<summary><strong>1. The database is overloaded. How do you find the cause?</strong></summary>

First I look at `pg_stat_activity`: what is running, and what is it waiting for? If it is waiting for locks, I look for the blocker. If the processor or disk is busy, I sort `pg_stat_statements` by total time, and look at the first queries: pages per call, calls and rows. Then I examine the plan of the most expensive one.

</details>

<details>
<summary><strong>2. Why do you sort by total time, and not by average time?</strong></summary>

The total time shows what burdens the server. A very fast query with hundreds of thousands of calls can need more than a slow report. The average is relevant if it is about the waiting time of individual users.

</details>

<details>
<summary><strong>3. What does <code>pg_stat_statements</code> not show?</strong></summary>

Concrete values, execution plans, single outliers with their point in time, and queries that were cancelled. It also cannot tell whether the time was spent calculating or waiting for a lock. For this, there are the log, `auto_explain` and `pg_stat_activity`.

</details>

<details>
<summary><strong>4. A query is fast in the test environment and slow in production. What may be the reasons?</strong></summary>

Less data, a different distribution or outdated statistics, and thus a different plan. Also different indexes or settings, simultaneous load, locks, a cold cache, or a generic plan with prepared statements.

</details>

## Exercises

**1.** Which query do you examine first? (a) 1,200 ms, 50 calls per hour. (b) 15 ms, 20,000 calls per hour. (c) 0.4 ms, 100,000 calls per hour.

<details>
<summary>Show answer</summary>

(b): 300 seconds per hour. (a) needs 60 seconds, and (c) 40 seconds. If users complain about the waiting time in (a), it can still be more important to them.

</details>

**2.** In `pg_stat_statements` you find: `calls = 1000`, `rows = 1000`, `shared_blks_hit = 8,334,000`. What do you conclude?

<details>
<summary>Show answer</summary>

Each call returns one row, and reads 8,334 pages for it, which is the entire table (65 MB). Everything comes from memory, so each call takes "only" some 30 ms and goes unnoticed. A suitable index reduces it to 4 or 5 pages.

</details>

**3.** Write down a goal for "the order list is too slow" that can be checked.

<details>
<summary>Show answer</summary>

For example: "The query for the 20 latest orders of a customer takes less than 10 ms for 95% of the calls, measured in production over a day, including for customers with more than 10,000 orders."

</details>

## Summary

- Sort by total time to relieve the server, and by average time to help waiting users.
- `pg_stat_statements` shows the queries, the log shows outliers, and `pg_stat_activity` the present.
- Many pages for few rows point to a missing index.
- Change one thing at a time, and measure before and after with realistic data.

---

Previous: [Sorting, Memory and Parallelism](../20-query-planner/06-sorting-memory-and-parallelism.md) | [Module 21 contents](README.md) | Next: [Query Rewriting](02-query-rewriting.md)
