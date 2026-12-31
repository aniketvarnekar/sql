# Row-Level Locks

Previous: [Read Anomalies and Write Skew](04-read-anomalies-and-write-skew.md) | [Module 22 contents](README.md) | Next: [Table-Level Locks](06-table-level-locks.md)

Thanks to row versions, reading and writing do not hinder each other in PostgreSQL. Only two transactions that want to change *the same row* have to wait for each other. This chapter shows how these locks work, how you use them deliberately, and what happens when everyone wants the same row.

**You will learn to:**

- know which statements lock which rows
- use `SELECT ... FOR UPDATE` and its variants
- limit waiting with `NOWAIT`, `SKIP LOCKED` and `lock_timeout`
- choose between pessimistic and optimistic locking
- recognise and defuse a hot row

## The basic rule

| | Another transaction reads | Another transaction changes |
|---|---|---|
| **I read** | no waiting | no waiting |
| **I change** | no waiting | **the second one waits** (same row) |

`UPDATE` and `DELETE` lock the rows affected automatically. The lock is held until the end of the **transaction**, and not of the statement. There is no command for releasing it earlier, apart from returning to a savepoint.

```sql
-- Session A
BEGIN;
UPDATE lab.accounts SET balance = 90 WHERE account_id = 1;
-- Session B
SELECT balance FROM lab.accounts WHERE account_id = 1;
UPDATE lab.accounts SET balance = 0 WHERE account_id = 2;
UPDATE lab.accounts SET balance = balance + 1 WHERE account_id = 1;
-- Session A
COMMIT;
```

```text
-- Session A
BEGIN
UPDATE 1

-- Session B
 balance
---------
  100.00
(1 row)

UPDATE 1
(waits)

-- Session A
COMMIT

-- Session B continues
UPDATE 1
```

B may read account 1, and change account 2. It waits only for account 1.

## Locking while reading

If you read a row in order to change it afterwards, lock it at once:

```text
SELECT ... FROM ... WHERE ... FOR UPDATE;
```

There are four strengths:

| Clause | Meaning | Is used automatically by |
|---|---|---|
| `FOR UPDATE` | I will change or delete the row, including the key | `DELETE`, and `UPDATE` of a key column |
| `FOR NO KEY UPDATE` | I will change it, but not the key | Ordinary `UPDATE` |
| `FOR SHARE` | Nobody may change it, but others may also lock it like this | |
| `FOR KEY SHARE` | Nobody may delete it or change its key | Foreign key check |

And this is how they get along (✗ means waiting):

| Held → / Requested ↓ | `KEY SHARE` | `SHARE` | `NO KEY UPDATE` | `UPDATE` |
|---|---|---|---|---|
| `KEY SHARE` | | | | ✗ |
| `SHARE` | | | ✗ | ✗ |
| `NO KEY UPDATE` | | ✗ | ✗ | ✗ |
| `UPDATE` | ✗ | ✗ | ✗ | ✗ |

Why so finely divided? Because of foreign keys. Whoever inserts a row for account 1 has to be sure that this account will not be deleted in the meantime. A change of the balance does not matter for this:

```sql
-- Session A
BEGIN;
UPDATE lab.accounts SET balance = 90 WHERE account_id = 1;
-- Session B
INSERT INTO lab.transfers (account_id, amount) VALUES (1, -10);
-- Session A
SELECT balance FROM lab.accounts WHERE account_id = 1 FOR UPDATE;
-- Session B
INSERT INTO lab.transfers (account_id, amount) VALUES (1, -20);
-- Session A
COMMIT;
```

```text
-- Session A
BEGIN
UPDATE 1

-- Session B
INSERT 0 1

-- Session A
 balance
---------
   90.00
(1 row)

-- Session B
(waits)

-- Session A
COMMIT

-- Session B continues
INSERT 0 1
```

The first insert does not have to wait, and the second does. So `FOR UPDATE` blocks new child rows. If you only want to change the balance, **`FOR NO KEY UPDATE`** is sufficient, and disturbs others less.

> [!NOTE]
> With a join, `FOR UPDATE` locks the rows of *all* tables. Restrict it: `FOR UPDATE OF o`. It is not allowed with `GROUP BY`, `DISTINCT` or aggregates, as the result then no longer corresponds to individual rows.

## Not waiting

By default, a session waits without limit. There are three alternatives:

```sql
-- Session A
BEGIN;
SELECT name FROM lab.doctors WHERE name = 'Amira' FOR UPDATE;
-- Session B
SELECT name FROM lab.doctors WHERE name = 'Amira' FOR UPDATE NOWAIT;
SELECT name FROM lab.doctors ORDER BY name FOR UPDATE SKIP LOCKED;
SET lock_timeout = '200ms';
UPDATE lab.doctors SET on_call = false WHERE name = 'Amira';
-- Session A
COMMIT;
-- Session B
RESET lock_timeout;
```

```text
-- Session A
BEGIN
 name
-------
 Amira
(1 row)

-- Session B
ERROR:  could not obtain lock on row in relation "doctors"
 name
------
 Ben
(1 row)

SET
(waits)

-- Session B continues
ERROR:  canceling statement due to lock timeout
CONTEXT:  while updating tuple (0,1) in relation "doctors"

-- Session A
COMMIT

-- Session B
RESET
```

| Variant | If the row is locked | Use |
|---|---|---|
| `NOWAIT` | Error 55P03 immediately | "Someone else is currently editing this" |
| `SKIP LOCKED` | Row is left out | [Job queues](08-job-queues-and-advisory-locks.md) |
| `lock_timeout` | Error after this time | Protection in general, also for `UPDATE` |

`SKIP LOCKED` returns an incomplete result on purpose. Never use it for sums or displays.

## Pessimistic or optimistic?

