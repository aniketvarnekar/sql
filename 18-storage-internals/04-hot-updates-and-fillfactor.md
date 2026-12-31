# HOT Updates and Fillfactor

Previous: [Vacuum, Bloat and Wraparound](03-vacuum-bloat-and-wraparound.md) | [Module 18 contents](README.md) | Next: [TOAST and Large Values](05-toast-and-large-values.md)

An `UPDATE` writes a new row version in a new place. Does every index on the table then need a new entry, even if the indexed columns have not changed at all? In principle, yes. For a table with ten indexes, changing one status would mean eleven writes. PostgreSQL avoids this work with a trick called the **HOT update**. You can do a lot to ensure that it works.

**You will learn to:**

- name the two conditions for a HOT update
- leave room for updates with `fillfactor`
- measure how many updates are HOT
- weigh the cost of an additional index correctly

## The problem and the trick

An index entry refers to the address of a row version. If the new version is in another place, the index needs a second entry, even if the value is the same:

![An ordinary update adds an entry to every index. A HOT update leaves the index alone.](images/hot-update.svg)

*Figure 1. In a HOT update, the way to the new version leads through the old one.*

HOT stands for *heap-only tuple*: a version that exists only in the table, and to which no index refers directly. Two conditions must be met:

1. **No indexed column has changed.** This includes columns in expressions and in the `WHERE` of partial indexes. Only BRIN indexes do not count (from version 16).
2. **The new version fits into the same page.**

The advantages are considerable:

- No index has to be changed. This saves writes, and prevents bloat in the indexes.
- Dead versions can be removed completely when someone reads or changes a page that is nearly full, without waiting for `VACUUM`. This is called *pruning*.

## Observing it

`pg_stat_xact_user_tables` counts the changes in the current transaction:

```sql
BEGIN;
CREATE TEMP TABLE orders_demo (order_id int PRIMARY KEY, status text, note text) WITH (fillfactor = 50);
INSERT INTO orders_demo SELECT n, 'pending', repeat('x', 100) FROM generate_series(1, 1000) AS n;

UPDATE orders_demo SET status = 'shipped';
SELECT n_tup_upd AS updates, n_tup_hot_upd AS hot FROM pg_stat_xact_user_tables WHERE relname = 'orders_demo';

CREATE INDEX ON orders_demo (status);
UPDATE orders_demo SET status = 'delivered';
SELECT n_tup_upd AS updates, n_tup_hot_upd AS hot FROM pg_stat_xact_user_tables WHERE relname = 'orders_demo';
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 1000
UPDATE 1000
 updates | hot
---------+------
    1000 | 1000
(1 row)

CREATE INDEX
UPDATE 1000
 updates | hot
---------+------
    2000 | 1000
(1 row)

ROLLBACK
```

The first 1,000 updates were all HOT. After the index on `status` was created, not one of the next 1,000 was.

## Leaving room: fillfactor

By default, `INSERT` fills a table's pages completely. The first update of a row then finds no room in its page, and the new version has to go elsewhere. With `fillfactor`, you leave some free:

```text
CREATE TABLE orders (...) WITH (fillfactor = 85);
ALTER TABLE orders SET (fillfactor = 85);     -- only for pages filled from now on
```

`INSERT` then fills each page only to 85%. The remaining 15% are reserved for updates.

I tested this with 300,000 rows, of which I updated 30% in three rounds:

| | HOT updates | Table afterwards | Primary key index | Last round |
|---|---|---|---|---|
| `fillfactor` 100, column not indexed | 66% | 45 MB | 6.4 MB | 39 ms |
| `fillfactor` 85, column not indexed | 100% | 48 MB | 6.4 MB | 39 ms |
| `fillfactor` 85, column **indexed** | 0% | 48 MB | 8.7 MB | 169 ms |

Two results:

