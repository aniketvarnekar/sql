# ACID Properties

Previous: [Tuning Case Studies](../21-query-tuning/06-tuning-case-studies.md) | [Module 22 contents](README.md) | Next: [Transactions and Savepoints](02-transactions-and-savepoints.md)

A customer transfers 30 euros. The amount is deducted from one account, and added to the other. What if the server fails between the two steps? What if someone else changes the same accounts at that moment? Databases answer these questions with **transactions**. Their four guarantees have the abbreviation ACID.

**You will learn to:**

- explain atomicity, consistency, isolation and durability with examples
- know what the database guarantees, and what remains your task
- open the two sessions that you need for this module
- judge when you can relax durability

## Preparation: two sessions

This module is about things that happen at the same time. You therefore need two terminal windows, each with its own `psql`. The practice tables are in the schema `lab`:

```bash
docker compose up -d --wait                             # once, to make the new folder available
docker compose exec db psql -U student -d bookstore     # in both windows
```

Then, in one of the two `psql` sessions:

```text
\i /concurrency/reset.sql
```

Run [`reset.sql`](../database/concurrency/reset.sql) before each example. It restores the starting state. Without Docker, use the path `database/concurrency/reset.sql`.

The examples show who does what. Execute the parts in this order, each in its own window:

```sql
-- Session A
BEGIN;
UPDATE lab.accounts SET balance = balance - 30 WHERE account_id = 1;
-- Session B
SELECT balance FROM lab.accounts WHERE account_id = 1;
UPDATE lab.accounts SET balance = balance + 5 WHERE account_id = 1;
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
 balance
---------
  100.00
(1 row)
(waits)

-- Session A
COMMIT

-- Session B continues
UPDATE 1

-- Session B
 balance
---------
   75.00
(1 row)
```

`(waits)` means that `psql` does not return: session B is blocked. It *continues* as soon as A has finished. All outputs in this module were recorded with real parallel sessions.

## Atomicity: all or nothing

Everything between `BEGIN` and `COMMIT` is a unit. Either all changes become permanent, or none:

```sql
BEGIN;
UPDATE lab.accounts SET balance = balance + 130 WHERE account_id = 2;
UPDATE lab.accounts SET balance = balance - 130 WHERE account_id = 1;
COMMIT;
SELECT account_id, balance FROM lab.accounts ORDER BY account_id;
```

```text
BEGIN
UPDATE 1
ERROR:  new row for relation "accounts" violates check constraint "accounts_balance_check"
DETAIL:  Failing row contains (1, Amira, -30.00).
ROLLBACK
 account_id | balance
------------+---------
          1 |  100.00
          2 |  100.00
          3 |  100.00
(3 rows)
```

The first change had already succeeded. The second violated the condition that a balance may not be negative. PostgreSQL answered the `COMMIT` with `ROLLBACK`, and account 2 has its old balance again.

The same happens if the connection breaks, the server crashes, or the power fails before the `COMMIT`. There is no half-completed transfer.

