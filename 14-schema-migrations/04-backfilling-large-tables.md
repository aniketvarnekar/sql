# Backfilling Large Tables

Previous: [Expand and Contract](03-expand-and-contract.md) | [Module 14 contents](README.md) | Next: [Creating and Using Views](../15-views/01-creating-and-using-views.md)

The new column exists. Now it needs a value in 50 million old rows. A single `UPDATE` would do it. But anyone else who wants to change one of these rows would have to wait until it has finished. This chapter shows how to change very many rows in small portions, so that nobody notices, and so that the job can be stopped and continued at any time.

**You will learn to:**

- explain what a very large `UPDATE` does to a running system
- divide the work into batches by primary key
- write a job that can be interrupted
- check the result and complete the change

## What is wrong with one UPDATE?

I filled a column in a table with one million rows, once in a single statement and once in 200 batches of 5,000. At the same time, other sessions kept changing single random rows, like the users of a shop:

| | One `UPDATE` | 200 batches |
|---|---|---|
| Total duration | 2.7 s | 2.8 s |
| Slowest change by another user | 2,549 ms | 37 ms |
| Changes that took more than 100 ms | 462 | 0 |
| Size of the table before and after | 57 MB, 138 MB | 57 MB, 86 MB |

The total duration is the same. For the users, the difference is enormous, and it grows with the table. With 50 million rows, the first variant would have blocked them for minutes.

The reasons:

- **Locks are held until the end of the transaction.** A row changed in the first second remains locked until the last row has been changed.
- **Every update creates a new version of the row.** The space of the old versions can be reused only after the transaction has ended. In a single transaction, the table therefore has to hold every row twice. In the measurement, it grew to more than double its size, partly because the new rows are wider. Between batches, `VACUUM` can make room.
- **After an error, everything starts again.** If the connection breaks after 40 minutes, all of the work is lost.
- **Standby servers** receive a flood of changes, and fall behind.

## Batches by primary key

Divide the rows by ranges of the primary key. Each batch is a transaction of its own:

```sql
CREATE TEMP TABLE accounts (account_id int PRIMARY KEY, email text NOT NULL, email_key text);
INSERT INTO accounts (account_id, email)
SELECT n, 'User' || n || '@Example.com' FROM generate_series(1, 25000) AS n WHERE n % 10 <> 0;

DO $$
DECLARE
    batch_size constant int := 10000;
    last_id    int := 0;
    max_id     int := (SELECT max(account_id) FROM accounts);
    changed    int;
BEGIN
    WHILE last_id < max_id LOOP
        UPDATE accounts
        SET email_key = lower(email)
        WHERE account_id > last_id
          AND account_id <= last_id + batch_size
          AND email_key IS NULL;
        GET DIAGNOSTICS changed = ROW_COUNT;
        RAISE NOTICE 'ids % to %: % rows', last_id + 1, last_id + batch_size, changed;
        COMMIT;
        last_id := last_id + batch_size;
    END LOOP;
END;
$$;

SELECT count(*) AS total, count(email_key) AS filled FROM accounts;
```

```text
CREATE TABLE
INSERT 0 22500
NOTICE:  ids 1 to 10000: 9000 rows
NOTICE:  ids 10001 to 20000: 9000 rows
NOTICE:  ids 20001 to 30000: 4500 rows
DO
 total | filled
-------+--------
 22500 |  22500
(1 row)
```