- Even with full pages, two thirds were HOT. In the first round, it was not a single one, as every page was full. But the rows that moved away left room behind, and in the second and third rounds, nearly all updates were HOT. A table that is changed evenly often finds its balance without any setting.
- The index on the changed column was far more important than the fill factor. The third variant took four times as long.

The difference is also visible in the [write-ahead log](06-write-ahead-log-and-checkpoints.md). Updating all 100,000 rows of another table wrote 8 MB of log with HOT updates, and 26 MB without.

### Recommendations

| Table | `fillfactor` |
|---|---|
| Only `INSERT`, such as logs and events | 100 (default) |
| Occasional updates | 100 |
| Each row is updated several times, and the column is not indexed | 80 to 90 |
| Constant updates of a few rows, such as counters and sessions | 50 to 70 |

A low value makes the table larger, and slows down every full scan. Change it only if the statistics show a low share of HOT updates.

> [!NOTE]
> Indexes have a `fillfactor` of their own, 90 by default for B-trees. It concerns new index entries, and has nothing to do with HOT.

## Measuring in operation

```text
SELECT relname, n_tup_upd AS updates,
       round(100.0 * n_tup_hot_upd / nullif(n_tup_upd, 0), 1) AS hot_percent,
       n_tup_newpage_upd AS moved_to_other_page
FROM pg_stat_user_tables
WHERE n_tup_upd > 10000
ORDER BY n_tup_upd DESC;
```

| Finding | Meaning |
|---|---|
| Over 90% HOT | Everything is fine |
| Low, and `n_tup_newpage_upd` is high | No room in the page: lower `fillfactor`, or let vacuum run more often |
| Low, and `n_tup_newpage_upd` is low | An indexed column is being changed: check the indexes |

```mermaid
flowchart TD
    A["Frequent UPDATE on a table"] --> B{"Is an indexed<br/>column changed?"}
    B -->|yes| C{"Is the index<br/>really needed?"}
    C -->|no| D["Drop it"]
    C -->|yes| E["Change it less often,<br/>or move it elsewhere"]
    B -->|no| F{"Share of HOT<br/>updates low?"}
    F -->|yes| G["Lower fillfactor"]
    F -->|no| H["Nothing to do"]
```

## The true price of an index

Many people think of an index only in terms of its size, and the cost of inserting. An index on a column that is changed often has a further price: it makes **every** update of this column an ordinary one, and so affects all other indexes of the table as well.

Typical cases are `updated_at`, `last_seen_at`, `status`, and counters such as `view_count`. Before you index such a column, ask:

- Does a query really filter or sort by it?
- Is a **partial index** sufficient? `CREATE INDEX ... ON jobs (created_at) WHERE status = 'pending'` contains few rows. But note that changes to `status` still prevent HOT, because the column is part of the condition.
- Can the column be moved to a table of its own with a one-to-one relationship?

A trigger that sets `updated_at` does no harm as long as `updated_at` is not indexed.

## Differences in other databases

HOT is specific to PostgreSQL, because of the way it stores versions. In **MySQL (InnoDB)**, secondary indexes refer to the primary key and not to an address. An update therefore changes only the indexes whose columns have changed. **SQL Server** and **Oracle** also change rows in place where possible. They too have a setting for free space: `FILLFACTOR` and `PCTFREE`.

## Common mistakes

- **An index on every column**, "just in case".
- **Indexing `updated_at` without a query that needs it.**
- **Setting a low `fillfactor` for all tables.**
- **Expecting `ALTER TABLE ... SET (fillfactor)` to change existing pages.** Only new ones, or a `VACUUM FULL`, use the value.
- **An ORM that writes all columns with each change.** This does no harm to HOT if the values are the same, but writes more.

## Interview questions

<details>
<summary><strong>1. What is a HOT update?</strong></summary>

An update in which the new row version is stored in the same page, and no index needs a new entry. The index still refers to the old version, which leads to the new one. The conditions are that no indexed column is changed, and that there is room in the page.

</details>

