# Read Anomalies and Write Skew

Previous: [Isolation Levels](03-isolation-levels.md) | [Module 22 contents](README.md) | Next: [Row-Level Locks](05-row-level-locks.md)

Two customers buy the last copy. A discount code that is valid once is redeemed twice. Such errors do not appear in tests, because there only one user is active at a time. They have names, and you can recognise them by their pattern. This chapter shows each one, and how to prevent it.

**You will learn to:**

- distinguish between the classic read anomalies
- recognise a lost update and write skew in code
- choose between five remedies

## Overview

| Anomaly | What happens | `READ COMMITTED` | `REPEATABLE READ` | `SERIALIZABLE` |
|---|---|---|---|---|
| Dirty read | Reads uncommitted data | impossible | impossible | impossible |
| Non-repeatable read | The same row has a different value the second time | possible | impossible | impossible |
| Phantom read | A repeated search finds additional rows | possible | impossible | impossible |
| Read skew | Two related values come from different points in time | possible | impossible | impossible |
| Lost update | One change overwrites another | possible | error 40001 | error 40001 |
| Write skew | Two correct decisions together break a rule | possible | **possible** | error 40001 |

This applies to PostgreSQL. The standard also allows phantoms at `REPEATABLE READ`, and dirty reads at `READ UNCOMMITTED`.

## Phantoms and read skew

```sql
-- Session A
BEGIN;
SELECT count(*) AS bookings FROM lab.bookings WHERE day = '2025-07-01';
-- Session B
INSERT INTO lab.bookings (room, day) VALUES ('Blue', '2025-07-01');
-- Session A
SELECT count(*) AS bookings FROM lab.bookings WHERE day = '2025-07-01';
COMMIT;
```

```text
-- Session A
BEGIN
 bookings
----------
        0
(1 row)

-- Session B
INSERT 0 1

-- Session A
 bookings
----------
        1
(1 row)

COMMIT
```

The new row is the "phantom". It is a similar case if you read account 1 before a transfer and account 2 after it. The total is then wrong, although each single value was correct at some time:

```sql
-- Session A
BEGIN;
SELECT balance FROM lab.accounts WHERE account_id = 1;
-- Session B
BEGIN;
UPDATE lab.accounts SET balance = balance - 30 WHERE account_id = 1;
UPDATE lab.accounts SET balance = balance + 30 WHERE account_id = 2;
COMMIT;
-- Session A
SELECT balance FROM lab.accounts WHERE account_id = 2;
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
BEGIN
UPDATE 1
UPDATE 1
COMMIT

-- Session A
 balance
---------
  130.00
(1 row)

COMMIT
```

Session A sees 100 + 130 = 230, though there were never more than 200. **Remedy** for both: read everything in *one* query, or use `REPEATABLE READ`.

## Lost update

The application reads a value, calculates, and writes the result back:

```sql
-- Session A
BEGIN;
SELECT balance FROM lab.accounts WHERE account_id = 1;
-- Session B
BEGIN;
SELECT balance FROM lab.accounts WHERE account_id = 1;
UPDATE lab.accounts SET balance = 80 WHERE account_id = 1;
COMMIT;
-- Session A
UPDATE lab.accounts SET balance = 90 WHERE account_id = 1;
COMMIT;
SELECT balance FROM lab.accounts WHERE account_id = 1;
```

```text
-- Session A
BEGIN
 balance
---------
  100.00
(1 row)

-- Session B
BEGIN
 balance
---------
  100.00
(1 row)

UPDATE 1
COMMIT

-- Session A
UPDATE 1
COMMIT
 balance
---------
   90.00
(1 row)
```

B withdrew 20, and A withdrew 10. There should be 70 left, but there are 90. B's withdrawal has disappeared, without an error message.

You recognise this pattern in code by **read, calculate, write**:

```java
Account account = entityManager.find(Account.class, 1);
account.balance = account.balance.subtract(BigDecimal.TEN);
// At COMMIT, the new value is written.
```

