# Transactions and Savepoints

Previous: [ACID Properties](01-acid-properties.md) | [Module 22 contents](README.md) | Next: [Isolation Levels](03-isolation-levels.md)

`BEGIN`, `COMMIT` and `ROLLBACK` are quickly learned. In everyday work, the details matter: what happens after an error, what is not undone, and why an open transaction can bring a whole system to a standstill.

**You will learn to:**

- control transactions explicitly, and know what happens without them
- deal with errors inside a transaction
- undo part of a transaction with savepoints
- keep transactions short, and find those that are open too long

## With and without BEGIN

Without `BEGIN`, every statement is a transaction of its own, and is committed immediately. This is called *autocommit*.

```sql
BEGIN;
INSERT INTO lab.transfers (account_id, amount) VALUES (1, -30), (2, 30);
UPDATE lab.accounts SET balance = balance - 30 WHERE account_id = 1;
UPDATE lab.accounts SET balance = balance + 30 WHERE account_id = 2;
COMMIT;
```

```text
BEGIN
INSERT 0 2
UPDATE 1
UPDATE 1
COMMIT
```

| Command | Effect |
|---|---|
| `BEGIN` or `START TRANSACTION` | Starts |
| `COMMIT` | Makes everything permanent |
| `ROLLBACK` | Discards everything |
| `COMMIT AND CHAIN` | Commits, and immediately starts the next one with the same settings |

> [!NOTE]
> Many drivers and frameworks start a transaction by themselves. With Java's JDBC, autocommit is on by default, and each statement is a transaction of its own until you call `setAutoCommit(false)`. In Python with `psycopg`, the first statement opens one, and without `commit()` the changes are lost. Find out what applies to yours.

## After an error

An error makes the whole transaction invalid. PostgreSQL accepts nothing more except its end:

```sql
BEGIN;
UPDATE lab.accounts SET balance = 500 WHERE account_id = 3;
SELECT 1 / 0;
SELECT balance FROM lab.accounts WHERE account_id = 3;
COMMIT;
SELECT balance FROM lab.accounts WHERE account_id = 3;
```

```text
BEGIN
UPDATE 1
ERROR:  division by zero
ERROR:  current transaction is aborted, commands ignored until end of transaction block
ROLLBACK
 balance
---------
  100.00
(1 row)
```

Two things are important:

- `current transaction is aborted` is a **consequential error**. The real cause is further up in the log.
- `COMMIT` reports `ROLLBACK`, but **not an error**. Code that checks only for errors believes that everything went well. Normally, the driver already reports the first error. Never swallow it.

## Savepoints

Sometimes a step may fail without everything being lost:

![After the failure, the transaction returns to the savepoint, and continues from there.](images/savepoints.svg)

*Figure 1. `ROLLBACK TO` undoes only what happened after the savepoint.*

```sql
BEGIN;
UPDATE lab.accounts SET balance = balance - 30 WHERE account_id = 1;
SAVEPOINT before_bonus;
UPDATE lab.accounts SET balance = balance - 500 WHERE account_id = 2;
ROLLBACK TO SAVEPOINT before_bonus;
UPDATE lab.accounts SET balance = balance + 30 WHERE account_id = 3;
COMMIT;
SELECT account_id, balance FROM lab.accounts ORDER BY account_id;
```

```text
BEGIN
UPDATE 1
SAVEPOINT
ERROR:  new row for relation "accounts" violates check constraint "accounts_balance_check"
DETAIL:  Failing row contains (2, Ben, -400.00).
ROLLBACK
UPDATE 1
COMMIT
 account_id | balance
------------+---------
          1 |   70.00
          2 |  100.00
          3 |  130.00
(3 rows)
```

| Command | Effect |
|---|---|
| `SAVEPOINT name` | Sets a mark |
| `ROLLBACK TO SAVEPOINT name` | Undoes everything since the mark. The mark remains |
| `RELEASE SAVEPOINT name` | Removes the mark. The changes remain part of the transaction |

Savepoints are often used without being noticed. An `EXCEPTION` block in [PL/pgSQL](../16-functions-procedures-and-triggers/02-plpgsql-fundamentals.md) sets one. Many frameworks use them for "nested transactions". PostgreSQL has no real nested transactions: what was released is still lost if the outer transaction is rolled back.

