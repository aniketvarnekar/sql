# Table-Level Locks

Previous: [Row-Level Locks](05-row-level-locks.md) | [Module 22 contents](README.md) | Next: [Deadlocks](07-deadlocks.md)

Every statement, even a simple `SELECT`, locks the tables that it uses. Usually, you do not notice, because the common locks get along with each other. Changes to the structure are the exception. They can bring an entire application to a standstill within seconds, if you do not know the rules.

**You will learn to:**

- know which command takes which lock, and what conflicts with what
- understand the lock queue
- find blocking sessions
- judge when you need `LOCK TABLE`

## The eight modes

The names are historical, and confusing: `ROW EXCLUSIVE` is a *table* lock too.

| Mode | Is taken by |
|---|---|
| `ACCESS SHARE` | `SELECT` |
| `ROW SHARE` | `SELECT ... FOR UPDATE` and its variants |
| `ROW EXCLUSIVE` | `INSERT`, `UPDATE`, `DELETE`, `MERGE` |
| `SHARE UPDATE EXCLUSIVE` | `VACUUM`, `ANALYZE`, `CREATE INDEX CONCURRENTLY`, `VALIDATE CONSTRAINT` |
| `SHARE` | `CREATE INDEX` |
| `SHARE ROW EXCLUSIVE` | `CREATE TRIGGER`, `ADD FOREIGN KEY` |
| `EXCLUSIVE` | `REFRESH MATERIALIZED VIEW CONCURRENTLY` |
| `ACCESS EXCLUSIVE` | Most `ALTER TABLE` commands, `DROP TABLE`, `TRUNCATE`, `VACUUM FULL`, `REINDEX` (partly) |

You do not have to memorise the full matrix. This shortened form is enough for daily work:

| While this is running | `SELECT` possible? | `INSERT`, `UPDATE`, `DELETE` possible? |
|---|---|---|
| `SELECT`, `INSERT`, `UPDATE`, `DELETE` | yes | yes |
| `VACUUM`, `CREATE INDEX CONCURRENTLY` | yes | yes |
| `CREATE INDEX` | yes | **no** |
| `ADD FOREIGN KEY`, `CREATE TRIGGER` | yes | **no** |
| `ALTER TABLE` (most), `TRUNCATE`, `VACUUM FULL` | **no** | **no** |

<details>
<summary>The complete matrix</summary>

✗ means: the two modes are in conflict.

| | AS | RS | RE | SUE | S | SRE | E | AE |
|---|---|---|---|---|---|---|---|---|
| `ACCESS SHARE` | | | | | | | | ✗ |
| `ROW SHARE` | | | | | | | ✗ | ✗ |
| `ROW EXCLUSIVE` | | | | | ✗ | ✗ | ✗ | ✗ |
| `SHARE UPDATE EXCLUSIVE` | | | | ✗ | ✗ | ✗ | ✗ | ✗ |
| `SHARE` | | | ✗ | ✗ | | ✗ | ✗ | ✗ |
| `SHARE ROW EXCLUSIVE` | | | ✗ | ✗ | ✗ | ✗ | ✗ | ✗ |
| `EXCLUSIVE` | | ✗ | ✗ | ✗ | ✗ | ✗ | ✗ | ✗ |
| `ACCESS EXCLUSIVE` | ✗ | ✗ | ✗ | ✗ | ✗ | ✗ | ✗ | ✗ |

</details>

Which `ALTER TABLE` form takes which lock, and how you change tables without interruption, is described in [Module 14](../14-schema-migrations/02-ddl-locks-and-safe-changes.md).

## Seeing locks

The view `pg_locks` shows all locks:

```sql
BEGIN;
SELECT count(*) FROM lab.accounts;
UPDATE lab.doctors SET on_call = false WHERE name = 'Ben';
SELECT relation::regclass AS relation, mode, granted
FROM pg_locks
WHERE pid = pg_backend_pid() AND relation::regclass::text LIKE 'lab.%'
ORDER BY 1, 2;
ROLLBACK;
```

```text
BEGIN
 count
-------
     3
(1 row)

UPDATE 1
     relation      |       mode       | granted
-------------------+------------------+---------
 lab.accounts      | AccessShareLock  | t
 lab.accounts_pkey | AccessShareLock  | t
 lab.doctors       | RowExclusiveLock | t
 lab.doctors_pkey  | RowExclusiveLock | t
(4 rows)

ROLLBACK
```

The locks are held until the end of the transaction, even after the `SELECT` has long been finished. The indexes are locked too.

## The queue

`ALTER TABLE` often takes only a millisecond. The danger is in the waiting:

![Session A is reading in an open transaction. ALTER TABLE waits for A, and all later queries wait behind it.](images/lock-queue.svg)

*Figure 1. One forgotten transaction and one quick command, and the table is unavailable to everyone.*

