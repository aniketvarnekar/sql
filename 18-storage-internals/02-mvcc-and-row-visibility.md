# MVCC and Row Visibility

Previous: [Pages and Tuples](01-pages-and-tuples.md) | [Module 18 contents](README.md) | Next: [Vacuum, Bloat and Wraparound](03-vacuum-bloat-and-wraparound.md)

A report adds up all accounts. While it is running, someone transfers money from one account to another. Does the report see the money twice, or not at all? In PostgreSQL, neither. The report sees the state at the moment it began, and nobody has to wait. This works because an `UPDATE` does not overwrite the old row. It writes a **new version** next to it. This idea is called *multiversion concurrency control*, MVCC for short.

**You will learn to:**

- explain what `UPDATE` and `DELETE` really do on the disk
- understand which row version a transaction sees
- read the hidden columns `xmin` and `xmax`
- draw the practical conclusions for your work with PostgreSQL

## An UPDATE is a new row

```sql
CREATE TEMP TABLE accounts (account_id int, balance int);
INSERT INTO accounts VALUES (1, 100), (2, 500);
SELECT ctid, * FROM accounts;
UPDATE accounts SET balance = 80 WHERE account_id = 1;
SELECT ctid, * FROM accounts;
```

```text
CREATE TABLE
INSERT 0 2
 ctid  | account_id | balance
-------+------------+---------
 (0,1) |          1 |     100
 (0,2) |          2 |     500
(2 rows)

UPDATE 1
 ctid  | account_id | balance
-------+------------+---------
 (0,2) |          2 |     500
 (0,3) |          1 |      80
(2 rows)
```

The row for account 1 is no longer at (0,1), but at (0,3). The old version still exists. With `pageinspect`, you can see it:

```sql
BEGIN;
CREATE EXTENSION pageinspect;
CREATE TEMP TABLE accounts (account_id int, balance int);
INSERT INTO accounts VALUES (1, 100), (2, 500);
UPDATE accounts SET balance = 80 WHERE account_id = 1;
DELETE FROM accounts WHERE account_id = 2;

SELECT lp AS pointer, t_xmax <> 0 AS ended, t_ctid AS newest_version
FROM heap_page_items(get_raw_page('accounts', 0));
SELECT count(*) AS visible_rows FROM accounts;
ROLLBACK;
```

```text
BEGIN
CREATE EXTENSION
CREATE TABLE
INSERT 0 2
UPDATE 1
DELETE 1
 pointer | ended | newest_version
---------+-------+----------------
       1 | t     | (0,3)
       2 | t     | (0,2)
       3 | f     | (0,3)
(3 rows)

 visible_rows
--------------
            1
(1 row)

ROLLBACK
```

| Statement | What happens on the page |
|---|---|
| `INSERT` | A new version is written |
| `DELETE` | The existing version is marked as ended |
| `UPDATE` | Both: the old version is ended, and a new one is written |

Three tuples are on the page, but only one is visible. The old version of account 1 refers to its successor (0,3).

## xmin and xmax

Each transaction that changes something is given a number, the **transaction id** (`xid`). Each version carries two of them:

- `xmin`: the transaction that created this version
- `xmax`: the transaction that ended it, or 0

![An UPDATE leaves two versions. The snapshot decides which one a transaction sees.](images/row-versions.svg)

*Figure 1. The same row, in two versions.*

You can query both as hidden columns:

```sql
BEGIN;
CREATE TEMP TABLE accounts (account_id int, balance int);
INSERT INTO accounts VALUES (1, 100);
SELECT xmin = pg_current_xact_id()::xid AS created_by_me, xmax AS ended_by, * FROM accounts;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 1
 created_by_me | ended_by | account_id | balance
---------------+----------+------------+---------
 t             |        0 |          1 |     100
(1 row)

ROLLBACK
```

## Which version do I see?

At the beginning of a statement, PostgreSQL takes a **snapshot**. It records which transactions are complete at this moment. A version is visible if:

1. its `xmin` was committed before the snapshot (or is your own transaction), **and**
2. its `xmax` is 0, or belongs to another transaction that was not committed before the snapshot.

