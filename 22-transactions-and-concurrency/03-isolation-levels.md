# Isolation Levels

Previous: [Transactions and Savepoints](02-transactions-and-savepoints.md) | [Module 22 contents](README.md) | Next: [Read Anomalies and Write Skew](04-read-anomalies-and-write-skew.md)

How much of the work of others may a transaction notice? The SQL standard defines four levels for this. PostgreSQL implements three of them in its own way. The default, `READ COMMITTED`, is a compromise that you should know well, because almost all applications run with it.

**You will learn to:**

- describe the three levels, and how they differ
- set the level for one transaction
- understand error 40001, and react to it
- choose the right level

## One snapshot or many

A **snapshot** determines which row versions a query sees: everything that was committed at the time of the snapshot. The levels differ mainly in when it is taken:

![Read committed takes a new snapshot for each statement, repeatable read only one.](images/snapshots.svg)

*Figure 1. Session B changes the value and commits, while A's transaction is running.*

| Level | Snapshot | Conflict when changing |
|---|---|---|
| `READ COMMITTED` (default) | For each statement | Waits, and then continues with the new value |
| `REPEATABLE READ` | At the first statement, for the whole transaction | Waits, and then fails with an error |
| `SERIALIZABLE` | Like `REPEATABLE READ` | Additionally detects dangerous dependencies |

`READ UNCOMMITTED` can be written, but PostgreSQL treats it like `READ COMMITTED`. Uncommitted data is never visible.

## READ COMMITTED

```sql
-- Session A
BEGIN;
SELECT balance FROM lab.accounts WHERE account_id = 1;
-- Session B
UPDATE lab.accounts SET balance = 50 WHERE account_id = 1;
-- Session A
SELECT balance FROM lab.accounts WHERE account_id = 1;
COMMIT;
```

```text
-- Session A
BEGIN
 balance
---------
  100.00
(1 row)

-- Session B
UPDATE 1

-- Session A
 balance
---------
   50.00
(1 row)

COMMIT
```

The same query returns two different results within a transaction. Each *single* statement is consistent in itself, but not the transaction as a whole.

If an `UPDATE` encounters a row that is currently being changed, it waits. Then it checks the condition again with the new version, and continues with this. That is why `balance = balance - 20` is correct:

```sql
-- Session A
BEGIN;
UPDATE lab.accounts SET balance = balance - 10 WHERE account_id = 1;
-- Session B
UPDATE lab.accounts SET balance = balance - 20 WHERE account_id = 1;
-- Session A
COMMIT;
-- Session B
SELECT balance FROM lab.accounts WHERE account_id = 1;
```

```text
-- Session A
BEGIN
UPDATE 1

-- Session B
(waits)

-- Session A
COMMIT

-- Session B continues
UPDATE 1

-- Session B
 balance
---------
   70.00
(1 row)
```

100 - 10 - 20 = 70. Nothing has been lost.

### A trap when rechecking

Only the rows that the statement found with its *old* snapshot are checked again. Rows that match only now are not discovered:

```sql
-- Session A
UPDATE lab.accounts SET balance = 90 WHERE account_id = 2;
BEGIN;
UPDATE lab.accounts SET balance = balance + 10 WHERE account_id IN (1, 2);
-- Session B
DELETE FROM lab.accounts WHERE balance = 100 AND account_id IN (1, 2);
-- Session A
COMMIT;
-- Session B
SELECT account_id, balance FROM lab.accounts WHERE account_id IN (1, 2) ORDER BY account_id;
```

```text
-- Session A
UPDATE 1
BEGIN
UPDATE 2

-- Session B
(waits)

-- Session A
COMMIT

-- Session B continues
DELETE 0

-- Session B
 account_id | balance
------------+---------
          1 |  110.00
          2 |  100.00
(2 rows)
```

Before, account 1 had the balance 100, and afterwards account 2 does. At every moment, exactly one row matched. Still, nothing was deleted. The statement found account 1, waited, and saw 110 when it checked again. It had already ruled out account 2 with the old value of 90. This is rare, but should be known.

## REPEATABLE READ

```sql
-- Session A
BEGIN ISOLATION LEVEL REPEATABLE READ;
SELECT balance FROM lab.accounts WHERE account_id = 1;
-- Session B
UPDATE lab.accounts SET balance = 50 WHERE account_id = 1;
-- Session A
SELECT balance FROM lab.accounts WHERE account_id = 1;
UPDATE lab.accounts SET balance = balance - 10 WHERE account_id = 1;
ROLLBACK;
```

```text
-- Session A
BEGIN
 balance
---------
  100.00
(1 row)

-- Session B
UPDATE 1

-- Session A
 balance
---------
  100.00
(1 row)

ERROR:  could not serialize access due to concurrent update
ROLLBACK
```

