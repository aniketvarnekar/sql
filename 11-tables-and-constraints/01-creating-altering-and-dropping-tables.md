# Creating, Altering and Dropping Tables

Previous: [Traversing Hierarchies and Graphs](../10-query-patterns/06-traversing-hierarchies-and-graphs.md) | [Module 11 contents](README.md) | Next: [Primary Keys and Key Choice](02-primary-keys-and-key-choice.md)

So far you have worked with tables that somebody else designed. Now you create your own. A table definition is more than a list of columns. It states what a valid row looks like, and the database enforces that for every program that ever writes to it.

**You will learn to:**

- write a complete table definition
- choose names that cause no trouble later
- change a table that already contains data
- copy and remove tables without surprises

## Anatomy of a table

![A table definition consists of columns with their types, column constraints, defaults and table constraints.](images/table-definition.svg)

*Figure 1. A table for discount coupons.*

The examples in this module create tables inside a transaction and undo everything with `ROLLBACK`, so your sample database stays unchanged. In PostgreSQL, even `CREATE TABLE` can be rolled back.

```sql
BEGIN;
CREATE TABLE coupons (
    coupon_id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    code      text NOT NULL UNIQUE,
    book_id   bigint REFERENCES books (book_id),
    percent   integer NOT NULL DEFAULT 10,
    starts_on date NOT NULL,
    ends_on   date NOT NULL,
    CHECK (percent BETWEEN 1 AND 100),
    CHECK (ends_on >= starts_on)
);
\d coupons
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
                          Table "public.coupons"
  Column   |  Type   | Collation | Nullable |           Default
-----------+---------+-----------+----------+------------------------------
 coupon_id | bigint  |           | not null | generated always as identity
 code      | text    |           | not null |
 book_id   | bigint  |           |          |
 percent   | integer |           | not null | 10
 starts_on | date    |           | not null |
 ends_on   | date    |           | not null |
Indexes:
    "coupons_pkey" PRIMARY KEY, btree (coupon_id)
    "coupons_code_key" UNIQUE CONSTRAINT, btree (code)
Check constraints:
    "coupons_check" CHECK (ends_on >= starts_on)
    "coupons_percent_check" CHECK (percent >= 1 AND percent <= 100)
Foreign-key constraints:
    "coupons_book_id_fkey" FOREIGN KEY (book_id) REFERENCES books(book_id)

ROLLBACK
```

`\d` shows the result. Note that the constraints were given names, such as `coupons_code_key` and `coupons_percent_check`. The following chapters cover each kind of constraint. This one is about the table as a whole.

For each column, ask three questions:

1. **What type?** The narrowest one that fits every valid value ([Module 3](../03-data-types/README.md)).
2. **May it be empty?** Write `NOT NULL` unless you can say what a missing value means.
3. **Is there a sensible default?**

## Defaults

A default is used when an `INSERT` does not mention the column. It is *not* used when the statement says `NULL`:

```sql
\pset null '(null)'
BEGIN;
CREATE TEMP TABLE tickets (
    id       int,
    priority text DEFAULT 'normal',
    opened   timestamptz DEFAULT now()
);
INSERT INTO tickets (id) VALUES (1);
INSERT INTO tickets (id, priority) VALUES (2, NULL);
INSERT INTO tickets (id, priority) VALUES (3, DEFAULT);
SELECT id, priority, opened = now() AS opened_now FROM tickets ORDER BY id;
ROLLBACK;
```

```text
Null display is "(null)".
BEGIN
CREATE TABLE
INSERT 0 1
INSERT 0 1
INSERT 0 1
 id | priority | opened_now
----+----------+------------
  1 | normal   | t
  2 | (null)   | t
  3 | normal   | t
(3 rows)

ROLLBACK
```

Row 2 has an empty priority, because an explicit `NULL` wins. If that should not be possible, add `NOT NULL`. Many ORMs send every column, including `NULL` for those that were not set, and so bypass the defaults.

A default can be an expression. It is evaluated for each row that is inserted. `now()` returns the start time of the transaction.

## Names

