# Upsert with ON CONFLICT

Previous: [DELETE and TRUNCATE](03-delete-and-truncate.md) | [Module 12 contents](README.md) | Next: [MERGE](05-merge.md)

"Insert the row, or update it if it already exists." This is called an **upsert**, and applications need it all the time: for counters, settings, shopping carts and imports that are repeated. Done with separate statements, it fails under load. PostgreSQL does it in one, with `INSERT ... ON CONFLICT`.

**You will learn to:**

- ignore or update rows that already exist
- use `EXCLUDED`, conditions and conflict targets
- find out whether a row was inserted or updated
- avoid the surprises of `DO NOTHING`

## Why not check first?

The obvious approach is `SELECT`, and then `INSERT` or `UPDATE`. Between the two, another session can insert the same row. One of them then gets an error for a duplicate key. The problem hardly ever appears in development, and regularly in production.

`ON CONFLICT` relies on a unique constraint or index. The database decides at the moment of insertion:

```mermaid
flowchart TD
    A["INSERT ... ON CONFLICT (key)"] --> B{"Is the key already there?"}
    B -->|no| C["Row is inserted"]
    B -->|yes| D{"Which action?"}
    D -->|DO NOTHING| E["Row is skipped"]
    D -->|DO UPDATE| F["Existing row is locked<br/>and updated"]
```

If another session is inserting the same key at that moment, the statement waits for it to finish, and then continues correctly.

## DO UPDATE

A shop wants to remember how often each book was viewed on each day:

```sql
BEGIN;
CREATE TEMP TABLE book_views (
    book_id int,
    day     date,
    views   int NOT NULL,
    PRIMARY KEY (book_id, day)
);
INSERT INTO book_views VALUES (1, '2025-08-01', 1)
ON CONFLICT (book_id, day) DO UPDATE SET views = book_views.views + EXCLUDED.views;

INSERT INTO book_views VALUES (1, '2025-08-01', 1)
ON CONFLICT (book_id, day) DO UPDATE SET views = book_views.views + EXCLUDED.views;

INSERT INTO book_views VALUES (1, '2025-08-01', 5), (2, '2025-08-01', 1)
ON CONFLICT (book_id, day) DO UPDATE SET views = book_views.views + EXCLUDED.views;

SELECT * FROM book_views ORDER BY book_id;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 1
INSERT 0 1
INSERT 0 2
 book_id |    day     | views
---------+------------+-------
       1 | 2025-08-01 |     7
       2 | 2025-08-01 |     1
(2 rows)

ROLLBACK
```

- `(book_id, day)` is the **conflict target**. There must be a unique constraint or index on precisely these columns.
- `book_views.views` is the value in the *existing* row.
- `EXCLUDED.views` is the value that you *tried to insert*. Think of `EXCLUDED` as the row that was turned away.

To replace a value rather than add to it, write `SET views = EXCLUDED.views`. Only the columns you name are changed. All others keep their value.

In a test, eight sessions ran 28,000 such upserts in four seconds, often on the same key at the same moment. There was no error, and the counters added up to exactly the number of upserts.

## DO NOTHING

If the existing row should stay as it is, skip the new one:

```sql
BEGIN;
CREATE TEMP TABLE subscribers (email text PRIMARY KEY, source text NOT NULL);
INSERT INTO subscribers VALUES ('asha@example.com', 'website');

INSERT INTO subscribers VALUES
    ('asha@example.com', 'import'),
    ('ben@example.com', 'import')
ON CONFLICT (email) DO NOTHING
RETURNING *;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 1
      email      | source
-----------------+--------
 ben@example.com | import
(1 row)

INSERT 0 1
ROLLBACK
```

`INSERT 0 1` says that only one row was added. More important is the output of `RETURNING`: it contains *only* the row that was inserted. For a skipped row, you get nothing back.

This matters for the frequent task "give me the id of this tag, and create it if necessary":