Throughout the transaction, session A sees the state at the time of its first query. This is ideal for reports made up of several queries, whose numbers have to match. `pg_dump` works in this way.

When changing, however, it cannot simply continue with an outdated value. If the row has been changed in the meantime, the transaction ends with an error. This is not a defect, but a protection: PostgreSQL refuses to overwrite a value that you have not seen.

> [!NOTE]
> The snapshot is taken at the first query, and not at `BEGIN`. What is committed between the two is visible.

## SERIALIZABLE

The strongest level promises: the result is as if the transactions had run **one after another**, in some order. If this is not possible, one of them fails.

```sql
-- Session A
BEGIN ISOLATION LEVEL SERIALIZABLE;
SELECT count(*) FROM lab.bookings WHERE day = '2025-07-01';
INSERT INTO lab.bookings (room, day) VALUES ('Blue', '2025-07-01');
-- Session B
BEGIN ISOLATION LEVEL SERIALIZABLE;
SELECT count(*) FROM lab.bookings WHERE day = '2025-07-01';
INSERT INTO lab.bookings (room, day) VALUES ('Green', '2025-07-01');
-- Session A
COMMIT;
-- Session B
COMMIT;
```

```text
-- Session A
BEGIN
 count
-------
     0
(1 row)

INSERT 0 1

-- Session B
BEGIN
 count
-------
     0
(1 row)

INSERT 0 1

-- Session A
COMMIT

-- Session B
ERROR:  could not serialize access due to read/write dependencies among transactions
DETAIL:  Reason code: Canceled on identification as a pivot, during commit attempt.
HINT:  The transaction might succeed if retried.
```

Both saw zero bookings, and both added one. If they had run one after another, the second would have seen one. PostgreSQL recognises this. It does so without additional waiting: it notes what was read, and cancels if a dangerous pattern arises (*serializable snapshot isolation*, SSI).

The guarantee applies only between transactions that *all* use `SERIALIZABLE`.

## Error 40001: simply repeat

With the two upper levels, you have to expect this error at any time. It has the code `40001` (`serialization_failure`). The right reaction is to repeat **the entire transaction**, including the reading and the decisions based on it:

```text
for attempt in 1..5:
    try:
        BEGIN ISOLATION LEVEL SERIALIZABLE
        read, decide, write
        COMMIT
        return
    except error 40001 or 40P01 (deadlock):
        ROLLBACK
        wait a short random time, longer with each attempt
report an error
```

Repeating only the last statement is useless, since the snapshot stays the same. The error can also occur only at `COMMIT`. Results that were read are only reliable once it has succeeded.

## What does it cost?

16 connections, each reading one of 100 rows, and then changing it:

| Level | Transactions per second | Had to be repeated |
|---|---|---|
| `READ COMMITTED` | 13,000 | 0%, but changes were silently lost |
| `REPEATABLE READ` | 11,800 | 9.6% |
| `SERIALIZABLE` | 10,800 | 9.7% |

