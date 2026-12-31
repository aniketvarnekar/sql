# Module 22: Transactions and Concurrency

So far, you were alone in the database. In reality, hundreds of users work at the same time, and most of the errors that arise from this never appear in tests. This module shows them, with two sessions and real outputs, and teaches you to prevent them.

**Before you start:** you should know [updates](../12-modifying-data/02-update.md) and [row versions](../18-storage-internals/02-mvcc-and-row-visibility.md). Open two terminal windows with `psql`, and create the practice tables:

```bash
docker compose up -d --wait
docker compose exec db psql -U student -d bookstore -f /concurrency/reset.sql
```

Run `\i /concurrency/reset.sql` in `psql` before each example. When you have finished the module, remove the tables with `DROP SCHEMA lab CASCADE;`.

## Topics

| # | Topic | What it covers |
|---|---|---|
| 1 | [ACID Properties](01-acid-properties.md) | The four guarantees, and what remains your task |
| 2 | [Transactions and Savepoints](02-transactions-and-savepoints.md) | Errors, partial rollback, short transactions |
| 3 | [Isolation Levels](03-isolation-levels.md) | Snapshots, `READ COMMITTED` to `SERIALIZABLE`, repeating |
| 4 | [Read Anomalies and Write Skew](04-read-anomalies-and-write-skew.md) | Lost updates and other errors, and their remedies |
| 5 | [Row-Level Locks](05-row-level-locks.md) | `FOR UPDATE`, waiting, hot rows |
| 6 | [Table-Level Locks](06-table-level-locks.md) | DDL, the lock queue, finding blockers |
| 7 | [Deadlocks](07-deadlocks.md) | Causes, fixed order, repeating |
| 8 | [Job Queues and Advisory Locks](08-job-queues-and-advisory-locks.md) | `SKIP LOCKED`, reliable workers, voluntary locks |

## Which solution for which problem?

| Situation | Means | Chapter |
|---|---|---|
| Several changes belong together | Transaction | 1, 2 |
| One step may fail | Savepoint, or `ON CONFLICT` | 2 |
| A report of several queries | `REPEATABLE READ READ ONLY` | 3 |
| Change a number | `SET n = n + 1` with a condition | 4 |
| Read, decide, change | `FOR NO KEY UPDATE` | 5 |
| A rule over several rows | Constraint, or `SERIALIZABLE` | 4 |
| Change a table in operation | `lock_timeout` and repeating | 6 |
| Change several rows | Lock in a fixed order | 7 |
| Distribute work | `SKIP LOCKED` | 8 |

## Error codes that the application should know

| Code | Meaning | Reaction |
|---|---|---|
| `40001` | Serialisation error | Repeat the entire transaction |
| `40P01` | Deadlock | Repeat the entire transaction |
| `55P03` | Lock not available (`NOWAIT`, `lock_timeout`) | Try again later, or inform the user |
| `25P02` | Transaction is already aborted | Consequential error. Look for the first one |
| `23505` | Duplicate key | Usually an expected case. Do not simply repeat |

## Terms that are easy to confuse

| Terms | The difference |
|---|---|
| Lost update and write skew | The same row is overwritten, and different rows together break a rule |
| Blockage and deadlock | Resolves itself when the other ends, and never resolves itself |
| `FOR UPDATE` and `FOR NO KEY UPDATE` | Also blocks new child rows, and does not |
| Optimistic and pessimistic locking | Check when writing, and lock before reading |
| `ROW EXCLUSIVE` and row lock | A table lock with a misleading name, and a lock on one row |
| `NOWAIT` and `SKIP LOCKED` | Reports an error, and leaves the row out |

## Check yourself

1. When exactly is the snapshot taken at `REPEATABLE READ`?
2. Why does `REPEATABLE READ` not prevent write skew?
3. What do you repeat after error 40001?
4. Why can a waiting `ALTER TABLE` block a `SELECT`?
5. How do you prevent deadlocks in transfers between two accounts?
6. Why must jobs in a queue be idempotent?

[Back to course contents](../README.md) | Previous: [Module 21, Query Tuning](../21-query-tuning/README.md) | Next: [Module 23, Application Integration](../23-application-integration/README.md)