No row is compared by time, and no reader leaves a mark. Each reader decides for itself, for each version:

```mermaid
sequenceDiagram
    participant R as Report
    participant T as Accounts
    participant W as Transfer
    R->>T: SELECT sum(balance), snapshot taken
    Note over R,T: reads account 1: 100
    W->>T: UPDATE account 1: 100 to 80
    W->>T: UPDATE account 2: 500 to 520
    W->>T: COMMIT
    Note over R,T: reads account 2: the new version is too young,<br/>so the old one with 500 counts
    T-->>R: 600, correct
```

The most important sentence about PostgreSQL follows from this:

> [!IMPORTANT]
> Readers do not block writers, and writers do not block readers. Only two writers of the *same row* have to wait for each other.

Whether a transaction takes a new snapshot for each statement, or keeps the first one until its end, depends on its isolation level ([Module 22](../22-transactions-and-concurrency/03-isolation-levels.md)).

## Rolling back is free

What happens to the new versions if a transaction is rolled back? Nothing. Their `xmin` belongs to a transaction that was never committed, so nobody sees them. `ROLLBACK` is therefore immediate, even after a million changes. But the space remains occupied:

```sql
CREATE TEMP TABLE items (item_id int);
SELECT pg_size_pretty(pg_relation_size('items')) AS before;
BEGIN;
INSERT INTO items SELECT generate_series(1, 100000);
ROLLBACK;
SELECT count(*) AS visible, pg_size_pretty(pg_relation_size('items')) AS after_rollback FROM items;
VACUUM items;
SELECT pg_size_pretty(pg_relation_size('items')) AS after_vacuum;
```

```text
CREATE TABLE
 before
---------
 0 bytes
(1 row)

BEGIN
INSERT 0 100000
ROLLBACK
 visible | after_rollback
---------+----------------
       0 | 3544 kB
(1 row)

VACUUM
 after_vacuum
--------------
 0 bytes
(1 row)
```

No visible row, and 3.5 MB on the disk, until `VACUUM` clears up.

## What does this mean in practice?

**Old versions are waste that somebody has to remove.** A version that no transaction can see any more is called *dead*. Clearing it away is the task of [VACUUM](03-vacuum-bloat-and-wraparound.md).

**Changing a row often is expensive.** I changed each of one million rows three times, without vacuum in between:

| | Size of the table | Size of the index | Reading all rows |
|---|---|---|---|
| Before | 96 MB | 21 MB | 35 ms |
| After three times `UPDATE` | 386 MB | 47 MB | 379 ms the first time, then 84 ms |

The table contains exactly the same number of rows.

**An `UPDATE` without a change also writes a new version.** `UPDATE books SET price = price` can double the size of the table, and changes nothing. If you set a value that may already be there, as in `SET price = $1`, add `WHERE price IS DISTINCT FROM $1`.

**A small change writes the whole row again.** If a table has 80 columns, and one of them is a counter, each increment copies all 80. Move such columns into a table of their own.

**Even a `SELECT` can write.** The first reader after many changes looks up whether the transactions involved were committed, and stores the answer in the tuples (*hint bits*). If it finds dead versions in a page that is nearly full, it also clears up within this page. This is one reason why the first run in the table above was so much slower.

**`count(*)` has to look at the versions.** There is no counter for the number of rows, as each transaction can see a different number. [Module 21](../21-query-tuning/04-counting-and-reporting-queries.md) shows alternatives.

**Long transactions are harmful.** As long as the report in the example is running, no version that it could still need may be removed, in any table of the database. A transaction that someone has forgotten to close has the same effect, if it has changed something or runs with `REPEATABLE READ`. In both cases, versions that die after its beginning must remain. With the default level, a transaction that has only read holds no snapshot between two statements.

## Differences in other databases

- **Oracle** and **MySQL (InnoDB)** also have MVCC, but in a different way. The row is changed in place, and the information about the old version is kept in an *undo log*. The table does not grow, but long transactions are expensive there too, because they need old undo data. A large `ROLLBACK` takes a long time, as everything must be restored.
- **SQL Server** traditionally uses locks for reading, so that readers and writers block each other. With the setting `READ_COMMITTED_SNAPSHOT`, it uses versions as well.
- **SQLite** permits only one writer at a time. In WAL mode, readers can continue.