```sql
-- Session A
BEGIN;
SELECT count(*) FROM lab.accounts;
-- Session B
ALTER TABLE lab.accounts ADD COLUMN note text;
-- Session C
SELECT count(*) FROM lab.accounts;
-- Session D
SELECT a.pid, a.state, pg_blocking_pids(a.pid) AS blocked_by, left(a.query, 45) AS query
FROM pg_stat_activity AS a
WHERE a.pid IN (SELECT pid FROM pg_locks WHERE relation = 'lab.accounts'::regclass)
ORDER BY cardinality(pg_blocking_pids(a.pid)), a.query;
-- Session A
COMMIT;
```

```text
-- Session A
BEGIN
 count
-------
     3
(1 row)

-- Session B
(waits)

-- Session C
(waits)

-- Session D
 pid |        state        | blocked_by |                     query
-----+---------------------+------------+-----------------------------------------------
 101 | idle in transaction | {}         | SELECT count(*) FROM lab.accounts;
 102 | active              | {101}      | ALTER TABLE lab.accounts ADD COLUMN note text
 103 | active              | {102}      | SELECT count(*) FROM lab.accounts;
(3 rows)

-- Session A
COMMIT

-- Session B continues
ALTER TABLE

-- Session C continues
 count
-------
     3
(1 row)
```

C only wants to read, just like A. But it may not overtake B in the queue, as otherwise B might never get its turn. In a busy application, all connections are used up within seconds.

Read the result from the top: whoever is not blocked, but blocks others, is the cause. Here, this is A with the state `idle in transaction`.

**The remedy** is to give up quickly:

```sql
-- Session A
BEGIN;
SELECT count(*) FROM lab.accounts;
-- Session B
SET lock_timeout = '200ms';
ALTER TABLE lab.accounts ADD COLUMN note text;
-- Session C
SELECT count(*) FROM lab.accounts;
-- Session A
COMMIT;
-- Session B
RESET lock_timeout;
```

```text
-- Session A
BEGIN
 count
-------
     3
(1 row)

-- Session B
SET
(waits)

-- Session B continues
ERROR:  canceling statement due to lock timeout

-- Session C
 count
-------
     3
(1 row)

-- Session A
COMMIT

-- Session B
RESET
```

The migration fails, and is repeated a little later. The application noticed a pause of 200 ms at most.

## Finding the cause of a blockage

This query shows for each waiting session who is at the beginning of the chain:

```text
WITH RECURSIVE chain AS (
    SELECT pid AS waiting, unnest(pg_blocking_pids(pid)) AS blocker
    FROM pg_stat_activity
    WHERE cardinality(pg_blocking_pids(pid)) > 0
    UNION
    SELECT c.waiting, unnest(pg_blocking_pids(c.blocker))
    FROM chain AS c
)
SELECT c.blocker, count(DISTINCT c.waiting) AS waiting_sessions,
       a.state, now() - a.xact_start AS open_for, left(a.query, 60) AS last_query
FROM chain AS c
JOIN pg_stat_activity AS a ON a.pid = c.blocker
WHERE cardinality(pg_blocking_pids(c.blocker)) = 0
GROUP BY c.blocker, a.state, a.xact_start, a.query
ORDER BY waiting_sessions DESC;
```

Then decide:

| Command | Effect |
|---|---|
| `SELECT pg_cancel_backend(pid)` | Cancels the current query. Does not help with `idle in transaction` |
| `SELECT pg_terminate_backend(pid)` | Closes the connection, and rolls back the transaction |

With `log_lock_waits = on`, PostgreSQL writes every wait of more than a second to the log. This makes it possible to investigate later.

## LOCK TABLE

You can also lock a table explicitly:

```sql
-- Session A
BEGIN;
LOCK TABLE lab.bookings IN SHARE ROW EXCLUSIVE MODE;
SELECT count(*) FROM lab.bookings WHERE day = '2025-07-01';
-- Session B
SELECT count(*) FROM lab.bookings;
INSERT INTO lab.bookings (room, day) VALUES ('Green', '2025-07-01');
-- Session A
INSERT INTO lab.bookings (room, day) VALUES ('Blue', '2025-07-01');
COMMIT;
```

```text
-- Session A
BEGIN
LOCK TABLE
 count
-------
     0
(1 row)

-- Session B
 count
-------
     0
(1 row)
(waits)

-- Session A
INSERT 0 1
COMMIT

-- Session B continues
INSERT 0 1
```

