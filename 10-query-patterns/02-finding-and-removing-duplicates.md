# Finding and Removing Duplicates

Previous: [Top N per Group](01-top-n-per-group.md) | [Module 10 contents](README.md) | Next: [Gaps and Islands](03-gaps-and-islands.md)

Duplicates enter a database through double clicks, repeated imports, and customers who register twice. Removing them is a delicate task. You must decide what counts as "the same", which copy survives, and what happens to the rows that refer to the others. The `DELETE` at the end is the easy part.

**You will learn to:**

- find duplicates, including those that are not spelled identically
- choose which copy to keep, and combine the information of all copies
- delete the rest safely
- make sure that duplicates cannot come back

## What counts as a duplicate?

This chapter uses a small list of contacts:

```sql
\pset null '(null)'
WITH contacts (id, name, email, phone, created_on) AS (
    VALUES (1, 'Asha Rao', 'asha@example.com', NULL, date '2025-01-05'),
           (2, 'Asha Rao', 'Asha@Example.com ', '555-1001', date '2025-03-10'),
           (3, 'Ben Carter', 'ben@example.com', '555-1002', date '2025-02-01'),
           (4, 'Ben Carter', 'ben@example.com', NULL, date '2025-02-01'),
           (5, 'Chloe Martin', 'chloe@example.com', '555-1003', date '2025-02-14')
)
SELECT * FROM contacts ORDER BY id;
```

```text
Null display is "(null)".
 id |     name     |       email       |  phone   | created_on
----+--------------+-------------------+----------+------------
  1 | Asha Rao     | asha@example.com  | (null)   | 2025-01-05
  2 | Asha Rao     | Asha@Example.com  | 555-1001 | 2025-03-10
  3 | Ben Carter   | ben@example.com   | 555-1002 | 2025-02-01
  4 | Ben Carter   | ben@example.com   | (null)   | 2025-02-01
  5 | Chloe Martin | chloe@example.com | 555-1003 | 2025-02-14
(5 rows)
```

No two rows are identical, because each has its own `id`. But rows 3 and 4 have the same email address, and so do rows 1 and 2, if you ignore capital letters and the space at the end.

So first decide on a **key for comparison**: the columns that identify the real thing, in a normalised form. For email addresses, `lower(trim(email))` is a common choice. Names are a poor key, since two people can share one.

## Finding them

Group by the comparison key, and keep the groups with more than one row:

```sql
WITH contacts (id, name, email) AS (
    VALUES (1, 'Asha Rao', 'asha@example.com'), (2, 'Asha Rao', 'Asha@Example.com '),
           (3, 'Ben Carter', 'ben@example.com'), (4, 'Ben Carter', 'ben@example.com'),
           (5, 'Chloe Martin', 'chloe@example.com')
)
SELECT lower(trim(email)) AS email_key, count(*) AS copies, array_agg(id ORDER BY id) AS ids
FROM contacts
GROUP BY email_key
HAVING count(*) > 1
ORDER BY email_key;
```

```text
    email_key     | copies |  ids
------------------+--------+-------
 asha@example.com |      2 | {1,2}
 ben@example.com  |      2 | {3,4}
(2 rows)
```

Without the normalisation, only Ben would have been found.

To see the complete rows, use a window function, which keeps them:

```sql
WITH contacts (id, name, email) AS (
    VALUES (1, 'Asha Rao', 'asha@example.com'), (2, 'Asha Rao', 'Asha@Example.com '),
           (3, 'Ben Carter', 'ben@example.com'), (4, 'Ben Carter', 'ben@example.com'),
           (5, 'Chloe Martin', 'chloe@example.com')
),
counted AS (
    SELECT *, count(*) OVER (PARTITION BY lower(trim(email))) AS copies
    FROM contacts
)
SELECT id, name, email, copies
FROM counted
WHERE copies > 1
ORDER BY id;
```

```text
 id |    name    |       email       | copies
----+------------+-------------------+--------
  1 | Asha Rao   | asha@example.com  |      2
  2 | Asha Rao   | Asha@Example.com  |      2
  3 | Ben Carter | ben@example.com   |      2
  4 | Ben Carter | ben@example.com   |      2
(4 rows)
```

