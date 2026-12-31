# Deadlocks

Previous: [Table-Level Locks](06-table-level-locks.md) | [Module 22 contents](README.md) | Next: [Job Queues and Advisory Locks](08-job-queues-and-advisory-locks.md)

Two transactions each hold a lock that the other needs. Neither can continue, and waiting does not help. PostgreSQL recognises this, and sacrifices one of them. A deadlock is therefore not a disaster, but an error that you can handle. Frequent deadlocks, however, ruin performance, and are nearly always avoidable.

**You will learn to:**

- explain how a deadlock arises, and read its message
- avoid deadlocks with a fixed order
- recognise less obvious causes
- repeat transactions correctly

## How it arises

![Above: each session holds what the other needs. Below: both take the locks in the same order, and no circle arises.](images/deadlock.svg)

*Figure 1. The circle is the problem, and not the waiting.*

Two transfers at the same time, in opposite directions:

```sql
-- Session A
BEGIN;
UPDATE lab.accounts SET balance = balance - 10 WHERE account_id = 1;
-- Session B
BEGIN;
UPDATE lab.accounts SET balance = balance - 20 WHERE account_id = 2;
-- Session A
UPDATE lab.accounts SET balance = balance + 10 WHERE account_id = 2;
-- Session B
UPDATE lab.accounts SET balance = balance + 20 WHERE account_id = 1;
-- Session A
COMMIT;
-- Session B
ROLLBACK;
```

```text
-- Session A
BEGIN
UPDATE 1

-- Session B
BEGIN
UPDATE 1

-- Session A
(waits)

-- Session B
ERROR:  deadlock detected
DETAIL:  Process 102 waits for ShareLock on transaction 5001; blocked by process 101.
Process 101 waits for ShareLock on transaction 5002; blocked by process 102.
HINT:  See server log for query details.
CONTEXT:  while updating tuple (0,1) in relation "accounts"

-- Session A continues
UPDATE 1

-- Session A
COMMIT

-- Session B
ROLLBACK
```

How to read the message (your process and transaction numbers are different):

- Process 102 (session B) is waiting for transaction 5001, which belongs to process 101.
- Process 101 (session A) is waiting for transaction 5002, which belongs to process 102. The circle is closed.
- `while updating tuple (0,1) in relation "accounts"` names the row at which it happened.

B was cancelled, its changes were undone, and A was able to continue. The error has the code `40P01`. The *server log* also contains the statements of both sessions, and is the most important source for finding the cause.

### When is it detected?

Checking for a circle is expensive. Therefore, a session first waits for one second (`deadlock_timeout`), and only then checks. Normally, the lock has long been free by then. The session whose check finds the circle is cancelled. You cannot choose which one it is.

## What deadlocks cost

I let 16 connections each move amounts between two of 20 rows, once in random order, and once with the smaller number first:

| Order | Transactions per second |
|---|---|
| Random | **8** |
| Fixed, smaller id first | **8,757** |

A factor of a thousand. While a deadlock is waiting for its detection, *for a whole second*, it holds its locks, and all others that need one of these rows also get stuck. This is an extreme case with only 20 rows. But it shows why "the application simply repeats it" is not enough if deadlocks are frequent.

## The most important rule: a fixed order

If all transactions take their locks in the same order, no circle can arise. The second one then already waits at the first lock.

```sql
-- Session A
BEGIN;
SELECT account_id FROM lab.accounts WHERE account_id IN (1, 2) ORDER BY account_id FOR NO KEY UPDATE;
-- Session B
BEGIN;
SELECT account_id FROM lab.accounts WHERE account_id IN (2, 1) ORDER BY account_id FOR NO KEY UPDATE;
-- Session A
UPDATE lab.accounts SET balance = balance - 10 WHERE account_id = 1;
UPDATE lab.accounts SET balance = balance + 10 WHERE account_id = 2;
COMMIT;
-- Session B
UPDATE lab.accounts SET balance = balance - 20 WHERE account_id = 2;
UPDATE lab.accounts SET balance = balance + 20 WHERE account_id = 1;
COMMIT;
SELECT account_id, balance FROM lab.accounts ORDER BY account_id;
```

