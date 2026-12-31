# DDL Locks and Safe Changes

Previous: [Versioned Migrations](01-versioned-migrations.md) | [Module 14 contents](README.md) | Next: [Expand and Contract](03-expand-and-contract.md)

A migration adds a column. It takes two milliseconds on the test system. In production, the whole site stands still for a minute. How can that be? The answer is in the locks that `ALTER TABLE` needs, and above all in how PostgreSQL *queues* for them. Whoever understands this chapter can change tables while thousands of users are working.

**You will learn to:**

- explain how a harmless change can bring everything to a halt
- look up which changes are quick, and which rewrite the table
- add constraints and indexes without blocking writes
- protect every migration with a timeout

## The queue

`ALTER TABLE` usually needs the strongest lock, `ACCESS EXCLUSIVE`. It conflicts with every other use of the table, including a simple `SELECT`. This is fine as long as the change is fast. The danger lies in *waiting* for the lock:

![ALTER TABLE waits for a long report, and all later queries wait behind ALTER TABLE.](images/lock-queue.svg)

*Figure 1. The waiting statement blocks everyone who comes after it.*

A report has been reading the table for some time. `ALTER TABLE` has to wait for it to finish. New queries are not allowed to overtake the waiting `ALTER TABLE`. So they wait too, although they would get along with the report perfectly well.

I tried this with a report of four seconds and a query that reads one row:

| Situation | Duration of the read |
|---|---|
| Before `ALTER TABLE` | 1.5 ms |
| While `ALTER TABLE` was waiting | 2,943 ms |
| With `lock_timeout = '200ms'` in the migration | 156 ms |

If the report had run for ten minutes, or if someone had forgotten an open transaction, nobody could have used the table for that long.

## Always set lock_timeout

```sql
SET lock_timeout = '2s';
SHOW lock_timeout;
```

```text
SET
 lock_timeout
--------------
 2s
(1 row)
```

If the lock is not available within this time, the migration fails, and the queue clears at once. Nothing has been changed. Then you try again, a few times with a pause in between.

> [!IMPORTANT]
> A migration that fails and is repeated is harmless. One that waits is not.

A typical migration begins like this:

```text
SET lock_timeout = '2s';
SET statement_timeout = '30s';
ALTER TABLE customers ADD COLUMN phone text;
```

`statement_timeout` limits the total duration, as protection against a change that unexpectedly rewrites the table. Omit it for operations that are meant to take long, such as `CREATE INDEX CONCURRENTLY`.

Before an important migration, look for long transactions that would be in the way:

```text
SELECT pid, now() - xact_start AS duration, state, left(query, 50) AS query
FROM pg_stat_activity
WHERE xact_start < now() - interval '1 minute'
ORDER BY xact_start;
```

## What does a change cost?

Three things matter: how strong the lock is, whether all rows are read, and whether all rows are rewritten. I measured these on a table with two million short rows. For a table fifty times the size, multiply the times of the changes that read or rewrite all rows by about fifty. The others stay as fast as they are:

| Change | Lock | Rows | Time |
|---|---|---|---|
| Add a column, without a default or with a constant one | Access exclusive | | 1-2 ms |
| Add a virtual generated column | Access exclusive | | 1 ms |
| Drop or rename a column, set a default | Access exclusive | | 1-2 ms |
| `varchar(20)` to `varchar(50)` or `text` | Access exclusive | | 1 ms |
| `SET NOT NULL` | Access exclusive | Reads all | 103 ms |
| Add a `CHECK` | Access exclusive | Reads all | 82 ms |
| Add a foreign key | Share row exclusive, on both tables | Reads all | 141 ms |
| `CREATE INDEX` | Share | Reads all | 590 ms |
| Add `UNIQUE` | Access exclusive | Reads all | 345 ms |
| `integer` to `bigint` | Access exclusive | **Rewrites all** | 1,300 ms |
| Add a stored generated column | Access exclusive | **Rewrites all** | 1,600 ms |
| Add a column with a varying default, such as `gen_random_uuid()` | Access exclusive | **Rewrites all** | 3,300 ms |

What the locks mean for others:

| Lock | Others can read | Others can write |
|---|---|---|
| Access exclusive | No | No |
| Share row exclusive, share | Yes | No |
| Share update exclusive | Yes | Yes |

The first four rows of the first table are safe, given a `lock_timeout`. For all the others, there is a gentler way.