Always look at a sample of the rows before you go on. Duplicates by one definition may turn out to be a family that shares an email address.

> [!TIP]
> Duplicates in a *result* are something else. They usually come from a join that matches several rows ([Join Pitfalls](../07-joins/07-join-pitfalls-and-row-multiplication.md)). First check whether the table itself contains them.

## Which copy survives?

Number the copies, with the best one first. Number 1 stays. The `ORDER BY` in the window is your rule:

| Rule | `ORDER BY` |
|---|---|
| Keep the oldest | `created_on, id` |
| Keep the newest | `created_on DESC, id DESC` |
| Prefer rows with a phone number | `phone IS NULL, created_on, id` |

`phone IS NULL` is false for rows with a number, and false sorts before true. The `id` at the end makes the choice definite.

## Deleting the others

```sql
BEGIN;
CREATE TEMP TABLE contacts (id bigint PRIMARY KEY, name text, email text, phone text);
INSERT INTO contacts
VALUES (1, 'Asha Rao', 'asha@example.com', NULL), (2, 'Asha Rao', 'Asha@Example.com ', '555-1001'),
       (3, 'Ben Carter', 'ben@example.com', '555-1002'), (4, 'Ben Carter', 'ben@example.com', NULL),
       (5, 'Chloe Martin', 'chloe@example.com', '555-1003');

WITH ranked AS (
    SELECT id,
           row_number() OVER (PARTITION BY lower(trim(email)) ORDER BY phone IS NULL, id) AS n
    FROM contacts
)
DELETE FROM contacts
WHERE id IN (SELECT id FROM ranked WHERE n > 1)
RETURNING id, name, phone;

SELECT id, name, email, phone FROM contacts ORDER BY id;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 5
 id |    name    | phone
----+------------+-------
  1 | Asha Rao   |
  4 | Ben Carter |
(2 rows)

DELETE 2
 id |     name     |       email       |  phone
----+--------------+-------------------+----------
  2 | Asha Rao     | Asha@Example.com  | 555-1001
  3 | Ben Carter   | ben@example.com   | 555-1002
  5 | Chloe Martin | chloe@example.com | 555-1003
(3 rows)

ROLLBACK
```

A safe procedure for real data:

1. **Run the `SELECT` first.** Replace `DELETE` with `SELECT *`, and look at the rows that would be removed.
2. **Work in a transaction.** Check the number of deleted rows before `COMMIT`.
3. **Keep a copy** of the removed rows, for example with `DELETE ... RETURNING` into an archive table ([Common Table Expressions](../08-subqueries-ctes-and-set-operations/05-common-table-expressions.md)).

Use `row_number()` for this and never `rank()`. If two copies were equal in the order, `rank()` would give both the number 1, and both would survive.

### Tables without a key

If a table has no primary key, its rows may be identical in every column, and no condition can tell them apart. PostgreSQL has the hidden column `ctid`, the physical position of a row:

```sql
BEGIN;
CREATE TEMP TABLE readings (sensor text, value int);
INSERT INTO readings VALUES ('a', 1), ('a', 1), ('a', 1), ('b', 2);

DELETE FROM readings AS r
USING (
    SELECT ctid, row_number() OVER (PARTITION BY sensor, value) AS n
    FROM readings
) AS d
WHERE r.ctid = d.ctid AND d.n > 1;

SELECT * FROM readings ORDER BY sensor;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 4
DELETE 2
 sensor | value
--------+-------
 a      |     1
 b      |     2
(2 rows)

ROLLBACK
```

A `ctid` changes when a row is updated, so use it only within a single statement, as here. The better remedy is to give the table a primary key.

If most of a large table consists of duplicates, it is quicker to write the rows worth keeping to a new table with `SELECT DISTINCT`, and to replace the old one.

## Combining the copies

Often no single copy is complete. One has the phone number, another the correct registration date. Combine them before deleting:

```sql
WITH contacts (id, name, email, phone, created_on) AS (
    VALUES (1, 'Asha Rao', 'asha@example.com', NULL, date '2025-01-05'),
           (2, 'Asha Rao', 'Asha@Example.com ', '555-1001', date '2025-03-10'),
           (3, 'Ben Carter', 'ben@example.com', '555-1002', date '2025-02-01'),
           (4, 'Ben Carter', 'ben@example.com', NULL, date '2025-02-01')
)
SELECT min(id) AS keep_id,
       lower(trim(email)) AS email,
       min(created_on) AS created_on,
       (array_agg(phone ORDER BY created_on DESC, id DESC) FILTER (WHERE phone IS NOT NULL))[1] AS latest_phone
FROM contacts
GROUP BY lower(trim(email))
ORDER BY keep_id;
```

```text
 keep_id |      email       | created_on | latest_phone
---------+------------------+------------+--------------
       1 | asha@example.com | 2025-01-05 | 555-1001
       3 | ben@example.com  | 2025-02-01 | 555-1002
(2 rows)
```

The last expression collects the known phone numbers, newest first, and takes the first of them. Decide separately for each column which value is best: the earliest date, the latest phone number, the longest name.

## Rows that refer to a duplicate

If contact 2 is removed, what happens to its orders? The foreign key either blocks the deletion or, with `ON DELETE CASCADE`, *deletes the orders too* ([Module 11](../11-tables-and-constraints/03-foreign-keys-and-referential-actions.md#what-happens-on-deletion)). Move them to the surviving contact first:

```sql
BEGIN;
CREATE TEMP TABLE contacts (id bigint PRIMARY KEY, email text);
CREATE TEMP TABLE contact_orders (order_id bigint, contact_id bigint REFERENCES contacts);
INSERT INTO contacts VALUES (1, 'asha@example.com'), (2, 'Asha@Example.com '), (3, 'ben@example.com');
INSERT INTO contact_orders VALUES (101, 1), (102, 2), (103, 3);

CREATE TEMP TABLE merge_map AS
SELECT id AS old_id, min(id) OVER (PARTITION BY lower(trim(email))) AS keep_id
FROM contacts;

UPDATE contact_orders AS o
SET contact_id = m.keep_id
FROM merge_map AS m
WHERE m.old_id = o.contact_id AND m.old_id <> m.keep_id;

DELETE FROM contacts AS c
USING merge_map AS m
WHERE m.old_id = c.id AND m.old_id <> m.keep_id;

SELECT * FROM contact_orders ORDER BY order_id;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
CREATE TABLE
INSERT 0 3
INSERT 0 3
SELECT 3
UPDATE 1
DELETE 1
 order_id | contact_id
----------+------------
      101 |          1
      102 |          1
      103 |          3
(3 rows)

ROLLBACK
```

The table `merge_map` records which contact was merged into which. In a real clean-up, make it a permanent table and keep it. Sooner or later someone will ask what happened to contact 2.

Every table that refers to contacts needs the same `UPDATE`. In `psql`, `\d contacts` lists them under "Referenced by".

## Preventing new ones

Without a constraint, the duplicates will return. A unique index on the comparison key makes them impossible:

```sql
BEGIN;
CREATE TEMP TABLE contacts (id bigint PRIMARY KEY, email text NOT NULL);
CREATE UNIQUE INDEX contacts_email_key ON contacts (lower(trim(email)));
INSERT INTO contacts VALUES (1, 'asha@example.com');
INSERT INTO contacts VALUES (2, 'Asha@Example.com ');
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
CREATE INDEX
INSERT 0 1
ERROR:  duplicate key value violates unique constraint "contacts_email_key"
DETAIL:  Key (lower(TRIM(BOTH FROM email)))=(asha@example.com) already exists.
ROLLBACK
```

A check in the application, "does this email exist already?", is not enough. Two requests at the same moment can both find nothing and both insert. Only the database can rule that out. [Module 12](../12-modifying-data/04-upsert-with-on-conflict.md) shows how `INSERT ... ON CONFLICT` turns the error into an update.

Creating the index fails as long as duplicates exist. That makes it a good last step of the clean-up, because it proves that nothing was missed.

## Similar, but not equal

"Jon Smith" and "John Smith" cannot be found by grouping. [Module 17](../17-json-and-text-search/05-fuzzy-search-with-trigrams.md#finding-possible-duplicates) covers similarity search with trigrams. Treat its results as suggestions for a person to review, and not as a basis for automatic deletion.

## Differences in other databases

- The `row_number()` method works in every current system. **SQL Server** allows `DELETE FROM ranked WHERE n > 1` directly on the CTE.
- **MySQL** needs a join: `DELETE c FROM contacts c JOIN (...) d ON ...`.
- The counterpart of `ctid` is `ROWID` in Oracle and `rowid` in SQLite.
- A unique index on an expression is also possible in Oracle, SQLite and MySQL (8.0.13). SQL Server needs a computed column.

## Common mistakes

- **Comparing without normalising.**
- **Deleting before looking at the rows.**
- **Using `rank()`** and keeping several copies.
- **Forgetting the rows in other tables**, or losing them through `CASCADE`.
- **Cleaning up without adding a constraint.**

## Interview questions

<details>
<summary><strong>1. How do you find duplicate rows?</strong></summary>

`SELECT key, count(*) FROM t GROUP BY key HAVING count(*) > 1`, where the key consists of the columns that define sameness, normalised if necessary. To see complete rows, use `count(*) OVER (PARTITION BY key)` and filter outside.

</details>

<details>
<summary><strong>2. How do you delete duplicates and keep the newest row?</strong></summary>

Number the rows with `row_number() OVER (PARTITION BY key ORDER BY created_at DESC, id DESC)` in a CTE, and delete the ids with a number above 1. Do it in a transaction, check the rows first, move references in other tables, and then add a unique constraint.

</details>

<details>
<summary><strong>3. How do you delete duplicates from a table without a primary key?</strong></summary>

In PostgreSQL, with `ctid` in place of the id, within a single statement. Alternatively, copy the distinct rows into a new table and swap the two. Afterwards, add a key.

</details>

<details>
<summary><strong>4. Why is checking for an existing row before inserting not enough?</strong></summary>

Between the check and the insertion, another transaction can insert the same value. Both then succeed. A unique constraint is checked by the database itself, so the second transaction waits for the first, and gets an error if the first commits. The application should handle that error, or use `ON CONFLICT`.

</details>

## Exercises

**1.** Are there customers in the bookstore with the same last name, ignoring capital letters? Write the query and interpret the result.

<details>
<summary>Show answer</summary>

```sql
SELECT lower(last_name) AS last_name, count(*) AS customers
FROM customers
GROUP BY lower(last_name)
HAVING count(*) > 1;
```

```text
 last_name | customers
-----------+-----------
(0 rows)
```

There are none. Even if there were, a shared last name alone would not make them duplicates.

</details>

**2.** Which books have been ordered by the same customer in more than one order?

<details>
<summary>Show answer</summary>

```sql
SELECT o.customer_id, oi.book_id, count(*) AS times, array_agg(o.order_id ORDER BY o.order_id) AS orders
FROM orders AS o
JOIN order_items AS oi ON oi.order_id = o.order_id
WHERE o.customer_id IS NOT NULL
GROUP BY o.customer_id, oi.book_id
HAVING count(*) > 1;
```

```text
 customer_id | book_id | times | orders
-------------+---------+-------+--------
(0 rows)
```

No customer has bought the same book twice. A repeated purchase would not be a duplicate to delete, of course, but a real event.

</details>

**3.** A table `page_views (user_id, url, viewed_at)` contains some views twice, because the tracking script sent them again within a second. Describe how you would find the repeats without deleting genuine second visits.

<details>
<summary>Show answer</summary>

The comparison key must include the time. Use `lag(viewed_at) OVER (PARTITION BY user_id, url ORDER BY viewed_at)`, and treat a row as a repeat if it came less than a second or two after the previous one. For the future, let the script send a unique id with each view, and put a unique constraint on it.

</details>

## Summary

- Decide which columns make two rows "the same", and normalise them.
- Number the copies with `row_number()`, and delete all but the first.
- Combine useful values and move references before deleting.
- Finish with a unique constraint, which prevents the problem and proves the result.

---

Previous: [Top N per Group](01-top-n-per-group.md) | [Module 10 contents](README.md) | Next: [Gaps and Islands](03-gaps-and-islands.md)