Every ORM (a library that turns rows into objects, see [Module 23](../23-application-integration/03-orms-and-the-n-plus-one-problem.md#lost-updates-with-an-orm)) makes this easy to write. There are four remedies:

| Remedy | Example |
|---|---|
| Let the database calculate | `SET balance = balance - 10` |
| Lock before reading | `SELECT ... FOR UPDATE` |
| Check when writing (*optimistic locking*) | `... WHERE account_id = 1 AND version = 7` |
| Higher isolation level | `REPEATABLE READ`, with repetition |

The first is the simplest. With a condition, it also prevents overselling:

```sql
UPDATE lab.accounts
SET balance = balance - 150
WHERE account_id = 1 AND balance >= 150
RETURNING balance;
```

```text
 balance
---------
(0 rows)

UPDATE 0
```

`UPDATE 0` means: not enough. The check and the change are one step, and nobody can come in between. The application has to look at the number of rows.

The second remedy, if a more complicated calculation is needed in between:

```sql
-- Session A
BEGIN;
SELECT balance FROM lab.accounts WHERE account_id = 1 FOR UPDATE;
-- Session B
BEGIN;
SELECT balance FROM lab.accounts WHERE account_id = 1 FOR UPDATE;
-- Session A
UPDATE lab.accounts SET balance = 90 WHERE account_id = 1;
COMMIT;
-- Session B
UPDATE lab.accounts SET balance = 70 WHERE account_id = 1;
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
BEGIN
(waits)

-- Session A
UPDATE 1
COMMIT

-- Session B continues
 balance
---------
   90.00
(1 row)

-- Session B
UPDATE 1
COMMIT
```

B only gets an answer when A has finished, and then sees the 90. It calculates 90 - 20 = 70. The third remedy, with a version column, is described in [Module 12](../12-modifying-data/02-update.md#when-a-person-edits-a-form).

## Write skew

This is the most difficult one, because each transaction on its own is correct. A hospital requires that at least one doctor is on call. Amira and Ben both want to go home:

![Both see two doctors on call, and each removes a different one. In the end, nobody is left.](images/write-skew.svg)

*Figure 1. The two sessions change different rows. Therefore, no lock and no check notices anything.*

```sql
-- Session A
BEGIN ISOLATION LEVEL REPEATABLE READ;
SELECT count(*) AS on_call FROM lab.doctors WHERE on_call;
-- Session B
BEGIN ISOLATION LEVEL REPEATABLE READ;
SELECT count(*) AS on_call FROM lab.doctors WHERE on_call;
UPDATE lab.doctors SET on_call = false WHERE name = 'Ben';
COMMIT;
-- Session A
UPDATE lab.doctors SET on_call = false WHERE name = 'Amira';
COMMIT;
SELECT count(*) AS on_call FROM lab.doctors WHERE on_call;
```

```text
-- Session A
BEGIN
 on_call
---------
       2
(1 row)

-- Session B
BEGIN
 on_call
---------
       2
(1 row)

UPDATE 1
COMMIT

-- Session A
UPDATE 1
COMMIT
 on_call
---------
       0
(1 row)
```

Nobody is on call, even at `REPEATABLE READ`. With `SERIALIZABLE`, the second one fails:

```sql
-- Session A
BEGIN ISOLATION LEVEL SERIALIZABLE;
SELECT count(*) AS on_call FROM lab.doctors WHERE on_call;
-- Session B
BEGIN ISOLATION LEVEL SERIALIZABLE;
SELECT count(*) AS on_call FROM lab.doctors WHERE on_call;
UPDATE lab.doctors SET on_call = false WHERE name = 'Ben';
COMMIT;
-- Session A
UPDATE lab.doctors SET on_call = false WHERE name = 'Amira';
ROLLBACK;
```

```text
-- Session A
BEGIN
 on_call
---------
       2
(1 row)

-- Session B
BEGIN
 on_call
---------
       2
(1 row)

UPDATE 1
COMMIT

-- Session A
ERROR:  could not serialize access due to read/write dependencies among transactions
DETAIL:  Reason code: Canceled on identification as a pivot, during write.
HINT:  The transaction might succeed if retried.
ROLLBACK
```

The general pattern is: **check a condition over several rows, and then change something that affects this condition.**

| Rule | Is broken if two at the same time |
|---|---|
| At least one administrator | Each remove a different one |
| At most two bookings per day | Each see one, and each add one |
| The sum of all accounts of a customer must not be negative | Withdraw from different accounts |
| A user name must be unique | Both find it free |
| A discount code may be redeemed 100 times | Both see 99 |

### Remedies

**1. A constraint, if there is one that fits.** For uniqueness, a unique key, and for overlapping periods, an [exclusion constraint](../11-tables-and-constraints/05-exclusion-constraints.md). This is always the best solution.

**2. Lock the rows that were read.** Both sessions then lock the same rows, and one has to wait:

```sql
-- Session A
BEGIN;
SELECT name FROM lab.doctors WHERE on_call ORDER BY name FOR UPDATE;
-- Session B
BEGIN;
SELECT name FROM lab.doctors WHERE on_call ORDER BY name FOR UPDATE;
-- Session A
UPDATE lab.doctors SET on_call = false WHERE name = 'Amira';
COMMIT;
-- Session B
ROLLBACK;
```

```text
-- Session A
BEGIN
 name
-------
 Amira
 Ben
(2 rows)

-- Session B
BEGIN
(waits)

-- Session A
UPDATE 1
COMMIT

-- Session B continues
 name
------
 Ben
(1 row)

-- Session B
ROLLBACK
```

B now sees only one doctor, and refuses the request.

**3. Lock a representative row.** With "at most two bookings per day", there may be no row yet that could be locked. `FOR UPDATE` cannot lock what does not exist. So lock something that always exists, such as the row of the room or the day, or an [advisory lock](08-job-queues-and-advisory-locks.md#advisory-locks). Everyone who adds a booking has to do this first.

**4. `SERIALIZABLE`**, with repetition.

**5. Turn the rule into a value.** A counter in one row with `CHECK (redeemed <= 100)` turns the condition over many rows into one over a single row, and the write skew into an ordinary conflict.

> [!WARNING]
> A trigger that checks with `SELECT count(*)` does not solve the problem. It also sees only its own snapshot. The same applies to a check in the application immediately before the insert.

## How to find such errors

- Look for **"read, then write"** in the code: `if exists`, `if count < n`, `find` and then `save`.
- Ask with every rule: *what happens if two users do this at exactly the same time?*
- Test with two sessions, step by step as in this chapter, or with [`pgbench`](https://www.postgresql.org/docs/18/pgbench.html) and many simultaneous connections. Afterwards, check the rule with a query.
- Declare as many rules as possible as constraints. They then apply regardless of the isolation level.

## Differences in other databases

- **MySQL** at `REPEATABLE READ`: the lost update happens there **without** an error, unlike in PostgreSQL. `FOR UPDATE` also locks gaps between rows, and thereby prevents phantoms.
- **Oracle**: write skew is also possible at the level called `SERIALIZABLE`.
- **SQL Server**: `SERIALIZABLE` uses range locks, so transactions wait for each other, and deadlocks are more frequent. `SNAPSHOT` allows write skew.
- **CockroachDB** uses `SERIALIZABLE` as its default.

## Common mistakes

- **Checking in the application, without protection in the database.**
- **Believing that a transaction is enough.** "But I used `BEGIN`" is the most frequent misunderstanding in this field.
- **`FOR UPDATE` on rows that do not exist yet.**
- **Relying on `REPEATABLE READ` against write skew.**
- **Not checking the number of changed rows.**

## Interview questions

<details>
<summary><strong>1. What is a lost update, and how do you prevent it?</strong></summary>

Two transactions read the same value, calculate, and write. The second overwrites the first. I prevent it by calculating in the statement (`SET x = x - 1`), with `SELECT ... FOR UPDATE`, with a version column, or with `REPEATABLE READ` and repetition.

</details>

<details>
<summary><strong>2. What is the difference between a non-repeatable read and a phantom?</strong></summary>

With a non-repeatable read, a row that has already been read has a different value, or has been deleted. With a phantom, a repeated search returns new rows that match the condition. In PostgreSQL, both are possible at `READ COMMITTED`, and neither from `REPEATABLE READ` upwards.

</details>

<details>
<summary><strong>3. Explain write skew.</strong></summary>

Two transactions read overlapping data, each make a decision that is correct on its own, and change *different* rows. Together, they break a rule, for example "at least one doctor on call". Snapshot isolation does not notice it, because no row is changed twice. Remedies are `SERIALIZABLE`, locking the rows read, or a constraint.

</details>

<details>
<summary><strong>4. How do you prevent two customers from buying the last copy?</strong></summary>

With one statement: `UPDATE books SET stock = stock - 1 WHERE book_id = $1 AND stock >= 1`, and checking the number of changed rows. A `CHECK (stock >= 0)` provides additional protection. Checking the stock first and changing it afterwards would be a lost update or overselling.

</details>

## Exercises

**1.** Name the anomaly: (a) Two employees assign the last free seat in the same flight, each to their own customer, in different rows of `tickets`. (b) Two editors save the same article, and the changes of one are gone. (c) A report shows a total that never existed.

<details>
<summary>Show answer</summary>

(a) Write skew: both saw one free seat, and both added a row. If the seat has a number, a unique key on `(flight, seat)` helps. (b) Lost update. (c) Read skew.

</details>

**2.** A discount code may be redeemed three times. Write a statement that ensures this, even with many simultaneous requests.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE TEMP TABLE codes (code text PRIMARY KEY, redeemed int NOT NULL DEFAULT 0, allowed int NOT NULL);
INSERT INTO codes VALUES ('SUMMER', 2, 3);
UPDATE codes SET redeemed = redeemed + 1 WHERE code = 'SUMMER' AND redeemed < allowed RETURNING redeemed;
UPDATE codes SET redeemed = redeemed + 1 WHERE code = 'SUMMER' AND redeemed < allowed RETURNING redeemed;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 1
 redeemed
----------
        3
(1 row)

UPDATE 1
 redeemed
----------
(0 rows)

UPDATE 0
ROLLBACK
```

The third redemption succeeds, the fourth changes no row. In parallel sessions, the second would wait for the first, and then check the condition again.

</details>

**3.** Would a unique key have prevented the doctor problem? What could the schema look like so that a constraint is enough?

<details>
<summary>Show answer</summary>

Not directly, as "at least one" cannot be expressed as uniqueness. But you can reverse the rule: a table `duty (day PRIMARY KEY, doctor NOT NULL)`, with exactly one responsible doctor for each day. A doctor can then not simply leave, but only be replaced by another.

</details>

## Summary

- "Read, calculate, write" leads to lost updates. Let the database calculate, or lock.
- "Check several rows, then change another" leads to write skew. `REPEATABLE READ` is not enough here.
- The best remedy is a constraint, followed by a statement with a condition, a lock, and `SERIALIZABLE`.
- With every rule, ask what happens if two do it at the same time.

---

Previous: [Isolation Levels](03-isolation-levels.md) | [Module 22 contents](README.md) | Next: [Row-Level Locks](05-row-level-locks.md)