| Recommendation | Reason |
|---|---|
| Lower case with underscores: `order_items` | PostgreSQL converts unquoted names to lower case |
| No reserved words, such as `order` or `user` | They need quotes in every query |
| One rule for singular or plural, used throughout | Nobody should have to guess |
| `customer_id` in every table that refers to a customer | Joins become obvious |
| At most 63 bytes | PostgreSQL cuts off the rest, and gives only a notice |

The first one is worth a demonstration. A name in double quotes keeps its capitals, and from then on it needs quotes *everywhere*:

```sql
BEGIN;
CREATE TABLE "OrderNotes" (note text);
SELECT * FROM OrderNotes;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
ERROR:  relation "ordernotes" does not exist
LINE 1: SELECT * FROM OrderNotes;
                      ^
ROLLBACK
```

Some tools and ORMs quote names automatically. Configure them to use snake_case before the first table is created.

## Schemas

A **schema** is a namespace inside a database. All tables of the bookstore are in the schema `public`. Larger systems separate areas, for example `sales`, `staff` and `reporting`:

```sql
BEGIN;
CREATE SCHEMA staff;
CREATE TABLE staff.shifts (shift_id int PRIMARY KEY, day date NOT NULL);
SELECT schemaname, tablename FROM pg_tables WHERE tablename IN ('shifts', 'books') ORDER BY schemaname;
SHOW search_path;
SELECT * FROM shifts;
ROLLBACK;
```

```text
BEGIN
CREATE SCHEMA
CREATE TABLE
 schemaname | tablename
------------+-----------
 public     | books
 staff      | shifts
(2 rows)

   search_path
-----------------
 "$user", public
(1 row)

ERROR:  relation "shifts" does not exist
LINE 1: SELECT * FROM shifts;
                      ^
ROLLBACK
```

If you write a name without a schema, PostgreSQL looks through the schemas in `search_path`. `staff` is not among them, so the last query fails. `staff.shifts` works.

Unlike tables in different databases, tables in different schemas can be joined in a single query. That makes them the right tool for structuring *one* application. Use separate databases for applications that have nothing to do with each other.

## Changing a table

`ALTER TABLE` changes a table that already contains data:

```sql
BEGIN;
CREATE TABLE gift_cards (card_id int PRIMARY KEY, amount text, note text);
INSERT INTO gift_cards VALUES (1, '25.00', 'birthday'), (2, '50.00', NULL);

ALTER TABLE gift_cards ADD COLUMN currency text NOT NULL DEFAULT 'EUR';
ALTER TABLE gift_cards RENAME COLUMN note TO message;
ALTER TABLE gift_cards ALTER COLUMN amount TYPE numeric(8, 2) USING amount::numeric;
ALTER TABLE gift_cards ALTER COLUMN amount SET NOT NULL;
ALTER TABLE gift_cards DROP COLUMN message;

SELECT * FROM gift_cards ORDER BY card_id;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 2
ALTER TABLE
ALTER TABLE
ALTER TABLE
ALTER TABLE
ALTER TABLE
 card_id | amount | currency
---------+--------+----------
       1 |  25.00 | EUR
       2 |  50.00 | EUR
(2 rows)

ROLLBACK
```

- A new `NOT NULL` column needs a default, because the existing rows must get a value from somewhere.
- `USING` tells PostgreSQL how to convert the old values. It is required when there is no automatic conversion.
- Each change is checked against the existing data. If it does not fit, nothing is changed.

Some changes only alter the description of the table. Others rewrite every row, which takes a long time for a large table:

| Change | Effort |
|---|---|
| Add a column without a default, or with a constant one | Immediate |
| Add a column with a varying default, such as `random()` | Rewrites the table |
| Rename a column or table | Immediate, but breaks queries that use the old name |
| Drop a column | Immediate. The space is not freed at once |
| Change the type | Usually rewrites the table. `varchar(20)` to `varchar(50)` or `text` does not |
| `SET NOT NULL` | Reads the entire table |

> [!WARNING]
> Even an "immediate" change needs a lock that briefly blocks all reading and writing. On a busy system it can have to wait for that lock, and meanwhile everybody else waits behind it. [Module 14](../14-schema-migrations/02-ddl-locks-and-safe-changes.md) shows how to change live tables safely.