```text
-- Session A
BEGIN
 account_id
------------
          1
          2
(2 rows)

-- Session B
BEGIN
(waits)

-- Session A
UPDATE 1
UPDATE 1
COMMIT

-- Session B continues
 account_id
------------
          1
          2
(2 rows)

-- Session B
UPDATE 1
UPDATE 1
COMMIT
 account_id | balance
------------+---------
          1 |  110.00
          2 |   90.00
          3 |  100.00
(3 rows)
```

First lock all rows needed, sorted by the key, and then change them in any order. In the application, sorting the list of ids before the loop is often enough.

## Less obvious causes

### One statement, many rows

A single `UPDATE` can also be involved in a deadlock. It locks its rows in the order in which it finds them, and this depends on the plan. Two statements that change the same 1,000 rows with different plans can meet head-on. `UPDATE` has no `ORDER BY`, so lock beforehand:

```sql
WITH locked AS (
    SELECT account_id FROM lab.accounts WHERE balance >= 100 ORDER BY account_id FOR NO KEY UPDATE
)
UPDATE lab.accounts AS a
SET balance = a.balance + 1
FROM locked
WHERE a.account_id = locked.account_id;
```

```text
UPDATE 3
```

The same applies to `INSERT ... ON CONFLICT DO UPDATE` with many rows. Sort them by the key before inserting.

### Upgrading a lock

Two sessions lock the same row with `FOR SHARE`, which is allowed. Then both want to change it:

```sql
-- Session A
BEGIN;
SELECT balance FROM lab.accounts WHERE account_id = 1 FOR SHARE;
-- Session B
BEGIN;
SELECT balance FROM lab.accounts WHERE account_id = 1 FOR SHARE;
-- Session A
UPDATE lab.accounts SET balance = balance - 10 WHERE account_id = 1;
-- Session B
UPDATE lab.accounts SET balance = balance - 20 WHERE account_id = 1;
-- Session A
COMMIT;
-- Session B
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
BEGIN
 balance
---------
  100.00
(1 row)

-- Session A
(waits)

-- Session B
ERROR:  deadlock detected
DETAIL:  Process 102 waits for ShareLock on transaction 5001; blocked by process 101.
Process 101 waits for ShareLock on transaction 5002; blocked by process 102.
HINT:  See server log for query details.
CONTEXT:  while updating tuple (0,1) in relation "accounts"

-- Session A continues
UPDATE 1

-- Session A
COMMIT

-- Session B
ROLLBACK
```

Here, sorting does not help, as only one row is involved. **Take the strongest lock that you will need right at the beginning**: `FOR NO KEY UPDATE` in place of `FOR SHARE`.

### Triggers, foreign keys and indexes

- **Triggers** change further tables that you do not see in the statement, such as a total in the parent row.
- **Foreign keys** lock the parent row. If one transaction inserts a child and then changes the parent, and another does the reverse, a circle can arise.
- **Unique indexes**: two transactions insert the same keys in a different order.

In all cases, look in the server log for the statements involved, and establish a common order.

## Avoiding and dealing with them

```mermaid
flowchart TD
    A["Deadlock in the log"] --> B{"Several rows in<br/>different order?"}
    B -->|yes| C["Lock sorted<br/>by key"]
    B -->|no| D{"Weak lock first,<br/>then a strong one?"}
    D -->|yes| E["Take the strong<br/>one immediately"]
    D -->|no| F{"Different tables in<br/>a different order?"}
    F -->|yes| G["Same order of tables<br/>in all transactions"]
    F -->|no| H["Look for triggers,<br/>foreign keys, indexes"]
```