## Common mistakes

- **Leaving transactions open**, for example in a console, or while waiting for an external service.
- **Updates that change nothing.**
- **Counters in wide rows.**
- **Expecting a table to become smaller after `DELETE`.**
- **Using `xmin` as a time stamp or version number.** The numbers are reused at some point.

## Interview questions

<details>
<summary><strong>1. What is MVCC?</strong></summary>

A method in which several versions of a row can exist at the same time. Each transaction sees the version that suits its snapshot. Readers and writers therefore do not block each other. In PostgreSQL, the versions are in the table itself, and have to be cleared up by `VACUUM`.

</details>

<details>
<summary><strong>2. What happens during an <code>UPDATE</code> in PostgreSQL?</strong></summary>

A complete new version of the row is written, with the current transaction as `xmin`. In the old version, `xmax` is set, and a reference to the new one. Normally, all indexes receive a new entry, except with a [HOT update](04-hot-updates-and-fillfactor.md). The old version remains until no one can need it any more.

</details>

<details>
<summary><strong>3. Why are transactions that stay open for a long time a problem, even if they only read?</strong></summary>

Their snapshot determines which dead versions may be removed. All versions that died since then must remain, in all tables. This applies to a long query, and with `REPEATABLE READ` to the whole transaction. With `READ COMMITTED`, the snapshot is given up after each statement. Tables and indexes grow, and queries become slower. In addition, locks are held.

</details>

<details>
<summary><strong>4. Why is <code>SELECT count(*)</code> slow on large tables?</strong></summary>

Because visibility depends on the transaction, there is no stored number that is right for everyone. PostgreSQL has to read all rows, or an index together with the visibility map. For an approximate number, `reltuples` in `pg_class` is enough.

</details>

## Exercises

**1.** A table has 10 pages. All rows are updated twice in succession, in two transactions, without any clearing up. How large is it afterwards, roughly?

<details>
<summary>Show answer</summary>

About 30 pages: the original versions, the first update and the second. In practice, it is often fewer, as PostgreSQL can clear up single pages during the second update.

</details>

**2.** Session A starts `BEGIN; SELECT ...`, and leaves the transaction open in the default isolation level. Session B changes a row and commits. Session A reads again. What does it see?

<details>
<summary>Show answer</summary>

The new value. In the default level, `READ COMMITTED`, each statement takes a new snapshot. With `REPEATABLE READ`, session A would still see the old value.

</details>

**3.** Show with `ctid` that an `UPDATE` that sets the same value writes a new version, and that a condition prevents this.

<details>
<summary>Show answer</summary>

```sql
CREATE TEMP TABLE prices (book_id int, price numeric);
INSERT INTO prices VALUES (1, 10);
UPDATE prices SET price = 10 WHERE book_id = 1;
SELECT ctid, * FROM prices;
UPDATE prices SET price = 10 WHERE book_id = 1 AND price IS DISTINCT FROM 10;
SELECT ctid, * FROM prices;
```

```text
CREATE TABLE
INSERT 0 1
UPDATE 1
 ctid  | book_id | price
-------+---------+-------
 (0,2) |       1 |    10
(1 row)

UPDATE 0
 ctid  | book_id | price
-------+---------+-------
 (0,2) |       1 |    10
(1 row)
```

The first update moved the row to (0,2), although nothing changed. The second affected no row.

</details>

## Summary

- `UPDATE` writes a new version and ends the old one. `DELETE` only ends a version.
- `xmin` and `xmax` say which transactions created and ended a version.
- The snapshot decides which version is visible. Readers and writers do not block each other.
- `ROLLBACK` costs nothing, but leaves dead versions behind.
- Dead versions must be cleared up, and long transactions prevent this.

---

Previous: [Pages and Tuples](01-pages-and-tuples.md) | [Module 18 contents](README.md) | Next: [Vacuum, Bloat and Wraparound](03-vacuum-bloat-and-wraparound.md)