```sql
BEGIN;
CREATE TEMP TABLE tags (tag_id int GENERATED ALWAYS AS IDENTITY PRIMARY KEY, name text NOT NULL UNIQUE);
INSERT INTO tags (name) VALUES ('sql');

INSERT INTO tags (name) VALUES ('sql') ON CONFLICT (name) DO NOTHING RETURNING tag_id;

INSERT INTO tags (name) VALUES ('sql')
ON CONFLICT (name) DO UPDATE SET name = EXCLUDED.name
RETURNING tag_id;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 1
 tag_id
--------
(0 rows)

INSERT 0 0
 tag_id
--------
      1
(1 row)

INSERT 0 1
ROLLBACK
```

The first form returns nothing, because the tag exists. The second "updates" the row with the same value, just to get it into `RETURNING`. This is simple and safe. But it writes a new version of the row each time. If the tag exists in most cases, first run a `SELECT`, and use the upsert only if nothing was found.

`DO NOTHING` covers only conflicts with unique and exclusion constraints. A violated foreign key, check or `NOT NULL` is still an error.

## Which constraint?

With `DO UPDATE`, the target is required. PostgreSQL looks for an index that matches it, and reports an error if there is none:

```sql
BEGIN;
CREATE TEMP TABLE users (id int PRIMARY KEY, email text NOT NULL UNIQUE, name text);
INSERT INTO users VALUES (1, 'asha@example.com', 'Asha');
SAVEPOINT s;
INSERT INTO users VALUES (1, 'x@example.com', 'X') ON CONFLICT (name) DO UPDATE SET name = EXCLUDED.name;
ROLLBACK TO s;
INSERT INTO users VALUES (2, 'asha@example.com', 'Asha R.') ON CONFLICT (id) DO UPDATE SET name = EXCLUDED.name;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 1
SAVEPOINT
ERROR:  there is no unique or exclusion constraint matching the ON CONFLICT specification
ROLLBACK
ERROR:  duplicate key value violates unique constraint "users_email_key"
DETAIL:  Key (email)=(asha@example.com) already exists.
ROLLBACK
```

The second error is instructive. The target is `id`, and there is no conflict with id 2. But the row collides with *another* constraint, the one on `email`. `ON CONFLICT` handles only the one you name. If a table has several unique constraints, think about which of them identifies the row. (`DO NOTHING` without a target covers all of them.)

For a partial unique index, repeat its condition: `ON CONFLICT (customer_id) WHERE is_main DO UPDATE ...`. For an index on an expression, repeat the expression: `ON CONFLICT (lower(email))`.

## Updating only under a condition

`DO UPDATE` may have a `WHERE`. A typical use is messages that arrive in the wrong order, where an older value must not overwrite a newer one:

```sql
BEGIN;
CREATE TEMP TABLE sensors (sensor text PRIMARY KEY, value int, measured_at timestamp NOT NULL);
INSERT INTO sensors VALUES ('t1', 20, '2025-08-01 10:05');

INSERT INTO sensors VALUES ('t1', 18, '2025-08-01 10:01')
ON CONFLICT (sensor) DO UPDATE
SET value = EXCLUDED.value, measured_at = EXCLUDED.measured_at
WHERE sensors.measured_at < EXCLUDED.measured_at;

SELECT * FROM sensors;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 1
INSERT 0 0
 sensor | value |     measured_at
--------+-------+---------------------
 t1     |    20 | 2025-08-01 10:05:00
(1 row)

ROLLBACK
```

The late message was ignored. In the same way, `WHERE t.value IS DISTINCT FROM EXCLUDED.value` avoids updates that change nothing. As with `DO NOTHING`, `RETURNING` leaves out rows for which the condition is false.

## Inserted or updated?

From PostgreSQL 18, `RETURNING old` tells you. For an inserted row, there is no old one:

```sql
\pset null '(null)'
BEGIN;
CREATE TEMP TABLE settings (name text PRIMARY KEY, value text NOT NULL);
INSERT INTO settings VALUES ('theme', 'light');

INSERT INTO settings VALUES ('theme', 'dark'), ('language', 'en')
ON CONFLICT (name) DO UPDATE SET value = EXCLUDED.value
RETURNING name, old.value AS before, new.value AS after,
          CASE WHEN old.name IS NULL THEN 'inserted' ELSE 'updated' END AS action;
ROLLBACK;
```

```text
Null display is "(null)".
BEGIN
CREATE TABLE
INSERT 0 1
   name   | before | after |  action
----------+--------+-------+----------
 theme    | light  | dark  | updated
 language | (null) | en    | inserted
(2 rows)

INSERT 0 2
ROLLBACK
```

In older versions, you will see the trick `RETURNING (xmax = 0) AS inserted`, which relies on an internal column. It works, but is not documented.

## Limits

**A row cannot be affected twice.** If the list contains the same key twice, `DO UPDATE` fails:

```sql
BEGIN;
CREATE TEMP TABLE settings (name text PRIMARY KEY, value text NOT NULL);
INSERT INTO settings VALUES ('theme', 'light'), ('theme', 'dark')
ON CONFLICT (name) DO UPDATE SET value = EXCLUDED.value;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
ERROR:  ON CONFLICT DO UPDATE command cannot affect row a second time
HINT:  Ensure that no rows proposed for insertion within the same command have duplicate constrained values.
ROLLBACK
```

Remove duplicates from the source beforehand, with `DISTINCT ON`, and decide which one wins.

**Sequences advance on every attempt**, even if the row is only updated. A table with few rows and very many upserts can use up an `integer` identity in this way.

**It is an insert first.** The row must be complete. If you leave out a `NOT NULL` column, the statement fails even if the row exists and would only have been updated. To change existing rows only, use `UPDATE`.

## Idempotent requests

An operation is *idempotent* if running it twice has the same effect as running it once. Networks fail, so clients repeat requests, and a payment must not be charged twice for that. A unique key that the client chooses for each request solves this:

```sql
BEGIN;
CREATE TEMP TABLE charges (request_id uuid PRIMARY KEY, amount numeric NOT NULL);
INSERT INTO charges VALUES ('0198f000-0000-7000-8000-000000000001', 25)
ON CONFLICT (request_id) DO NOTHING;
INSERT INTO charges VALUES ('0198f000-0000-7000-8000-000000000001', 25)
ON CONFLICT (request_id) DO NOTHING;
SELECT count(*) AS charges, sum(amount) AS total FROM charges;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 1
INSERT 0 0
 charges | total
---------+-------
       1 |    25
(1 row)

ROLLBACK
```