Others can still read, but nobody can write. This prevents [write skew](04-read-anomalies-and-write-skew.md#write-skew) with certainty, but at the price that all writers of the table have to queue. It is suitable for rare administrative tasks. For normal operation, use finer means: constraints, row locks, advisory locks or `SERIALIZABLE`.

Without a mode, `LOCK TABLE` takes `ACCESS EXCLUSIVE`, and also blocks readers. This is almost never what you want.

## Differences in other databases

- **MySQL** has *metadata locks* with the same queue effect: a waiting `ALTER TABLE` blocks all subsequent queries. There, `lock_wait_timeout` is set to a year by default.
- **Oracle** has `DDL_LOCK_TIMEOUT`, and many structural changes *online*.
- **SQL Server** has schema locks (`Sch-M`) with the same effect, and `ONLINE = ON` for indexes, depending on the edition.
- In SQL Server and DB2, many row locks can turn into a table lock. PostgreSQL never does this.

## Common mistakes

- **DDL without `lock_timeout` in production.**
- **Believing that a quick command is harmless.** The waiting is what counts.
- **`TRUNCATE` in place of `DELETE` in a running application.** It needs `ACCESS EXCLUSIVE`.
- **Restarting the server when there is a blockage**, where terminating one session would have been enough.
- **`VACUUM FULL` during operation.**

## Interview questions

<details>
<summary><strong>1. Why can an <code>ALTER TABLE</code> that takes 1 ms paralyse an application?</strong></summary>

It needs `ACCESS EXCLUSIVE`, and has to wait for all running transactions that use the table. While waiting, it is in the queue, and all later queries queue up behind it, even simple `SELECT`s. With `lock_timeout` and repetition, this is avoided.

</details>

<details>
<summary><strong>2. Which locks does a <code>SELECT</code> take?</strong></summary>

`ACCESS SHARE` on the table and the indexes used, until the end of the transaction. This only conflicts with `ACCESS EXCLUSIVE`. It takes no row locks, unless `FOR UPDATE` or similar is specified.

</details>

<details>
<summary><strong>3. How do you find the session that blocks everyone?</strong></summary>

With `pg_blocking_pids(pid)` in `pg_stat_activity`. I follow the chain to the session that is not waiting itself. It is often `idle in transaction`. Then I check what it is doing, and terminate it if necessary with `pg_terminate_backend`.

</details>

<details>
<summary><strong>4. What is the difference between <code>CREATE INDEX</code> and <code>CREATE INDEX CONCURRENTLY</code> with regard to locks?</strong></summary>

The normal form takes `SHARE`, and blocks all changes for the entire duration, while reading remains possible. `CONCURRENTLY` takes `SHARE UPDATE EXCLUSIVE`, which gets along with reading and writing. In return, it takes longer, needs several passes, and cannot run in a transaction.

</details>

## Exercises

**1.** Session A has started a long `SELECT` on `orders`. Which of these commands can start immediately? (a) `UPDATE orders ...`, (b) `CREATE INDEX ON orders ...`, (c) `TRUNCATE orders`, (d) `VACUUM orders`.

<details>
<summary>Show answer</summary>

(a), (b) and (d). `ACCESS SHARE` only conflicts with `ACCESS EXCLUSIVE`, which `TRUNCATE` needs.

</details>

**2.** A long `UPDATE` is running on `orders`. Which can start now? (a) `SELECT`, (b) `CREATE INDEX`, (c) `CREATE INDEX CONCURRENTLY`, (d) an `INSERT`.

<details>
<summary>Show answer</summary>

(a) and (d) without restriction. (b) waits, because `SHARE` conflicts with `ROW EXCLUSIVE`, and then also holds up all later writers. (c) can start, but has to wait for the running transaction in between, without blocking others.

</details>

**3.** Find out which lock `ALTER TABLE ... VALIDATE CONSTRAINT` needs, by trying it.

<details>
<summary>Show answer</summary>

```sql
ALTER TABLE lab.accounts ADD CONSTRAINT small CHECK (balance < 1000) NOT VALID;
BEGIN;
ALTER TABLE lab.accounts VALIDATE CONSTRAINT small;
SELECT mode FROM pg_locks
WHERE relation = 'lab.accounts'::regclass AND pid = pg_backend_pid()
ORDER BY mode;
ROLLBACK;
```

```text
ALTER TABLE
BEGIN
ALTER TABLE
           mode
--------------------------
 ShareUpdateExclusiveLock
(1 row)

ROLLBACK
```

`ShareUpdateExclusiveLock` allows reading and writing. That is why the constraint is added in two steps.

</details>

## Summary

- Every statement locks its tables until the end of the transaction. Reading and writing get along.
- Most `ALTER TABLE` commands, `TRUNCATE` and `VACUUM FULL` exclude everyone else.
- A waiting command blocks all those behind it. Always set `lock_timeout` for DDL.
- `pg_blocking_pids` leads to the cause, often a forgotten transaction.

---

Previous: [Row-Level Locks](05-row-level-locks.md) | [Module 22 contents](README.md) | Next: [Deadlocks](07-deadlocks.md)
