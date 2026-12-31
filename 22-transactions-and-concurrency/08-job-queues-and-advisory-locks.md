# Job Queues and Advisory Locks

Previous: [Deadlocks](07-deadlocks.md) | [Module 22 contents](README.md) | Next: [Parameterised Queries and SQL Injection](../23-application-integration/01-parameterised-queries-and-sql-injection.md)

Sending emails, creating invoices, resizing images: such work is done in the background. Several processes fetch jobs from a queue, and no job may be done twice or be lost. PostgreSQL can do this very well, without an additional system. The second half of the chapter covers locks that do not belong to any row: *advisory locks*.

**You will learn to:**

- build a job queue with `FOR UPDATE SKIP LOCKED`
- deal with crashes, repetitions and faulty jobs
- use advisory locks for tasks that may only run once
- judge when you need a real message broker

## The naive attempt

Two workers look for the next waiting job at the same time:

```sql
-- Session A
BEGIN;
SELECT job_id, task FROM lab.jobs WHERE status = 'waiting' ORDER BY job_id LIMIT 1;
-- Session B
BEGIN;
SELECT job_id, task FROM lab.jobs WHERE status = 'waiting' ORDER BY job_id LIMIT 1;
COMMIT;
-- Session A
COMMIT;
```

```text
-- Session A
BEGIN
 job_id |      task
--------+----------------
      1 | send invoice 1
(1 row)

-- Session B
BEGIN
 job_id |      task
--------+----------------
      1 | send invoice 1
(1 row)

COMMIT

-- Session A
COMMIT
```

Both get job 1, and the customer receives the invoice twice. With `FOR UPDATE`, this is correct, but the second worker waits until the first has finished:

```sql
-- Session A
BEGIN;
SELECT job_id, task FROM lab.jobs WHERE status = 'waiting' ORDER BY job_id LIMIT 1 FOR UPDATE;
-- Session B
BEGIN;
SELECT job_id, task FROM lab.jobs WHERE status = 'waiting' ORDER BY job_id LIMIT 1 FOR UPDATE;
-- Session A
UPDATE lab.jobs SET status = 'done' WHERE job_id = 1;
COMMIT;
-- Session B
ROLLBACK;
```

```text
-- Session A
BEGIN
 job_id |      task
--------+----------------
      1 | send invoice 1
(1 row)

-- Session B
BEGIN
(waits)

-- Session A
UPDATE 1
COMMIT

-- Session B continues
 job_id |      task
--------+----------------
      2 | send invoice 2
(1 row)

-- Session B
ROLLBACK
```

So ten workers would do the work of one.

## SKIP LOCKED

```sql
-- Session A
BEGIN;
SELECT job_id, task FROM lab.jobs WHERE status = 'waiting' ORDER BY job_id LIMIT 1 FOR UPDATE SKIP LOCKED;
-- Session B
BEGIN;
SELECT job_id, task FROM lab.jobs WHERE status = 'waiting' ORDER BY job_id LIMIT 1 FOR UPDATE SKIP LOCKED;
-- Session A
UPDATE lab.jobs SET status = 'done' WHERE job_id = 1;
COMMIT;
-- Session B
UPDATE lab.jobs SET status = 'done' WHERE job_id = 2;
COMMIT;
SELECT job_id, task, status FROM lab.jobs ORDER BY job_id;
```

```text
-- Session A
BEGIN
 job_id |      task
--------+----------------
      1 | send invoice 1
(1 row)

-- Session B
BEGIN
 job_id |      task
--------+----------------
      2 | send invoice 2
(1 row)

-- Session A
UPDATE 1
COMMIT

-- Session B
UPDATE 1
COMMIT
 job_id |      task      | status
--------+----------------+---------
      1 | send invoice 1 | done
      2 | send invoice 2 | done
      3 | send invoice 3 | waiting
      4 | send invoice 4 | waiting
(4 rows)
```

Locked jobs are left out, and each worker gets one of its own immediately.

![With SKIP LOCKED, the throughput rises with the number of workers. Without it, it stays the same.](images/skip-locked.svg)