`INSERT 0 0` tells the application that it has already handled this request. [Module 23](../23-application-integration/04-retries-and-idempotency.md#idempotency) builds on this.

## Differences in other databases

- **SQLite** has the same syntax.
- **MySQL** has `INSERT ... ON DUPLICATE KEY UPDATE`. It reacts to *any* unique key and does not let you choose one. `INSERT IGNORE` also turns other errors into warnings. `REPLACE` deletes the old row and inserts a new one, which triggers cascades and loses columns that were not given.
- **SQL Server** and **Oracle** have no such clause and use `MERGE`.

## Common mistakes

- **`SELECT`, then `INSERT`**, without a constraint.
- **Expecting `DO NOTHING ... RETURNING` to deliver the existing row.**
- **Naming the wrong conflict target** in a table with several unique constraints.
- **Overwriting newer data with older data.**
- **Duplicates in the list of new rows.**
- **`DO NOTHING` as a way to make errors go away.** If a duplicate is unexpected, you want to know about it.

## Interview questions

<details>
<summary><strong>1. How do you implement an upsert that is safe under concurrency?</strong></summary>

With a unique constraint and `INSERT ... ON CONFLICT (key) DO UPDATE SET ... = EXCLUDED...`. The check and the write are a single atomic step. A `SELECT` followed by `INSERT` has a gap in which another session can insert the same key.

</details>

<details>
<summary><strong>2. What is <code>EXCLUDED</code>?</strong></summary>

A special table name inside `DO UPDATE` for the row that was proposed for insertion. `EXCLUDED.price` is the new value, and `table_name.price` the existing one. Together they allow expressions such as `SET n = t.n + EXCLUDED.n`.

</details>

<details>
<summary><strong>3. Why does <code>ON CONFLICT DO NOTHING RETURNING id</code> sometimes return no row?</strong></summary>

`RETURNING` contains only rows that were inserted or updated. A skipped row is neither. Either select the existing row afterwards, or use a `DO UPDATE` that sets a column to the same value, at the price of an additional row version.

</details>

<details>
<summary><strong>4. How do you make a payment endpoint idempotent?</strong></summary>

The client sends a unique key with each logical request, and repeats it on retries. The server stores it in a table with a unique constraint, in the same transaction as the payment. If the insert finds the key already there, the server returns the stored result and does not charge again.

</details>

## Exercises

**1.** Write a statement that puts two copies of book 7 into a cart, or increases the quantity if the book is already there. The table is `cart (customer_id, book_id, quantity)`.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE TEMP TABLE cart (customer_id int, book_id int, quantity int NOT NULL, PRIMARY KEY (customer_id, book_id));
INSERT INTO cart VALUES (1, 7, 1);
INSERT INTO cart VALUES (1, 7, 2)
ON CONFLICT (customer_id, book_id) DO UPDATE SET quantity = cart.quantity + EXCLUDED.quantity
RETURNING *;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 1
 customer_id | book_id | quantity
-------------+---------+----------
           1 |       7 |        3
(1 row)

INSERT 0 1
ROLLBACK
```

</details>

**2.** A customer may review each book only once. If the customer writes another review, it should replace the rating and the comment. Use the table `reviews`, for customer 1 and book 1.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
INSERT INTO reviews (book_id, customer_id, rating, comment, created_on)
VALUES (1, 1, 3, 'Less exciting the second time', '2025-08-01')
ON CONFLICT (book_id, customer_id) DO UPDATE
SET rating = EXCLUDED.rating, comment = EXCLUDED.comment, created_on = EXCLUDED.created_on
RETURNING old.rating AS old_rating, new.rating AS new_rating, new.comment;
ROLLBACK;
```

```text
BEGIN
 old_rating | new_rating |            comment
------------+------------+-------------------------------
          5 |          3 | Less exciting the second time
(1 row)

INSERT 0 1
ROLLBACK
```

The constraint `UNIQUE (book_id, customer_id)` makes this possible.

</details>

**3.** A list from a partner contains some email addresses more than once. Insert each address with the newest name.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE TEMP TABLE partners (email text PRIMARY KEY, name text);
INSERT INTO partners VALUES ('a@example.com', 'Old name');
WITH list (email, name, changed_on) AS (
    VALUES ('a@example.com', 'First', date '2025-01-01'),
           ('a@example.com', 'Second', '2025-03-01'),
           ('b@example.com', 'Bo', '2025-02-01')
)
INSERT INTO partners (email, name)
SELECT DISTINCT ON (email) email, name
FROM list
ORDER BY email, changed_on DESC
ON CONFLICT (email) DO UPDATE SET name = EXCLUDED.name
RETURNING *;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 1
     email     |  name
---------------+--------
 a@example.com | Second
 b@example.com | Bo
(2 rows)

INSERT 0 2
ROLLBACK
```

Without `DISTINCT ON`, the statement would fail, because `a@example.com` would be affected twice.

</details>

## Summary

- `ON CONFLICT` needs a unique constraint, and is safe with simultaneous sessions.
- `DO UPDATE` changes the existing row. `EXCLUDED` is the row you tried to insert.
- `DO NOTHING` skips it, and `RETURNING` then shows nothing.
- Only the named constraint is handled, and each row at most once per statement.
- With a unique request key, repeated requests do no harm.

---

Previous: [DELETE and TRUNCATE](03-delete-and-truncate.md) | [Module 12 contents](README.md) | Next: [MERGE](05-merge.md)