| | Pessimistic | Optimistic |
|---|---|---|
| Idea | Lock first, then work | Work first, and check when writing |
| Means | `SELECT ... FOR UPDATE` | [Version column](../12-modifying-data/02-update.md#when-a-person-edits-a-form) |
| On conflict | The second waits | The second receives a message and repeats |
| Good for | Frequent conflicts, short transactions | Rare conflicts, forms, work across several requests |
| Danger | Waiting, deadlocks | Work done in vain |

A lock lasts only as long as the transaction. If a person is editing a form, this would be minutes. That is why only the optimistic method is suitable there.

## A hot row

Locks become a problem when many want the same row: a counter, the stock of a popular item, the balance of a company account. I measured updates with 16 connections:

| | All on one row | Spread over 10,000 rows |
|---|---|---|
| Only the `UPDATE` | 5,040 per second | 24,140 per second |
| `UPDATE`, then 5 ms of other work, then `COMMIT` | **135** per second | 2,270 per second |

The second line is the more important one. If the transaction lasts 7 ms, at most 1000 / 7 ≈ 140 per second are possible on this row, however many connections and processors there are. More users only make the queue longer.

What helps:

1. **Change the hot row as late as possible**, directly before the `COMMIT`. The lock is then held only briefly.
2. **Make the transaction shorter**: no calls, few round trips.
3. **Insert in place of changing**: write every change as a new row, and add up later ([ledger](../13-data-modelling/05-denormalisation.md#counters-under-heavy-load)).
4. **Divide** the counter over several rows, and add them up when reading.

## Where are the locks?

Row locks are not in a table in memory, but in the row itself, in the field [`xmax`](../18-storage-internals/02-mvcc-and-row-visibility.md#xmin-and-xmax). Therefore, you can lock a million rows without running out of memory, and PostgreSQL never turns row locks into a table lock. The price: `SELECT ... FOR UPDATE` writes to the pages, and is thus not a pure reading operation.

You can see who is waiting for whom with `pg_blocking_pids`:

```sql
-- Session A
BEGIN;
UPDATE lab.accounts SET balance = 90 WHERE account_id = 1;
-- Session B
UPDATE lab.accounts SET balance = 80 WHERE account_id = 1;
-- Session C
SELECT a.pid, pg_blocking_pids(a.pid) AS blocked_by, a.wait_event, left(a.query, 45) AS query
FROM pg_stat_activity AS a
WHERE cardinality(pg_blocking_pids(a.pid)) > 0;
-- Session A
COMMIT;
```

```text
-- Session A
BEGIN
UPDATE 1

-- Session B
(waits)

-- Session C
 pid | blocked_by |  wait_event   |                     query
-----+------------+---------------+-----------------------------------------------
 102 | {101}      | transactionid | UPDATE lab.accounts SET balance = 80 WHERE ac
(1 row)

-- Session A
COMMIT

-- Session B continues
UPDATE 1
```

The process numbers are different on your computer. In an emergency, `pg_terminate_backend(101)` ends the blocking session. Its transaction is rolled back.

## Differences in other databases

- **MySQL (InnoDB)** locks index entries. Without a suitable index, an `UPDATE` therefore locks *all* rows of the table. `FOR UPDATE`, `FOR SHARE`, `NOWAIT` and `SKIP LOCKED` exist.
- **SQL Server** keeps locks in memory, and turns very many of them into a table lock (*lock escalation*). Readers also lock by default.
- **Oracle** works similarly to PostgreSQL, with locks in the data blocks. Foreign keys without an index can lead to table locks there.
- **SQLite** only locks the whole database.

## Common mistakes

- **Reading without a lock, and changing afterwards.**
- **Holding locks during external calls.**
- **`FOR UPDATE` although `FOR NO KEY UPDATE` is sufficient**, for tables with many child rows.
- **`FOR SHARE`, followed by an `UPDATE`.** If two do this, a [deadlock](07-deadlocks.md) is certain.
- **Expecting `FOR UPDATE` to prevent new rows from being added.** It only locks existing ones.

## Interview questions

<details>
<summary><strong>1. Do readers block writers in PostgreSQL?</strong></summary>

No, and writers do not block readers. An ordinary `SELECT` reads the version that belongs to its snapshot, and needs no row lock. Only writers of the same row, and `SELECT ... FOR UPDATE` or `FOR SHARE`, wait for each other. The exception is DDL, whose table locks can also block readers.

</details>

<details>
<summary><strong>2. When do you use <code>SELECT ... FOR UPDATE</code>?</strong></summary>

When a value is read, a decision is made based on it, and the row is then changed, and this cannot be written as a single `UPDATE`. The lock ensures that the value remains valid until the end of the transaction.

</details>

<details>
<summary><strong>3. What is the difference between optimistic and pessimistic locking?</strong></summary>

Pessimistic locks the row before working, and others wait. Optimistic does not lock, but checks when writing, for example with a version number, whether the row is unchanged, and otherwise repeats. Pessimistic is good for frequent conflicts and short transactions, and optimistic for rare conflicts and longer editing.

</details>

<details>
<summary><strong>4. A counter in one row is slowing down the system. What do you do?</strong></summary>

I first shorten the time for which the lock is held: the update to the end of the transaction, and no external calls. If this is not enough, I distribute the counter over several rows, or write individual entries that are added up periodically.

</details>

## Exercises

**1.** Who waits? Session A has executed `UPDATE lab.accounts SET balance = 5 WHERE account_id = 1`, and not yet committed. (a) `SELECT * FROM lab.accounts`. (b) `DELETE FROM lab.accounts WHERE account_id = 1`. (c) `UPDATE lab.accounts SET balance = 7 WHERE account_id = 3`. (d) `SELECT ... WHERE account_id = 1 FOR SHARE`. (e) `INSERT INTO lab.transfers (account_id, amount) VALUES (1, 1)`.

<details>
<summary>Show answer</summary>

(b) and (d) wait. (a) reads the old version. (c) concerns another row. (e) needs only `KEY SHARE`, which gets along with an ordinary `UPDATE`.

</details>

**2.** Write the transfer from account 1 to account 2 in such a way that the balance is locked first and checked by the application, with the weakest sufficient lock.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
SELECT account_id, balance FROM lab.accounts
WHERE account_id IN (1, 2)
ORDER BY account_id
FOR NO KEY UPDATE;
-- The application checks here whether the balance is sufficient.
UPDATE lab.accounts SET balance = balance - 30 WHERE account_id = 1;
UPDATE lab.accounts SET balance = balance + 30 WHERE account_id = 2;
COMMIT;
```

```text
BEGIN
 account_id | balance
------------+---------
          1 |  100.00
          2 |  100.00
(2 rows)

UPDATE 1
UPDATE 1
COMMIT
```

The `ORDER BY` ensures that all transfers lock the accounts in the same order. The chapter on [deadlocks](07-deadlocks.md) explains why.

</details>

**3.** An order process takes 200 ms, and changes the stock of the book in its first step. How many orders per second are possible for the same book? What do you improve?

<details>
<summary>Show answer</summary>

At most 5. If the stock is changed as the last step, 5 ms before the end, for example, some 200 are possible. It is important that the condition `stock >= quantity` is checked at this point, and that the transaction is rolled back if there is not enough.

</details>

## Summary

- Readers and writers do not wait for each other. Two writers of the same row do.
- Row locks are held until the end of the transaction.
- `FOR UPDATE` protects "read, decide, change". `FOR NO KEY UPDATE` is usually sufficient.
- `NOWAIT`, `SKIP LOCKED` and `lock_timeout` limit the waiting.
- With a hot row, the duration of the transaction determines the throughput.

---

Previous: [Read Anomalies and Write Skew](04-read-anomalies-and-write-skew.md) | [Module 22 contents](README.md) | Next: [Table-Level Locks](06-table-level-locks.md)