*Figure 1. Measured with `pgbench`. Each job simulates 5 ms of work inside the transaction.*

The order is only approximate. Job 2 can be finished before job 1. If a strict order is needed, for example for each customer, then only one worker at a time may process the jobs of this customer.

## Two designs

### A: working inside the transaction

The worker keeps the transaction open while working, as in the example. If it crashes, the lock disappears, and another worker takes the job. This is simple and safe, but only suitable for work of a few seconds at most. Otherwise, you have the [problems of long transactions](02-transactions-and-savepoints.md#keep-transactions-short).

### B: reserving the job

The worker marks the job in a short transaction, works without a transaction, and then reports the result:

```sql
UPDATE lab.jobs
SET status = 'running', attempts = attempts + 1, started_at = now()
WHERE job_id = (
    SELECT job_id FROM lab.jobs
    WHERE attempts < 5
      AND (status = 'waiting'
           OR (status = 'running' AND started_at < now() - interval '10 minutes'))
    ORDER BY job_id
    LIMIT 1
    FOR UPDATE SKIP LOCKED
)
RETURNING job_id, task, attempts;

UPDATE lab.jobs SET status = 'done' WHERE job_id = 1;
```

```text
 job_id |      task      | attempts
--------+----------------+----------
      1 | send invoice 1 |        1
(1 row)

UPDATE 1
UPDATE 1
```

If a worker crashes, the job remains `running`. The second condition picks it up again after ten minutes. The time must be longer than the longest job, or the worker has to update `started_at` regularly as a sign of life.

```mermaid
flowchart LR
    N["Job created"] --> W["waiting"]
    W -->|"worker reserves it"| R["running"]
    R -->|"success"| D["done"]
    R -->|"error"| Q{"Attempts<br/>left?"}
    R -->|"crash, time expired"| Q
    Q -->|yes| W
    Q -->|no| F["failed"]
```

### Rules for a reliable queue

- **A job can be executed twice.** The worker may crash after sending the email, but before reporting it. No queue can rule this out completely. So make jobs *idempotent*: executing them twice has the same effect as once ([Module 23](../23-application-integration/04-retries-and-idempotency.md#idempotency)).
- **Limit the attempts.** A faulty job must not block the queue for ever. After five attempts, for example, set it to `failed`, and have a person look at it.
- **Wait longer after each error**, with a column such as `run_after`.
- **Create the job in the same transaction as the data.** Order and job are then created together, or not at all. This is the great advantage over an external queue.
- **A partial index** on the waiting jobs: `CREATE INDEX ON jobs (job_id) WHERE status = 'waiting'`. For the query in design B, which also looks for expired jobs, it has to be `WHERE status IN ('waiting', 'running')`.
- **Delete finished jobs**, or divide the table into [partitions](../21-query-tuning/05-table-partitioning.md). The table changes constantly, and needs an active [autovacuum](../18-storage-internals/03-vacuum-bloat-and-wraparound.md).
- **Several at once** (`LIMIT 20`) reduces the overhead with short jobs.

For workers to start immediately, and not only at the next poll, there is `LISTEN` and `NOTIFY` ([Module 23](../23-application-integration/05-listen-notify-and-the-outbox-pattern.md#listen-and-notify)).

You do not have to write all this yourself. For most languages, there are libraries that work in this way, such as db-scheduler (Java), River (Go), Oban (Elixir), Solid Queue and GoodJob (Ruby), pg-boss (Node.js) or Procrastinate (Python).

### When do you need something else?

For some hundreds or thousands of jobs per second, PostgreSQL is sufficient. A system such as Kafka, RabbitMQ or SQS is suitable if there are many more, if several independent recipients should receive every message, or if events have to be kept and replayed.

## Advisory locks

Sometimes you want to lock something that is not a row: "the nightly report may run only once", or "only one import per customer at a time". For this, you can lock any **number**. PostgreSQL attaches no meaning to it.

```sql
-- Session A
SELECT pg_try_advisory_lock(42) AS got_it;
-- Session B
SELECT pg_try_advisory_lock(42) AS got_it;
-- Session A
SELECT pg_advisory_unlock(42) AS released;
-- Session B
SELECT pg_try_advisory_lock(42) AS got_it;
```

```text
-- Session A
 got_it
--------
 t
(1 row)

-- Session B
 got_it
--------
 f
(1 row)

-- Session A
 released
----------
 t
(1 row)

-- Session B
 got_it
--------
 t
(1 row)
```

There are two dimensions:

| | Waits | Does not wait, returns `true` or `false` |
|---|---|---|
| Until the end of the transaction | `pg_advisory_xact_lock(key)` | `pg_try_advisory_xact_lock(key)` |
| Until released, or the end of the connection | `pg_advisory_lock(key)` | `pg_try_advisory_lock(key)` |

**Prefer the form with `xact`.** It is released automatically, and cannot be forgotten. The session form survives even a `ROLLBACK`. With a connection pool, it is dangerous: the lock belongs to the connection, which another request will use next ([Module 23](../23-application-integration/02-connection-pooling.md#state-remains-in-the-connection)).

As a key, you can use a number of type `bigint`, or two of type `integer`. Text is converted with a hash:

```sql
BEGIN;
SELECT pg_try_advisory_xact_lock(hashtextextended('nightly-report', 0)) AS got_it;
SELECT pg_try_advisory_xact_lock(1, 4711) AS customer_4711;
COMMIT;
```

```text
BEGIN
 got_it
--------
 t
(1 row)

 customer_4711
---------------
 t
(1 row)

COMMIT
```

Two different texts can have the same hash value. In that case, they merely wait for each other unnecessarily.

### Example: at most two bookings per day

`FOR UPDATE` could not lock rows that [do not exist yet](04-read-anomalies-and-write-skew.md#remedies). An advisory lock on the day solves this:

```sql
-- Session A
BEGIN;
SELECT pg_advisory_xact_lock(hashtextextended('bookings 2025-07-01', 0));
SELECT count(*) AS bookings FROM lab.bookings WHERE day = '2025-07-01';
INSERT INTO lab.bookings (room, day) VALUES ('Blue', '2025-07-01');
-- Session B
BEGIN;
SELECT pg_advisory_xact_lock(hashtextextended('bookings 2025-07-01', 0));
-- Session A
COMMIT;
-- Session B
SELECT count(*) AS bookings FROM lab.bookings WHERE day = '2025-07-01';
COMMIT;
```

```text
-- Session A
BEGIN
 pg_advisory_xact_lock
-----------------------

(1 row)

 bookings
----------
        0
(1 row)

INSERT 0 1

-- Session B
BEGIN
(waits)

-- Session A
COMMIT

-- Session B continues
 pg_advisory_xact_lock
-----------------------

(1 row)

-- Session B
 bookings
----------
        1
(1 row)

COMMIT
```

B waits, and then sees A's booking. At `READ COMMITTED`, this works, since the count takes a new snapshot. At `REPEATABLE READ`, the snapshot would already have been taken with the first query, *before* the waiting, and B would count zero.

> [!IMPORTANT]
> The lock is voluntary, hence the name *advisory*. Whoever forgets it is not stopped by anything. A constraint or `SERIALIZABLE` cannot be forgotten.

## Choosing the right means

| Task | Means |
|---|---|
| Increase or decrease a number | `UPDATE ... SET n = n + 1` |
| No duplicates, no overlaps | Constraint |
| Read a row, decide, change it | `FOR NO KEY UPDATE` |
| Distribute work | `FOR UPDATE SKIP LOCKED` |
| A task may run only once at a time | Advisory lock |
| Rule over many rows | `SERIALIZABLE`, a representative row, or an advisory lock |
| Editing in a form | Version column |

## Differences in other databases

- `SKIP LOCKED` also exists in **MySQL** 8.0, **Oracle** and **MariaDB**. In **SQL Server**, the hint `READPAST` does the same.
- Named locks: `GET_LOCK()` in **MySQL**, `sp_getapplock` in **SQL Server**, `DBMS_LOCK` in **Oracle**.
- **Redis** is often used for distributed locks. If you already use PostgreSQL, an advisory lock is simpler, and is released reliably if the connection breaks.

## Common mistakes

- **Fetching a job without a lock.**
- **Assuming that each job is executed exactly once.**
- **No plan for crashed workers.** Jobs then remain `running` for ever.
- **Session locks with a connection pool.**
- **The same key for different purposes.** Assign them centrally, or use names with a hash.
- **`LIMIT` with a locking function**: `SELECT pg_advisory_lock(id) FROM t LIMIT 10` can lock more than ten, depending on the plan. Put the `LIMIT` into a subquery.

## Interview questions

<details>
<summary><strong>1. How do you build a job queue in PostgreSQL?</strong></summary>

A table with status, attempts and times. Workers fetch the next job with `SELECT ... WHERE status = 'waiting' ORDER BY job_id LIMIT 1 FOR UPDATE SKIP LOCKED`. For longer work, they mark it as running in a short transaction, and an expiry time returns the jobs of crashed workers. The jobs have to be idempotent.

</details>

<details>
<summary><strong>2. What does <code>SKIP LOCKED</code> do, and why is it unsuitable for ordinary queries?</strong></summary>

It leaves out rows locked by others, and does not wait. The result is therefore incomplete and depends on chance. For distributing work, this is exactly right, but for reports or checks it is wrong.

</details>

<details>
<summary><strong>3. What is an advisory lock?</strong></summary>

A lock on a freely chosen number that has a meaning only for the application. The database manages it, but does not enforce that everyone uses it. It is suitable for tasks that may only run once at a time, or for conditions for which there is no row yet.

</details>

<details>
<summary><strong>4. Can a queue guarantee that each job is executed exactly once?</strong></summary>

Not if the work has effects outside the database. Between the effect and its confirmation, a crash can always happen. You choose *at least once*, and make the processing idempotent, for example with a unique key for each job. If the work consists only of changes in the same database, it is possible in one transaction.

</details>

## Exercises

**1.** Write the statement with which a worker fetches three jobs at the same time and marks them.

<details>
<summary>Show answer</summary>

```sql
WITH next_jobs AS (
    SELECT job_id FROM lab.jobs
    WHERE status = 'waiting'
    ORDER BY job_id
    LIMIT 3
    FOR UPDATE SKIP LOCKED
)
UPDATE lab.jobs AS j
SET status = 'running', attempts = attempts + 1, started_at = now()
FROM next_jobs
WHERE j.job_id = next_jobs.job_id
RETURNING j.job_id, j.task, j.status;
```

```text
 job_id |      task      | status
--------+----------------+---------
      1 | send invoice 1 | running
      2 | send invoice 2 | running
      3 | send invoice 3 | running
(3 rows)

UPDATE 3
```

</details>

**2.** An hourly process runs on three servers at the same time. Only one should do the work. How?

<details>
<summary>Show answer</summary>

At the start: `SELECT pg_try_advisory_xact_lock(hashtextextended('hourly-cleanup', 0))`. Whoever receives `true` does the work in the same transaction, and the others end immediately. If the work takes a long time, use the session form on a connection of its own, without a pool. If the servers' clocks differ, also store the hour that has already been processed, as otherwise a second server could start after the first has finished.

</details>

**3.** A job always fails because of faulty data. What happens in design B without a limit on attempts, and what do you add?

<details>
<summary>Show answer</summary>

It is fetched again and again, occupies a worker, and may delay others. Add a condition `attempts < 5`, set the status to `failed` after that, store the error message in a column, and set up an alert if there are failed jobs.

</details>

## Summary

- `FOR UPDATE SKIP LOCKED` turns a table into a job queue in which workers do not hinder each other.
- Short jobs inside the transaction, and longer ones with a reservation and an expiry time.
- Jobs can be executed twice, so make them idempotent.
- Advisory locks protect tasks that have no row. Prefer the transaction form.
- They are voluntary. A constraint is always the safer means.

---

Previous: [Deadlocks](07-deadlocks.md) | [Module 22 contents](README.md) | Next: [Parameterised Queries and SQL Injection](../23-application-integration/01-parameterised-queries-and-sql-injection.md)