You can determine the lock of any statement yourself. Run it in a transaction and look into `pg_locks`:

```sql
BEGIN;
CREATE TEMP TABLE parent (id int PRIMARY KEY);
CREATE TEMP TABLE child (id int, parent_id int);
COMMIT;
BEGIN;
ALTER TABLE child ADD FOREIGN KEY (parent_id) REFERENCES parent;
SELECT relation::regclass AS table_name, mode
FROM pg_locks
WHERE pid = pg_backend_pid()
  AND relation IN ('parent'::regclass, 'child'::regclass)
  AND mode = 'ShareRowExclusiveLock'
ORDER BY table_name;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
CREATE TABLE
COMMIT
BEGIN
ALTER TABLE
 table_name |         mode
------------+-----------------------
 parent     | ShareRowExclusiveLock
 child      | ShareRowExclusiveLock
(2 rows)

ROLLBACK
```

## Constraints in two steps

`NOT VALID` creates a constraint that applies to new and changed rows at once, but does not check the existing ones. That takes a millisecond. `VALIDATE CONSTRAINT` then checks the old rows, with a weak lock that lets others read and write:

```sql
BEGIN;
CREATE TEMP TABLE accounts (id int PRIMARY KEY, balance numeric);
INSERT INTO accounts VALUES (1, 100), (2, -5);

ALTER TABLE accounts ADD CONSTRAINT balance_not_negative CHECK (balance >= 0) NOT VALID;
SAVEPOINT s;
INSERT INTO accounts VALUES (3, -1);
ROLLBACK TO s;
ALTER TABLE accounts VALIDATE CONSTRAINT balance_not_negative;
ROLLBACK TO s;

UPDATE accounts SET balance = 0 WHERE balance < 0;
ALTER TABLE accounts VALIDATE CONSTRAINT balance_not_negative;
SELECT conname, convalidated FROM pg_constraint WHERE conname = 'balance_not_negative';
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 2
ALTER TABLE
SAVEPOINT
ERROR:  new row for relation "accounts" violates check constraint "balance_not_negative"
DETAIL:  Failing row contains (3, -1).
ROLLBACK
ERROR:  check constraint "balance_not_negative" of relation "accounts" is violated by some row
ROLLBACK
UPDATE 1
ALTER TABLE
       conname        | convalidated
----------------------+--------------
 balance_not_negative | t
(1 row)

ROLLBACK
```

New rows were checked from the start. The validation found the old faulty row, which was corrected.

Run the two steps in **separate transactions**. In a single one, the strong lock of the first step would be held until the end of the second. The example above uses one only because everything is undone afterwards.

This works for `CHECK`, for foreign keys, and from PostgreSQL 18 for `NOT NULL` as well:

```sql
BEGIN;
CREATE TEMP TABLE people (id int, email text);
INSERT INTO people VALUES (1, 'asha@example.com');
ALTER TABLE people ADD CONSTRAINT people_email_required NOT NULL email NOT VALID;
ALTER TABLE people VALIDATE CONSTRAINT people_email_required;
SELECT attname, attnotnull FROM pg_attribute WHERE attrelid = 'people'::regclass AND attname = 'email';
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 1
ALTER TABLE
ALTER TABLE
 attname | attnotnull
---------+------------
 email   | t
(1 row)

ROLLBACK
```

Before version 18, take a detour. Add `CHECK (email IS NOT NULL) NOT VALID`, validate it, and run `SET NOT NULL`. PostgreSQL recognises the validated check and does not read the table again. In my test, this took 1 ms, against 103 ms. The check can then be dropped.

## Indexes without blocking

An ordinary `CREATE INDEX` blocks all writes until it is finished. `CREATE INDEX CONCURRENTLY` does not:

| | `CREATE INDEX` | `CREATE INDEX CONCURRENTLY` |
|---|---|---|
| Others can write | No | Yes |
| Time for two million rows | 590 ms | 780 ms |
| In a transaction | Yes | No |
| After an error | Nothing remains | An invalid index remains |

It reads the table twice, and waits for running transactions in between. So a forgotten open transaction can delay it indefinitely, though reads and writes continue in the meantime.

The last row of the table deserves attention. This is what happens when a unique index meets duplicates:

```text
CREATE UNIQUE INDEX CONCURRENTLY members_email_key ON members (email);
ERROR:  could not create unique index "members_email_key"
DETAIL:  Key (email)=(asha@example.com) is duplicated.

SELECT indexrelid::regclass AS index_name, indisvalid FROM pg_index WHERE NOT indisvalid;
    index_name     | indisvalid
-------------------+------------
 members_email_key | f
(1 row)
```

The index exists, but no query uses it. It can still cost time on every write. Remove it with `DROP INDEX CONCURRENTLY`, correct the data, and try again. With `CREATE INDEX CONCURRENTLY IF NOT EXISTS`, the invalid index would count as existing, and the migration would wrongly appear to have succeeded. Check for invalid indexes after each such migration.

A unique constraint or a primary key can take over a finished index. This needs only a moment:

```sql
BEGIN;
CREATE TEMP TABLE members (id int, email text);
CREATE UNIQUE INDEX members_email_key ON members (email);
ALTER TABLE members ADD CONSTRAINT members_email_key UNIQUE USING INDEX members_email_key;
SELECT conname, contype, conindid::regclass AS index_name
FROM pg_constraint WHERE conrelid = 'members'::regclass;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
CREATE INDEX
ALTER TABLE
      conname      | contype |    index_name
-------------------+---------+-------------------
 members_email_key | u       | members_email_key
(1 row)

ROLLBACK
```

In production, create the index with `CONCURRENTLY` in a migration of its own beforehand.

## A recipe for every case

| Goal | Safe procedure |
|---|---|
| New required column | Add it with a constant default |
| New column with a computed value | Add it empty, [fill it in batches](04-backfilling-large-tables.md), then `NOT NULL` in two steps |
| `NOT NULL` for an existing column | `NOT VALID`, then `VALIDATE` |
| Foreign key | `NOT VALID`, then `VALIDATE`. First create the index `CONCURRENTLY` |
| `UNIQUE` | Index `CONCURRENTLY`, then `USING INDEX` |
| `integer` to `bigint` | New column, [expand and contract](03-expand-and-contract.md) |
| Rename a column | [Expand and contract](03-expand-and-contract.md) |
| Drop a column | First remove it from the code, then drop it |

```mermaid
flowchart TD
    A["Planned change"] --> B{"Rewrites all rows?"}
    B -->|yes| C["New column, fill in batches,<br/>switch over"]
    B -->|no| D{"Reads all rows?"}
    D -->|"yes, constraint"| E["NOT VALID, then VALIDATE"]
    D -->|"yes, index"| F["CONCURRENTLY"]
    D -->|no| G["Run directly"]
    C --> H["Always with lock_timeout"]
    E --> H
    F --> H
    G --> H
```

For a small table with a few thousand rows, none of this matters. All changes finish within milliseconds, and the direct way is right. The queue is a danger even there, so `lock_timeout` is always worthwhile.

Also keep the number of tables changed in one transaction small. Locks are held until the end, and two migrations or programs that lock the same tables in a different order can cause a *deadlock*, in which each waits for the other ([Module 22](../22-transactions-and-concurrency/07-deadlocks.md)).

Linters such as Squawk and `strong_migrations` (for Rails) check migrations automatically for dangerous statements.

## Differences in other databases

- **MySQL** has `ALGORITHM=INSTANT` and `INPLACE` for many changes, and external tools such as gh-ost and pt-online-schema-change that build a copy of the table. It has a queue for metadata locks with the same danger, and the setting `lock_wait_timeout`.
- **SQL Server** and **Oracle** can create indexes online in their larger editions.
- **Older versions of PostgreSQL**: before version 11, adding a column with a constant default rewrote the table. Much advice on the internet dates from that time.

## Common mistakes

- **No `lock_timeout`.**
- **Testing on an empty database** and concluding that the migration is fast.
- **`NOT VALID` and `VALIDATE` in the same transaction.**
- **`CREATE INDEX` without `CONCURRENTLY`** on a large table in use.
- **Not looking for invalid indexes.**
- **Several `ALTER TABLE` statements that each rewrite the table.** Combine the changes into one statement, so that the table is rewritten only once.

## Interview questions

<details>
<summary><strong>1. Why can an <code>ALTER TABLE</code> that takes one millisecond block an application for minutes?</strong></summary>

It needs an access exclusive lock, and has to wait until all running transactions have released the table. All later queries queue behind it, including reads. The duration is determined by the longest running transaction, not by the change. A short `lock_timeout` with repetition prevents this.