1. **Fixed order** of rows and tables.
2. **Short transactions**, so that the locks overlap less often.
3. **The strongest necessary lock first.**
4. **Repeat.** Error `40P01` is handled like `40001`: roll back the [entire transaction, and repeat it](03-isolation-levels.md#error-40001-simply-repeat) after a short random pause. Every application should be able to do this, as deadlocks can never be ruled out entirely.

Do not change `deadlock_timeout` hastily. A lower value detects the circle sooner, but checks more often in vain. It treats the symptom.

You can see how often it happens with:

```text
SELECT datname, deadlocks FROM pg_stat_database WHERE datname = current_database();
```

A few per day are normal. A few per minute are a design error.

## Differences in other databases

- **MySQL (InnoDB)** checks immediately when waiting, and cancels the transaction with the fewest changes. `SHOW ENGINE INNODB STATUS` shows the last one. Because of gap locks, deadlocks are more frequent there, even with inserts.
- **SQL Server** checks about every five seconds, and chooses the cheapest victim. With `DEADLOCK_PRIORITY`, you can influence the choice.
- **Oracle** cancels only the *statement*, and not the transaction. The application has to roll back itself.

## Common mistakes

- **Confusing a deadlock with a long wait.** In a blockage without a circle, PostgreSQL waits for ever, unless a time limit is set.
- **Repeating only the failed statement.**
- **Repeating immediately and without a limit.**
- **Looking only at the statement in the error message.** The other session is just as much involved.
- **Increasing the server's resources**, because deadlocks look like a performance problem.

## Interview questions

<details>
<summary><strong>1. What is a deadlock, and how does the database deal with it?</strong></summary>

Two or more transactions wait for each other in a circle. PostgreSQL checks after one second of waiting whether there is a circle, and then cancels one of the transactions with error 40P01. The others can continue, and the cancelled one should be repeated.

</details>

<details>
<summary><strong>2. How do you avoid deadlocks?</strong></summary>

By having all transactions take their locks in the same order, for example sorted by primary key and with a fixed order of tables. In addition: short transactions, and requesting the strongest necessary lock at the beginning. As a safety net, the application repeats cancelled transactions.

</details>

<details>
<summary><strong>3. Can two single <code>UPDATE</code> statements without <code>BEGIN</code> cause a deadlock?</strong></summary>

Yes, if each of them changes several rows and they encounter them in a different order, for example because one uses an index and the other a full scan. Triggers and foreign keys can also lead to additional locks.

</details>

<details>
<summary><strong>4. What is the difference between a deadlock and a blockage?</strong></summary>

In a blockage, one session waits for another that could continue, and it resolves itself when that one ends. In a deadlock, both wait for each other, and it would never resolve itself. PostgreSQL detects only deadlocks automatically. Blockages need time limits or intervention.

</details>

## Exercises

**1.** Can a deadlock arise here?

```text
A: updates book 1, then book 3, then book 7
B: updates book 3, then book 7
C: updates book 7, then book 1
```

<details>
<summary>Show answer</summary>

Yes, between A and C: A holds 1 and wants 7, and C holds 7 and wants 1. A and B alone would be harmless, as both go in ascending order. If C also starts with 1, the danger is gone.

</details>

**2.** An order with several books reduces the stock in a loop, in the order of the shopping basket. What do you change?

<details>
<summary>Show answer</summary>

Sort the items by `book_id` before the loop. Or better, one statement that first locks the rows in sorted order. If it returns fewer rows than the basket has, a book is out of stock, and the application has to roll back:

```sql
BEGIN;
WITH basket (book_id, quantity) AS (VALUES (7, 1), (3, 2)),
locked AS (
    SELECT b.book_id FROM books AS b JOIN basket USING (book_id)
    ORDER BY b.book_id FOR NO KEY UPDATE OF b
)
UPDATE books AS b
SET stock = b.stock - basket.quantity
FROM basket JOIN locked USING (book_id)
WHERE b.book_id = basket.book_id AND b.stock >= basket.quantity
RETURNING b.book_id, b.stock;
ROLLBACK;
```

```text
BEGIN
 book_id | stock
---------+-------
       3 |    10
       7 |     8
(2 rows)

UPDATE 2
ROLLBACK
```

</details>

**3.** Why does it help to add a *random* pause before repeating?

<details>
<summary>Show answer</summary>

If both transactions were repeated after exactly the same time, they would meet again in the same way. The random time separates them. It should become longer with each attempt, so that an overloaded system can recover.

</details>

## Summary

- A deadlock is a circle of waiting transactions. PostgreSQL cancels one of them after a second.
- Always lock in the same order, and take the strongest necessary lock first.
- Large `UPDATE` statements, upserts, triggers and foreign keys can also be involved.
- Repeat the entire transaction, with a random pause and an upper limit.
- Frequent deadlocks reduce the throughput dramatically. Look for the cause in the server log.

---

Previous: [Table-Level Locks](06-table-level-locks.md) | [Module 22 contents](README.md) | Next: [Job Queues and Advisory Locks](08-job-queues-and-advisory-locks.md)