`COMMIT` inside a `DO` block ends the current transaction and begins a new one. This works only if the block is not itself running inside a transaction ([Module 16](../16-functions-procedures-and-triggers/03-stored-procedures.md#when-commit-is-not-allowed)).

Some details matter:

- **Ranges by key, not `OFFSET`.** `LIMIT 10000 OFFSET 400000` reads the 400,000 rows again each time, and becomes slower and slower. The range uses the primary key index, and every batch is equally fast.
- **`email_key IS NULL`** makes the job repeatable. Rows that are already done are skipped, and newer values are not overwritten.
- **Gaps in the ids** do no harm. Some batches simply contain fewer rows. If the gaps are very large, or if the key is a UUID, use the variant below.

### When ids are not consecutive

Read the next portion in key order, and remember where it ended:

```sql
BEGIN;
CREATE TEMP TABLE documents (doc_id uuid PRIMARY KEY, title text NOT NULL, slug text);
INSERT INTO documents (doc_id, title)
SELECT md5(n::text)::uuid, 'Document ' || n FROM generate_series(1, 2500) AS n;

WITH batch AS (
    SELECT doc_id
    FROM documents
    WHERE doc_id > '00000000-0000-0000-0000-000000000000'
    ORDER BY doc_id
    LIMIT 1000
),
changed AS (
    UPDATE documents AS d
    SET slug = replace(lower(d.title), ' ', '-')
    FROM batch AS b
    WHERE d.doc_id = b.doc_id AND d.slug IS NULL
    RETURNING d.doc_id
)
SELECT (SELECT count(*) FROM changed) AS changed,
       (SELECT doc_id FROM batch ORDER BY doc_id DESC LIMIT 1) AS continue_after;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 2500
 changed |            continue_after
---------+--------------------------------------
    1000 | 67c6a1e7-ce56-d3d6-fa74-8ab6d9af3fd7
(1 row)

ROLLBACK
```

The program passes the value `continue_after` to the next call, in place of the zeros, until `continue_after` is `NULL`.

## A job outside the database

For large tables, a small program is better than a `DO` block. It can pause, observe the load, and write a log:

```mermaid
flowchart TD
    A["Read progress"] --> B["Change one batch"]
    B --> C["Save progress,<br/>in the same transaction"]
    C --> D["COMMIT"]
    D --> E{"Rows left?"}
    E -->|no| F["Check the result"]
    E -->|yes| G{"Standby far behind,<br/>or high load?"}
    G -->|yes| H["Wait longer"]
    G -->|no| I["Short pause"]
    H --> B
    I --> B
```

The progress belongs in a table, updated in the same transaction as the batch. After a crash, the job then continues exactly where it stopped:

```sql
BEGIN;
CREATE TEMP TABLE backfill_progress (job text PRIMARY KEY, last_id bigint NOT NULL, updated_at timestamptz NOT NULL DEFAULT now());
CREATE TEMP TABLE items (item_id int PRIMARY KEY, price numeric, price_cents bigint);
INSERT INTO items SELECT n, n / 100.0 FROM generate_series(1, 100) AS n;
INSERT INTO backfill_progress (job, last_id) VALUES ('items.price_cents', 0);

WITH range AS (
    UPDATE backfill_progress
    SET last_id = last_id + 40, updated_at = now()
    WHERE job = 'items.price_cents'
    RETURNING old.last_id AS from_id, new.last_id AS to_id
)
UPDATE items AS i
SET price_cents = round(i.price * 100)
FROM range AS r
WHERE i.item_id > r.from_id AND i.item_id <= r.to_id;

SELECT p.last_id, count(i.price_cents) AS filled
FROM backfill_progress AS p
CROSS JOIN items AS i
GROUP BY p.last_id;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
CREATE TABLE
INSERT 0 100
INSERT 0 1
UPDATE 40
 last_id | filled
---------+--------
      40 |     40
(1 row)

ROLLBACK
```

## How large should a batch be?

There is no universal number. Aim for a **duration**: each batch should take between 50 and 500 milliseconds. Begin with 1,000 rows, measure, and adjust. The size depends on the width of the rows, the number of indexes, and the disks.

| Batch too small | Batch too large |
|---|---|
| Many commits, takes longer in total | Others wait for locked rows |
| | Standby falls behind |

Pause briefly between the batches, for example for as long as the batch took. A backfill is not urgent. If it runs overnight or for three days, that is perfectly all right.

## Interaction with users

**Who waits for whom?** If a user has just locked a row, the batch waits for it. In the meantime it holds the locks for the rows already changed, and others wait for those. Set a `lock_timeout` for the job, too, and repeat a failed batch. Alternatively, skip locked rows and pick them up in a second pass:

```text
SELECT account_id FROM accounts
WHERE email_key IS NULL AND account_id > $1
ORDER BY account_id
LIMIT 1000
FOR UPDATE SKIP LOCKED;
```

**Deadlocks** can occur if a batch and another transaction change the same rows in a different order. The larger the batch, the more likely this is. PostgreSQL then cancels one of the two. The job should simply repeat the batch ([Module 22](../22-transactions-and-concurrency/07-deadlocks.md)).

**Triggers** fire for each updated row. If each one sends an email or writes an audit entry, consider this beforehand.

**`updated_at`**: should a technical backfill change it? Usually not. If a trigger sets it, search engines and exports that react to it will process every row again.

## Deleting in batches

The same rules apply to large deletions, such as removing old log entries. `DELETE` has no `LIMIT` in PostgreSQL, so a subquery selects the portion:

```sql
CREATE TEMP TABLE log_entries (entry_id int PRIMARY KEY, created_on date NOT NULL);
INSERT INTO log_entries
SELECT n, date '2025-01-01' + n / 100 FROM generate_series(1, 9000) AS n;

DO $$
DECLARE
    deleted int;
BEGIN
    LOOP
        DELETE FROM log_entries
        WHERE entry_id IN (
            SELECT entry_id
            FROM log_entries
            WHERE created_on < date '2025-03-01'
            ORDER BY entry_id
            LIMIT 2000
        );
        GET DIAGNOSTICS deleted = ROW_COUNT;
        EXIT WHEN deleted = 0;
        RAISE NOTICE '% rows deleted', deleted;
        COMMIT;
    END LOOP;
END;
$$;

SELECT count(*) AS remaining, min(created_on) AS oldest FROM log_entries;
```

```text
CREATE TABLE
INSERT 0 9000
NOTICE:  2000 rows deleted
NOTICE:  2000 rows deleted
NOTICE:  1899 rows deleted
DO
 remaining |   oldest
-----------+------------
      3101 | 2025-03-01
(1 row)
```

Here no progress needs to be stored, since deleted rows cannot be found again. The condition needs a suitable index, or each batch searches the table from the beginning. Foreign keys that refer to the table need an index as well. Otherwise, every deleted row causes a search through the whole referencing table.

> [!TIP]
> If you regularly delete by date, partition the table by month. Dropping a whole partition takes a moment and leaves nothing for `VACUUM` to clean up ([Module 21](../21-query-tuning/05-table-partitioning.md)).

## Vacuum and size

Each batch leaves old row versions behind. `autovacuum` removes them, if it keeps up. For a very large backfill, run `VACUUM accounts` yourself every now and then, as I did in the measurement after every 20 batches. This limits the growth of the table, because later batches use the space again.

Afterwards, run `ANALYZE`, so that the planner knows the new values.

If the new column is to have an index, create it **after** the backfill. During the backfill, each new entry would have to be added to it as well, and every update would become more expensive.

## Finishing

The job reports that it is ready. Before you rely on it:

```sql
WITH accounts (account_id, email, email_key) AS (
    VALUES (1, 'A@example.com', 'a@example.com'), (2, 'B@example.com', NULL), (3, 'C@example.com', 'c@example')
)
SELECT count(*) AS total,
       count(*) FILTER (WHERE email_key IS NULL) AS missing,
       count(*) FILTER (WHERE email_key <> lower(email)) AS wrong
FROM accounts;
```

```text
 total | missing | wrong
-------+---------+-------
     3 |       1 |     1
(1 row)
```

If both numbers are zero, make sure it stays that way: `NOT NULL` with `NOT VALID` and `VALIDATE` ([DDL Locks and Safe Changes](02-ddl-locks-and-safe-changes.md#constraints-in-two-steps)). Then delete the progress table and the job.

## Alternatives

| Alternative | If |
|---|---|
| No backfill: `coalesce(email_key, lower(email))` when reading | Old rows are rarely read |
| Fill on the next change of the row | Nearly all rows change soon anyway |
| Virtual generated column | The value can be calculated from the row |
| Create a new table and swap | Most rows change, and there is a maintenance window or a mechanism for the changes made in the meantime |
| Rewrite with `ALTER TABLE ... TYPE` | The table is small, or a pause is acceptable |

Ask first whether the value has to be stored at all. The fastest backfill is the one that you do not need.

## Differences in other databases

- **MySQL**: the same method applies. Tools such as `pt-archiver` work in batches.
- **SQL Server**: `UPDATE TOP (n)` in a loop is common. Large transactions additionally fill the log file.
- **Oracle**: the package `DBMS_PARALLEL_EXECUTE` divides a table into portions.

## Common mistakes

- **One big `UPDATE`** in the migration.
- **`OFFSET`** for the batches.
- **No condition that makes the job repeatable.**
- **All batches in one transaction**, because the program does not commit in between.
- **No pause and no view of the load.**
- **Building the index first.**
- **Not checking the result.**

## Interview questions

<details>
<summary><strong>1. How do you update 100 million rows in a running system?</strong></summary>

In batches of a few thousand rows by primary key range, each in its own transaction, with short pauses. The job stores its progress, can be repeated, and pays attention to replication lag, vacuum and load. New rows are filled by the application or a trigger beforehand. At the end, I check the result and add the constraint.

</details>

<details>
<summary><strong>2. Why is one large transaction a problem?</strong></summary>

Its row locks are held until the end, so other changes to those rows wait. Old row versions cannot be cleaned up as long as it runs, not even in other tables. The table grows, standby servers fall behind, and after an error all the work is lost.

</details>

<details>
<summary><strong>3. Why not use <code>LIMIT</code> and <code>OFFSET</code> for the batches?</strong></summary>

`OFFSET` reads and discards all previous rows, so that each batch takes longer than the one before. In addition, rows can shift when the data changes, and be skipped or processed twice. Conditions on the primary key avoid both.

</details>

<details>
<summary><strong>4. What makes a backfill repeatable?</strong></summary>

A condition such as `new_column IS NULL`, which skips finished rows, and the storage of the progress in the same transaction as the changes. The job can then be stopped at any time and started again without doing anything twice or leaving anything out.

</details>

## Exercises

**1.** How long does a backfill of 80 million rows take with 5,000 rows per batch, 200 ms per batch and a pause of the same length?

<details>
<summary>Show answer</summary>

```sql
SELECT 80000000 / 5000 AS batches,
       make_interval(secs => 80000000 / 5000 * 0.4) AS duration;
```

```text
 batches | duration
---------+----------
   16000 | 01:46:40
(1 row)
```

Less than two hours. That is a reason to be generous with the pauses.

</details>

**2.** Write the loop for the table below so that `total` is filled in batches of 100 ids. Report the number of batches at the end.

<details>
<summary>Show answer</summary>

```sql
CREATE TEMP TABLE lines (line_id int PRIMARY KEY, quantity int, price numeric, total numeric);
INSERT INTO lines SELECT n, n % 5 + 1, 2.50 FROM generate_series(1, 450) AS n;

DO $$
DECLARE
    from_id int := 0;
    batches int := 0;
BEGIN
    WHILE from_id < (SELECT max(line_id) FROM lines) LOOP
        UPDATE lines
        SET total = quantity * price
        WHERE line_id > from_id AND line_id <= from_id + 100 AND total IS NULL;
        COMMIT;
        from_id := from_id + 100;
        batches := batches + 1;
    END LOOP;
    RAISE NOTICE '% batches', batches;
END;
$$;
SELECT count(*) FILTER (WHERE total IS NULL) AS missing, sum(total) FROM lines;
```

```text
CREATE TABLE
INSERT 0 450
NOTICE:  5 batches
DO
 missing |   sum
---------+---------
       0 | 3375.00
(1 row)
```

In this case, a virtual generated column would be the better solution, as `total` depends only on the row itself.

</details>

**3.** While a backfill is running, the application inserts new rows without a value in the new column. The job processes ids up to the maximum that it read at the start. What goes wrong, and how do you prevent it?

<details>
<summary>Show answer</summary>

Rows created after the start have higher ids and remain empty. The order of [expand and contract](03-expand-and-contract.md) prevents this: first make sure that all writers fill in the column, or a trigger does it, and only then start the backfill. The final check would reveal the error.

</details>

## Summary

- A single large `UPDATE` blocks other changes to the same rows until it has finished. Batches take about as long, and nobody notices them.
- Divide by primary key, commit after each batch, and pause.
- Make the job repeatable, and store its progress in the same transaction.
- Check at the end, then add the constraint and the index.

---

Previous: [Expand and Contract](03-expand-and-contract.md) | [Module 14 contents](README.md) | Next: [Creating and Using Views](../15-views/01-creating-and-using-views.md)