## Copying a table

There are two ways, and they differ in an important point:

```sql
BEGIN;
CREATE TABLE books_copy AS SELECT * FROM books;
CREATE TABLE books_like (LIKE books INCLUDING ALL);

SELECT conrelid::regclass::text AS table_name, count(*) AS constraints
FROM pg_constraint
WHERE conrelid IN ('books'::regclass, 'books_copy'::regclass, 'books_like'::regclass)
GROUP BY conrelid
ORDER BY table_name;
ROLLBACK;
```

```text
BEGIN
SELECT 12
CREATE TABLE
 table_name | constraints
------------+-------------
 books      |           9
 books_like |           8
(2 rows)

ROLLBACK
```

- `CREATE TABLE ... AS SELECT` copies the **data**, but no constraint, default or index. That is why `books_copy` is missing from the result. It is fine for a quick analysis, and dangerous as the basis of a real table.
- `LIKE ... INCLUDING ALL` copies the **structure**, with indexes, defaults and most constraints, but no rows. Foreign keys are not copied, which explains the difference of one. (From version 18, `NOT NULL` columns count as constraints in this list, which is why there are so many.)

## Temporary and unlogged tables

| Kind | Visible to | Survives | Use for |
|---|---|---|---|
| Normal | Everyone | Everything | Real data |
| `TEMP` | Only the current session | Until the session ends | Intermediate results, imports |
| `UNLOGGED` | Everyone | A restart, but is emptied after a crash | Caches and data that can be recreated |

An unlogged table is faster to write to because its changes do not go into the write-ahead log. For the same reason, it is not copied to standby servers.

## Dropping a table

`DROP TABLE` removes the table with all its data. If something depends on it, PostgreSQL refuses:

```sql
BEGIN;
DROP TABLE authors;
ROLLBACK;
```

```text
BEGIN
ERROR:  cannot drop table authors because other objects depend on it
DETAIL:  constraint book_authors_author_id_fkey on table book_authors depends on table authors
HINT:  Use DROP ... CASCADE to drop the dependent objects too.
ROLLBACK
```

`CASCADE` removes the dependent objects as well: views disappear entirely, and other tables lose their foreign keys, but keep their rows. Read the list in the error message before you use it.

`DROP TABLE IF EXISTS` gives a notice in place of an error if there is no such table. With `CREATE TABLE IF NOT EXISTS`, be careful. If a table of that name exists, nothing happens, *even if its columns are completely different*. The statement does not make sure that the table looks as you wrote it.

## Documenting a table

Descriptions can be stored in the database, where every tool can show them:

```sql
BEGIN;
COMMENT ON COLUMN order_items.unit_price IS 'Price at the time of sale, not the current list price';
SELECT col_description('order_items'::regclass, 4) AS comment;
ROLLBACK;
```

```text
BEGIN
COMMENT
                        comment
-------------------------------------------------------
 Price at the time of sale, not the current list price
(1 row)

ROLLBACK
```

In `psql`, `\d+ order_items` displays them. Write down what the name does *not* say: the unit, the meaning of `NULL`, and who maintains the value.

## Differences in other databases

- **MySQL** and **Oracle** commit automatically before and after each DDL statement, so `CREATE TABLE` cannot be rolled back. **SQL Server** and **SQLite** can roll it back.
- **MySQL** treats a schema and a database as the same thing.
- **SQLite** has a very limited `ALTER TABLE`. Many changes require a new table and copying the data.
- **Oracle** converts unquoted names to upper case.

## Common mistakes

- **Leaving out `NOT NULL`** and thinking about it later. It is far easier to loosen a rule than to add it.
- **Using names in mixed case or reserved words.**
- **Relying on `CREATE TABLE IF NOT EXISTS`** to update a structure.
- **Using `CREATE TABLE AS` for a table that needs constraints.**
- **Running `DROP ... CASCADE`** without looking at what depends on it.
- **Changing tables by hand in production.** [Module 14](../14-schema-migrations/01-versioned-migrations.md) introduces migrations.