`READ COMMITTED` was the fastest, but its result was wrong. In this test, the application calculated the new value, so changes were overwritten ([next chapter](04-read-anomalies-and-write-skew.md#lost-update)). The protection cost 9 to 17% here. With more conflicts, it is more, and with few conflicts, less.

## Setting the level

```sql
BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
SHOW transaction_isolation;
SHOW transaction_read_only;
COMMIT;
SHOW transaction_isolation;
```

```text
BEGIN
 transaction_isolation
-----------------------
 repeatable read
(1 row)

 transaction_read_only
-----------------------
 on
(1 row)

COMMIT
 transaction_isolation
-----------------------
 read committed
(1 row)
```

It has to be set before the first query. As a default for a role: `ALTER ROLE app SET default_transaction_isolation = 'serializable'`.

For long reports at the level `SERIALIZABLE`, there is `READ ONLY DEFERRABLE`. The transaction waits at the start for a safe snapshot, and can then neither fail nor cause others to fail.

## Which level?

```mermaid
flowchart TD
    A{"Several queries that<br/>must match each other,<br/>read only?"} -->|yes| RR["REPEATABLE READ<br/>READ ONLY"]
    A -->|no| B{"Is a decision made<br/>based on what was read?"}
    B -->|no| RC["READ COMMITTED"]
    B -->|yes| C{"Can one statement, one<br/>constraint or one row lock<br/>ensure it?"}
    C -->|yes| RC2["READ COMMITTED with<br/>FOR UPDATE or constraint"]
    C -->|no| S["SERIALIZABLE<br/>with repetition"]
```

Most applications use `READ COMMITTED`, and secure the critical places individually. This is fast, but you have to recognise each of these places. `SERIALIZABLE` turns this around: you do not have to think about anomalies, but always have to be able to repeat.

## Differences in other databases

| System | Default | Special features |
|---|---|---|
| PostgreSQL | `READ COMMITTED` | `REPEATABLE READ` also prevents phantoms |
| MySQL (InnoDB) | `REPEATABLE READ` | An `UPDATE` sees newer data than a `SELECT`, and there is no error on conflict. Additional gap locks |
| Oracle | `READ COMMITTED` | Its `SERIALIZABLE` corresponds to PostgreSQL's `REPEATABLE READ`, and allows write skew |
| SQL Server | `READ COMMITTED` | By default, readers wait for writers, unless `READ_COMMITTED_SNAPSHOT` is on |
| SQLite | `SERIALIZABLE` | Only one writer |

The same name does not mean the same behaviour. When changing systems, check this carefully.

## Common mistakes

- **Using `REPEATABLE READ` or `SERIALIZABLE` without repetition.**
- **Repeating only the last statement.**
- **Using `SERIALIZABLE` in only one of several transactions involved.**
- **Believing that `BEGIN` alone produces a consistent view.**
- **External effects inside a transaction that may be repeated.** The email is then sent twice.

## Interview questions

<details>
<summary><strong>1. Which isolation levels does PostgreSQL have, and which is the default?</strong></summary>

`READ COMMITTED` is the default, and takes a new snapshot for each statement. `REPEATABLE READ` uses one snapshot for the whole transaction. `SERIALIZABLE` additionally guarantees a result as if executed one after another. `READ UNCOMMITTED` behaves like `READ COMMITTED`.

</details>

<details>
<summary><strong>2. What happens when two transactions change the same row?</strong></summary>

The second waits until the first ends. If it is rolled back, the second continues as normal. If it commits, at `READ COMMITTED` the condition is checked again with the new version, and the change is applied to it. From `REPEATABLE READ` upwards, the second receives error 40001.

</details>

<details>
<summary><strong>3. How does PostgreSQL implement <code>SERIALIZABLE</code>?</strong></summary>

With serializable snapshot isolation. Transactions work on snapshots, and do not wait more than at `REPEATABLE READ`. PostgreSQL also remembers which data was read, recognises dangerous read/write dependencies, and cancels one of the transactions involved. It can also be cancelled without a real conflict.

</details>

<details>
<summary><strong>4. How do you handle a serialisation error?</strong></summary>

I roll back, and repeat the entire transaction with the reading steps, after a short random pause and with a limited number of attempts. This requires that the transaction has no external effects, or that these are idempotent.

</details>

## Exercises

**1.** A monthly report runs five queries. The total in the first does not match the sum of the details in the third. Why, and what do you do?

<details>
<summary>Show answer</summary>

At `READ COMMITTED`, each query has its own snapshot, and orders were added in between. Solution: `BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY`. It only reads, so error 40001 does not occur.

</details>

**2.** What does session A see in the second query, and why?

```text
A: BEGIN ISOLATION LEVEL REPEATABLE READ;
B: UPDATE lab.accounts SET balance = 50 WHERE account_id = 1;
A: SELECT balance FROM lab.accounts WHERE account_id = 1;
```

<details>
<summary>Show answer</summary>

50. The snapshot is only taken at the first query:

```sql
-- Session A
BEGIN ISOLATION LEVEL REPEATABLE READ;
-- Session B
UPDATE lab.accounts SET balance = 50 WHERE account_id = 1;
-- Session A
SELECT balance FROM lab.accounts WHERE account_id = 1;
COMMIT;
```

```text
-- Session A
BEGIN

-- Session B
UPDATE 1

-- Session A
 balance
---------
   50.00
(1 row)

COMMIT
```

</details>

**3.** Session A runs at `REPEATABLE READ`, has read account 1, and now changes account 2. In the meantime, B has changed account 1. Does A get an error?

<details>
<summary>Show answer</summary>

No. `REPEATABLE READ` only checks the rows that A itself changes. That A has based its decision on an outdated value of account 1 goes unnoticed. This is the gap that `SERIALIZABLE` closes, and the topic of the next chapter.

</details>

## Summary

- `READ COMMITTED` takes a snapshot for each statement, and the higher levels one per transaction.
- `REPEATABLE READ` suits reports, and reports conflicts when changing the same row.
- `SERIALIZABLE` guarantees a result as if executed one after another.
- From `REPEATABLE READ` upwards, the application has to repeat transactions after error 40001.

---

Previous: [Transactions and Savepoints](02-transactions-and-savepoints.md) | [Module 22 contents](README.md) | Next: [Read Anomalies and Write Skew](04-read-anomalies-and-write-skew.md)