<details>
<summary><strong>2. When does a lower <code>fillfactor</code> make sense?</strong></summary>

For tables whose rows are updated often in columns that are not indexed, when the statistics show many updates that move to another page. The free space increases the share of HOT updates. The disadvantage is a larger table. For tables that are only appended to, it makes no sense.

</details>

<details>
<summary><strong>3. Why can an additional index slow down updates that do not concern its column?</strong></summary>

If an update is not HOT, because the page is full or another indexed column changes, *all* indexes receive a new entry, including the additional one. In addition, each index has to be cleaned by vacuum.

</details>

<details>
<summary><strong>4. A table <code>sessions</code> has an index on <code>last_seen_at</code>, which is changed with each request. What do you suggest?</strong></summary>

Check whether the index is used. If it serves only to clean up old sessions, that job can read the whole table. Otherwise, write `last_seen_at` less often, for example only if it is more than a minute old. Without the index and with a lower `fillfactor`, nearly all updates become HOT.

</details>

## Exercises

**1.** Which of these updates can be HOT? The table `books` has a primary key on `book_id`, and an index on `category_id`. (a) `SET price = 10`, (b) `SET category_id = 5`, (c) `SET stock = stock - 1, price = 12`, (d) `SET category_id = category_id`

<details>
<summary>Show answer</summary>

(a) and (c), if there is room in the page. (b) cannot, if the value really changes. (d) can, because PostgreSQL compares the values, and not the columns named in the statement.

</details>

**2.** Check the answer to (d) with a temporary table.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE TEMP TABLE demo (id int PRIMARY KEY, category_id int) WITH (fillfactor = 50);
CREATE INDEX ON demo (category_id);
INSERT INTO demo SELECT n, n % 10 FROM generate_series(1, 100) AS n;
UPDATE demo SET category_id = category_id;
SELECT n_tup_upd AS updates, n_tup_hot_upd AS hot FROM pg_stat_xact_user_tables WHERE relname = 'demo';
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
CREATE INDEX
INSERT 0 100
UPDATE 100
 updates | hot
---------+-----
     100 | 100
(1 row)

ROLLBACK
```

All of them were HOT.

</details>

**3.** How does the address change with a HOT update, and how with an ordinary one? Compare `ctid` for a row in a full table with 100 and with 50 as the `fillfactor`.

<details>
<summary>Show answer</summary>

```sql
CREATE TEMP TABLE full_pages (id int PRIMARY KEY, n int) WITH (fillfactor = 100);
CREATE TEMP TABLE half_pages (id int PRIMARY KEY, n int) WITH (fillfactor = 50);
INSERT INTO full_pages SELECT i, 0 FROM generate_series(1, 1000) AS i;
INSERT INTO half_pages SELECT i, 0 FROM generate_series(1, 1000) AS i;
UPDATE full_pages SET n = 1 WHERE id = 1;
UPDATE half_pages SET n = 1 WHERE id = 1;
SELECT (SELECT ctid FROM full_pages WHERE id = 1) AS full_pages,
       (SELECT ctid FROM half_pages WHERE id = 1) AS half_pages;
```

```text
CREATE TABLE
CREATE TABLE
INSERT 0 1000
INSERT 0 1000
UPDATE 1
UPDATE 1
 full_pages | half_pages
------------+------------
 (4,97)     | (0,114)
(1 row)
```

In the full table, the row had to move to the last page. In the half-filled one, it stayed in page 0.

</details>

## Summary

- A HOT update stays in the same page, and changes no index.
- It requires that no indexed column changes, and that the page has room.
- `fillfactor` reserves this room, for tables with many updates.
- An index on a frequently changed column makes all updates of this column expensive.
- Measure the share with `n_tup_hot_upd` before you change anything.

---

Previous: [Vacuum, Bloat and Wraparound](03-vacuum-bloat-and-wraparound.md) | [Module 18 contents](README.md) | Next: [TOAST and Large Values](05-toast-and-large-values.md)