> [!IMPORTANT]
> Atomicity applies only to the database. An email that was sent, or a call to a payment provider, is not taken back by `ROLLBACK`. [Module 23](../23-application-integration/05-listen-notify-and-the-outbox-pattern.md#writing-to-two-systems) shows how to deal with this.

## Consistency: the rules apply

A transaction takes the database from one valid state to another. "Valid" means: all declared rules are satisfied. These are data types, `NOT NULL`, `CHECK`, unique keys and foreign keys.

The database only knows the rules you have declared. "The sum of all accounts stays the same" is not one of them. If your code deducts 30 and adds 20, the database will not notice. So consistency is a shared task:

| Who | Ensures |
|---|---|
| Database | Every declared constraint |
| You | That the rules are declared, and that each transaction is correct in terms of content |

## Isolation: as if alone

Several transactions run at the same time, but should not disturb each other. In the first example, session B saw the balance of 100 as long as A had not committed. Unfinished changes are never visible to others.

But this isolation has levels. Complete isolation, as if all transactions ran one after another, costs effort. That is why there are weaker settings, and PostgreSQL uses one of them by default. What can happen then is the topic of [Chapter 3](03-isolation-levels.md) and [Chapter 4](04-read-anomalies-and-write-skew.md). Most errors in connection with transactions arise here, and not with the other three letters.

## Durability: what is confirmed remains

When `COMMIT` returns, the changes are safe, even if the power fails a millisecond later. PostgreSQL first writes them to the [write-ahead log](../18-storage-internals/06-write-ahead-log-and-checkpoints.md), and waits until the disk has confirmed it.

This waiting is the most expensive part of small transactions. It can be switched off:

| Setting | Small transactions per second, one connection |
|---|---|
| `synchronous_commit = on` (default) | 6,600 |
| `synchronous_commit = off` | 13,000 |

With `off`, `COMMIT` returns before the log is on the disk. In a crash, the transactions of the last fraction of a second can be lost. The database nevertheless remains consistent. This can be acceptable for click statistics, and never for payments. It can be set for each transaction: `SET LOCAL synchronous_commit = off`.

> [!CAUTION]
> Do not confuse it with `fsync = off`. That can destroy the whole database in a power failure.

Durability protects against crashes, and not against a broken disk or a wrong `DELETE`. For this, you need [replicas](../25-operations/04-replication.md) and [backups](../25-operations/03-backup-and-point-in-time-recovery.md) (both in Module 25).

## The four together

```mermaid
flowchart LR
    B["BEGIN"] --> W["Changes, visible<br/>only to this transaction"]
    W -->|"COMMIT"| D["Permanent, and visible<br/>to everyone"]
    W -->|"ROLLBACK, error,<br/>lost connection, crash"| R["As if it had<br/>never happened"]
```

| Property | Question | Mechanism in PostgreSQL |
|---|---|---|
| Atomicity | What if something fails halfway? | Status of the transaction, old row versions |
| Consistency | Are the rules observed? | Constraints |
| Isolation | What do others see, and when? | Snapshots and locks |
| Durability | Is it still there after a crash? | Write-ahead log |

Because of the [row versions](../18-storage-internals/02-mvcc-and-row-visibility.md), rolling back is free of charge. The new versions are simply never regarded as valid.

## Differences in other databases

- **MySQL**: only with the engine InnoDB, the default. The older MyISAM knows no transactions. DDL statements such as `CREATE TABLE` end the transaction there.
- **Oracle**: no `BEGIN` is needed, as each statement starts a transaction, and you have to `COMMIT`.
- **SQLite** offers complete ACID, but only one writer at a time.
- **NoSQL systems** often guarantee atomicity only for a single document. MongoDB has had transactions over several documents since version 4.0.
- *BASE* (*basically available, soft state, eventually consistent*) describes the opposite approach of some distributed systems.

## Common mistakes

- **Not using a transaction for related changes.**
- **Believing that a transaction alone prevents all problems with simultaneous access.** At the default level, it does not.
- **Regarding consistency as the database's task**, without declaring constraints.
- **Expecting external effects to be rolled back.**
- **Confusing the C in ACID with the C in the CAP theorem.** There, it means that all nodes show the same state ([Module 26](../26-scaling-and-ecosystem/02-sharding.md#the-cap-theorem)).

## Interview questions

<details>
<summary><strong>1. Explain ACID with an example.</strong></summary>

With a transfer: *atomicity* means that both accounts are changed or none. *Consistency* means that rules such as "no negative balance" apply afterwards. *Isolation* means that another transaction does not see the intermediate state. *Durability* means that the confirmed transfer survives a crash.

</details>

<details>
<summary><strong>2. Who is responsible for consistency?</strong></summary>

Both. The database enforces the declared constraints. The application has to declare these, and ensure that each transaction is right in terms of content. The database cannot check rules it does not know.

</details>

<details>
<summary><strong>3. How does PostgreSQL ensure durability?</strong></summary>

At `COMMIT`, it writes the changes to the write-ahead log, and waits until this is on the disk. The data files follow later. After a crash, the log is replayed. With `synchronous_commit = off`, it does not wait, and the last transactions can be lost.

</details>

<details>
<summary><strong>4. Is a single <code>UPDATE</code> without <code>BEGIN</code> atomic?</strong></summary>

Yes. Each single statement is automatically a transaction of its own. If it changes 1,000 rows and fails with the last one, none is changed. You need `BEGIN` only if several statements belong together.

</details>

## Exercises

**1.** Which property is violated, or would have to be guaranteed? (a) After a power failure, a confirmed order is missing. (b) A report sees a transfer half completed. (c) An order exists without its items, because the program crashed. (d) An order refers to a customer who does not exist.

<details>
<summary>Show answer</summary>

(a) Durability. (b) Isolation. (c) Atomicity: order and items belong in one transaction. (d) Consistency: a foreign key is missing.

</details>

**2.** Transfer 30 from account 1 to account 2 in a transaction, and check that the total is unchanged.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
UPDATE lab.accounts SET balance = balance - 30 WHERE account_id = 1;
UPDATE lab.accounts SET balance = balance + 30 WHERE account_id = 2;
COMMIT;
SELECT account_id, balance, sum(balance) OVER () AS total FROM lab.accounts ORDER BY account_id;
```

```text
BEGIN
UPDATE 1
UPDATE 1
COMMIT
 account_id | balance | total
------------+---------+--------
          1 |   70.00 | 300.00
          2 |  130.00 | 300.00
          3 |  100.00 | 300.00
(3 rows)
```

</details>

**3.** For which of these data would you accept `synchronous_commit = off`: page views, orders, "last seen" of a user, password changes?

<details>
<summary>Show answer</summary>

For page views and "last seen". The loss of the last fraction of a second has no consequences there. An order or a password change that was confirmed to the user must not disappear.

</details>

## Summary

- A transaction makes several changes into a unit.
- Atomicity and durability are provided by the database. For consistency, you have to declare the rules.
- Isolation has levels, and the default is not complete isolation.
- Effects outside the database are not rolled back.

---

Previous: [Tuning Case Studies](../21-query-tuning/06-tuning-case-studies.md) | [Module 22 contents](README.md) | Next: [Transactions and Savepoints](02-transactions-and-savepoints.md)