Do not set one for each of 100,000 rows. Each savepoint with changes gets a transaction number of its own, and this makes visibility checks for all sessions slower. If you expect duplicates, `ON CONFLICT DO NOTHING` is much better.

In `psql`, `\set ON_ERROR_ROLLBACK interactive` helps against typing errors. It sets a savepoint before each statement.

## What is not undone

```sql
BEGIN;
INSERT INTO lab.transfers (account_id, amount) VALUES (1, 1), (1, 2);
ROLLBACK;
INSERT INTO lab.transfers (account_id, amount) VALUES (1, 3) RETURNING transfer_id;
```

```text
BEGIN
INSERT 0 2
ROLLBACK
 transfer_id
-------------
           3
(1 row)

INSERT 0 1
```

The numbers 1 and 2 are missing, because [sequences](../11-tables-and-constraints/06-identity-sequences-and-generated-columns.md) are not rolled back. Otherwise, every transaction would have to wait for the previous one to end. These are also permanent: advisory locks at session level ([Chapter 8](08-job-queues-and-advisory-locks.md)), and everything outside the database.

Conversely, much is undone that would not be in other systems: `CREATE TABLE`, `ALTER TABLE`, `DROP TABLE` and `TRUNCATE`. Some commands do not work in a transaction at all: `VACUUM`, `CREATE DATABASE`, `CREATE INDEX CONCURRENTLY`.

## Time stands still

`now()` returns the start of the transaction, and not the current time:

```sql
BEGIN;
SELECT now() = transaction_timestamp() AS same_as_start, clock_timestamp() > now() AS clock_runs_on;
SELECT pg_sleep(0.1);
SELECT now() = transaction_timestamp() AS still_the_same,
       clock_timestamp() - now() > interval '0.1 second' AS clock_is_ahead;
COMMIT;
```

```text
BEGIN
 same_as_start | clock_runs_on
---------------+---------------
 t             | t
(1 row)

 pg_sleep
----------

(1 row)

 still_the_same | clock_is_ahead
----------------+----------------
 t              | t
(1 row)

COMMIT
```

This is useful. All rows of an order get the same timestamp. For measuring time, use `clock_timestamp()`.

## Keep transactions short

An open transaction does damage, even if it does nothing:

| Consequence | Why |
|---|---|
| Others wait | Locks are held until the end |
| Tables bloat | [Vacuum](../18-storage-internals/03-vacuum-bloat-and-wraparound.md) may not remove versions that the transaction could still see |
| Connections are missing | It occupies one from the pool ([Module 23](../23-application-integration/02-connection-pooling.md#three-ways-to-exhaust-a-pool)) |

Typical errors are a call to another service in the middle of a transaction, waiting for user input, or forgetting to close it after an error. The state is then called `idle in transaction`:

```sql
-- Session A
BEGIN;
UPDATE lab.accounts SET balance = 90 WHERE account_id = 1;
-- Session B
SELECT state, wait_event_type, wait_event, left(query, 35) AS last_query
FROM pg_stat_activity
WHERE state LIKE 'idle in transaction%' AND datname = current_database();
-- Session A
COMMIT;
```

```text
-- Session A
BEGIN
UPDATE 1

-- Session B
        state        | wait_event_type | wait_event |             last_query
---------------------+-----------------+------------+-------------------------------------
 idle in transaction | Client          | ClientRead | UPDATE lab.accounts SET balance = 9
(1 row)

-- Session A
COMMIT
```

`last_query` is not running any more. It is merely the last one that was executed. Protect yourself with time limits:

```text
ALTER ROLE app SET idle_in_transaction_session_timeout = '30s';
ALTER ROLE app SET transaction_timeout = '60s';
ALTER ROLE app SET lock_timeout = '5s';
ALTER ROLE app SET statement_timeout = '30s';
```

`transaction_timeout` (since version 17) limits the entire duration. The connection is then closed, as with `idle_in_transaction_session_timeout`. The other two limits only cancel the statement.

The right structure of a piece of work in the application:

```mermaid
flowchart LR
    A["Prepare: read input,<br/>call services"] --> B["BEGIN"]
    B --> C["Only database<br/>statements"]
    C --> D["COMMIT"]
    D --> E["Afterwards: send email,<br/>respond to the user"]
```

## Differences in other databases

- **MySQL**: after an error, the transaction usually stays open, and further statements are executed. A `COMMIT` then saves half the work. DDL commits implicitly.
- **Oracle**: only the failed statement is undone, and the transaction continues.
- **SQL Server**: depends on the error and on `XACT_ABORT`. There are savepoints (`SAVE TRANSACTION`).
- PostgreSQL is the strictest here. If you change from another system, this is the most frequent surprise.

## Common mistakes

- **Ignoring an error and continuing**, and then wondering about `current transaction is aborted`.
- **Network calls in a transaction.**
- **Expecting gapless numbers from a sequence.**
- **One transaction for a million independent rows**, or one for each of them. Batches of some thousand are a good middle way.
- **Regarding `BEGIN` within a transaction as nested.** It only produces a warning, and the first `COMMIT` ends everything.

## Interview questions

<details>
<summary><strong>1. What happens in PostgreSQL if a statement in a transaction fails?</strong></summary>

The transaction is marked as failed. All further statements are rejected until it ends, and even `COMMIT` leads to a rollback. If a step is allowed to fail, you set a savepoint before it, and go back to that.

</details>

<details>
<summary><strong>2. What is a savepoint, and what do you use it for?</strong></summary>

A named mark within a transaction to which you can return without losing what came before. For example, to skip an optional step or a faulty row during an import. Frameworks use it to imitate nested transactions.

</details>

<details>
<summary><strong>3. Why are long transactions harmful?</strong></summary>

They hold locks for which others have to wait, prevent the removal of old row versions, and occupy a connection. This also applies to a transaction that only reads or does nothing. So: no external calls inside, and time limits as protection.

</details>

<details>
<summary><strong>4. Why does an identity column have gaps?</strong></summary>

The sequence is not subject to the transaction. After a rollback, a conflict or a crash, the numbers used are not returned. This is intended, as otherwise all inserts would have to wait for each other. For gapless invoice numbers, you need a separate counter in a locked row, which accepts this waiting.

</details>

## Exercises

**1.** What are the balances after this? Think first, then try it.

```text
BEGIN;
UPDATE lab.accounts SET balance = 10 WHERE account_id = 1;
SAVEPOINT s1;
UPDATE lab.accounts SET balance = 20 WHERE account_id = 1;
SAVEPOINT s2;
UPDATE lab.accounts SET balance = 30 WHERE account_id = 1;
ROLLBACK TO s1;
COMMIT;
```

<details>
<summary>Show answer</summary>

Account 1 has 10. Going back to `s1` undoes both later changes, and also removes `s2`.

```sql
BEGIN;
UPDATE lab.accounts SET balance = 10 WHERE account_id = 1;
SAVEPOINT s1;
UPDATE lab.accounts SET balance = 20 WHERE account_id = 1;
SAVEPOINT s2;
UPDATE lab.accounts SET balance = 30 WHERE account_id = 1;
ROLLBACK TO s1;
COMMIT;
SELECT balance FROM lab.accounts WHERE account_id = 1;
```

```text
BEGIN
UPDATE 1
SAVEPOINT
UPDATE 1
SAVEPOINT
UPDATE 1
ROLLBACK
COMMIT
 balance
---------
   10.00
(1 row)
```

</details>

**2.** What is wrong with this process? `BEGIN` → insert order → charge the credit card with the payment provider → set order to "paid" → `COMMIT`.

<details>
<summary>Show answer</summary>

The transaction stays open during the call, which can take seconds. And if the `COMMIT` fails afterwards, the card has been charged, but there is no order. Better: save the order as "payment pending" and commit, call the provider with a unique key, and save the result in a second transaction ([Module 23](../23-application-integration/04-retries-and-idempotency.md#external-services)).

</details>

**3.** In a transaction, you create a table, insert rows, and then execute `ROLLBACK`. What remains?

<details>
<summary>Show answer</summary>

Nothing. In PostgreSQL, `CREATE TABLE` is also part of the transaction. This makes migrations safe: either the entire step succeeds, or nothing has changed.

</details>

## Summary

- Without `BEGIN`, each statement is a transaction of its own.
- After an error, the whole transaction is lost, unless you return to a savepoint.
- Sequences and external effects are not undone.
- Keep transactions short, without network calls, and set time limits.

---

Previous: [ACID Properties](01-acid-properties.md) | [Module 22 contents](README.md) | Next: [Isolation Levels](03-isolation-levels.md)