</details>

<details>
<summary><strong>2. How do you add a foreign key to a large table in use?</strong></summary>

First create an index on the referencing column with `CONCURRENTLY`. Then add the constraint with `NOT VALID`, which takes a moment and applies to new rows. In a second transaction, run `VALIDATE CONSTRAINT`, which checks the old rows while reads and writes continue.

</details>

<details>
<summary><strong>3. What are the disadvantages of <code>CREATE INDEX CONCURRENTLY</code>?</strong></summary>

It takes longer, cannot run in a transaction, waits for all older transactions, and leaves behind an invalid index after an error, which has to be dropped. In return, it does not block writes.

</details>

<details>
<summary><strong>4. Which changes rewrite the whole table?</strong></summary>

Changes to most data types, such as `integer` to `bigint`, columns with a varying default, and stored generated columns. Not rewritten: columns without a default or with a constant one, virtual generated columns, longer `varchar`, and dropping or renaming columns.

</details>

## Exercises

**1.** Put these into the order of a safe migration for a large table `orders`: validate the foreign key; create an index on `coupon_id`; add the column `coupon_id`; add the foreign key as `NOT VALID`. Which steps need their own transaction?

<details>
<summary>Show answer</summary>

1. Add the column `coupon_id`
2. Add the foreign key as `NOT VALID`
3. `CREATE INDEX CONCURRENTLY`
4. `VALIDATE CONSTRAINT`

Steps 1 and 2 may be together, as both are fast. Step 3 cannot run in a transaction. It may also come before step 2, as in the recipe above. Step 4 needs its own transaction. Since the new column is still empty, the validation is quick, but has to read all rows. In fact, `ADD COLUMN coupon_id bigint REFERENCES coupons` in one step would be just as good here in place of steps 1, 2 and 4: with a new, empty column there is nothing to check. Only the index remains to be created. The four steps are necessary if the column already contains data.

</details>

**2.** Find out which lock `ALTER TABLE ... VALIDATE CONSTRAINT` takes on a temporary table.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE TEMP TABLE t (a int);
ALTER TABLE t ADD CONSTRAINT a_positive CHECK (a > 0) NOT VALID;
COMMIT;
BEGIN;
ALTER TABLE t VALIDATE CONSTRAINT a_positive;
SELECT mode FROM pg_locks WHERE pid = pg_backend_pid() AND relation = 't'::regclass;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
ALTER TABLE
COMMIT
BEGIN
ALTER TABLE
           mode
--------------------------
 ShareUpdateExclusiveLock
(1 row)

ROLLBACK
```

`ShareUpdateExclusiveLock` conflicts with other changes to the structure, but not with `SELECT`, `INSERT`, `UPDATE` or `DELETE`.

</details>

**3.** A migration contains `ALTER TABLE payments ALTER COLUMN amount TYPE numeric(12, 2)`, previously `numeric(8, 2)`. Does it rewrite the table? Find out with `pg_relation_filenode`, which changes when a table is rewritten.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE TEMP TABLE pay (amount numeric(8, 2), code varchar(10));
CREATE TEMP TABLE before AS SELECT pg_relation_filenode('pay') AS node;
ALTER TABLE pay ALTER COLUMN amount TYPE numeric(12, 2);
SELECT pg_relation_filenode('pay') <> node AS rewritten_by_wider_numeric FROM before;
ALTER TABLE pay ALTER COLUMN amount TYPE numeric(12, 4);
SELECT pg_relation_filenode('pay') <> node AS rewritten_by_more_decimals FROM before;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
SELECT 1
ALTER TABLE
 rewritten_by_wider_numeric
----------------------------
 f
(1 row)

ALTER TABLE
 rewritten_by_more_decimals
----------------------------
 t
(1 row)

ROLLBACK
```

More digits before the decimal point need no rewrite. A different number of decimal places does.

</details>

## Summary

- `ALTER TABLE` waits for running transactions, and everybody else waits behind it. Set a `lock_timeout`, and repeat.
- Know which changes read or rewrite all rows.
- Add constraints with `NOT VALID` and `VALIDATE`, in separate transactions.
- Create indexes with `CONCURRENTLY`, and look for invalid ones afterwards.

---

Previous: [Versioned Migrations](01-versioned-migrations.md) | [Module 14 contents](README.md) | Next: [Expand and Contract](03-expand-and-contract.md)