## Interview questions

<details>
<summary><strong>1. What is the difference between <code>DELETE</code>, <code>TRUNCATE</code> and <code>DROP</code>?</strong></summary>

`DELETE` removes rows one by one, can have a `WHERE` condition, and fires row triggers. `TRUNCATE` empties the whole table quickly and keeps its structure. `DROP` removes the table itself, with its data, indexes and constraints. In PostgreSQL, all three can be rolled back.

</details>

<details>
<summary><strong>2. When is a column's default not used?</strong></summary>

When the statement gives a value for the column, including an explicit `NULL`. The default applies only if the column is left out or the keyword `DEFAULT` is written. To rule out `NULL`, the column also needs `NOT NULL`.

</details>

<details>
<summary><strong>3. What does <code>CREATE TABLE new AS SELECT * FROM old</code> not copy?</strong></summary>

Primary key, foreign keys, unique and check constraints, `NOT NULL`, defaults, identity, indexes, triggers and privileges. It takes over only column names, types and rows. `CREATE TABLE new (LIKE old INCLUDING ALL)` copies most of the structure, but no rows and no foreign keys.

</details>

<details>
<summary><strong>4. What is a schema in PostgreSQL, and when would you use several?</strong></summary>

A namespace for tables and other objects within a database. Several schemas are useful for separating parts of an application, for giving teams different privileges, and for keeping extensions or reporting objects apart. Tables in different schemas can be joined, unlike tables in different databases.

</details>

## Exercises

**1.** Create a table `events` for author readings in the shop: an id, a title, the author (from `authors`), the start time, and the number of seats, which is 40 unless stated otherwise. Insert one event without giving the seats.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE TABLE events (
    event_id  bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    title     text NOT NULL,
    author_id integer NOT NULL REFERENCES authors (author_id),
    starts_at timestamptz NOT NULL,
    seats     integer NOT NULL DEFAULT 40 CHECK (seats > 0)
);
INSERT INTO events (title, author_id, starts_at)
VALUES ('An Evening in Kyoto', 6, '2025-09-12 18:00+00');
SELECT event_id, title, seats FROM events;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 1
 event_id |        title        | seats
----------+---------------------+-------
        1 | An Evening in Kyoto |    40
(1 row)

ROLLBACK
```

`author_id` has the type `integer`, like the column it refers to.

</details>

**2.** This statement fails for a table that contains rows. Why, and what are two ways to fix it? `ALTER TABLE customers ADD COLUMN language text NOT NULL;`

<details>
<summary>Show answer</summary>

```sql
BEGIN;
ALTER TABLE customers ADD COLUMN language text NOT NULL;
ROLLBACK;
```

```text
BEGIN
ERROR:  column "language" of relation "customers" contains null values
ROLLBACK
```

The existing rows would have no value. Either add a default (`NOT NULL DEFAULT 'en'`), or add the column without `NOT NULL`, fill it with an `UPDATE`, and then run `ALTER COLUMN language SET NOT NULL`.

</details>

**3.** A deployment script contains `CREATE TABLE IF NOT EXISTS logs (id bigint, message text, level text)`. After the update, inserting a `level` fails in production but works on a new developer machine. What happened?

<details>
<summary>Show answer</summary>

In production, a table `logs` without the column `level` already existed, and `IF NOT EXISTS` skipped the statement without comparing the structure. On the new machine, the table was created as written. Structural changes need `ALTER TABLE` in a numbered migration.

</details>

## Summary

- A definition consists of columns, types, defaults and constraints. Use `NOT NULL` unless a missing value has a meaning.
- A default applies only if no value is given.
- Use snake_case, avoid reserved words, and structure large databases with schemas.
- `ALTER TABLE` changes existing tables. Some changes are immediate, and some rewrite all rows.
- `CREATE TABLE AS` copies data without rules, and `LIKE` copies rules without data.

---

Previous: [Traversing Hierarchies and Graphs](../10-query-patterns/06-traversing-hierarchies-and-graphs.md) | [Module 11 contents](README.md) | Next: [Primary Keys and Key Choice](02-primary-keys-and-key-choice.md)
