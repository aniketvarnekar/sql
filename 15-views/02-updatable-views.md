# Updatable Views

Previous: [Creating and Using Views](01-creating-and-using-views.md) | [Module 15 contents](README.md) | Next: [Materialised Views](03-materialised-views.md)

Can you write to a view? It has no data of its own, so an `UPDATE` must be translated into a change to the table behind it. For simple views, PostgreSQL does this by itself. This is what makes it possible to [rename a table](../14-schema-migrations/03-expand-and-contract.md#renaming-a-table) while old programs keep running. For other views, you have to say what a change means.

**You will learn to:**

- recognise which views can be written to
- prevent rows from disappearing from a view with `WITH CHECK OPTION`
- make a more complex view writable with a trigger
- decide when writing through a view is a good idea

## Simple views can be written to

```sql
BEGIN;
CREATE VIEW london_customers AS
SELECT customer_id, first_name, last_name, email, city, joined_on
FROM customers
WHERE city = 'London';

UPDATE london_customers SET first_name = 'Benjamin' WHERE customer_id = 2;
INSERT INTO london_customers (customer_id, first_name, last_name, email, city, joined_on)
VALUES (50, 'Ivy', 'Stone', 'ivy@example.com', 'London', '2025-08-01');
DELETE FROM london_customers WHERE customer_id = 50;

UPDATE london_customers SET first_name = 'Asha' WHERE customer_id = 1;

SELECT customer_id, first_name, city FROM customers WHERE customer_id IN (1, 2) ORDER BY customer_id;
ROLLBACK;
```

```text
BEGIN
CREATE VIEW
UPDATE 1
INSERT 0 1
DELETE 1
UPDATE 0
 customer_id | first_name |  city
-------------+------------+--------
           1 | Asha       | Mumbai
           2 | Benjamin   | London
(2 rows)

ROLLBACK
```

The changes arrived in the table `customers`. The last `UPDATE` changed nothing. Customer 1 lives in Mumbai, and does not exist as far as this view is concerned. The condition of the view is added to each `UPDATE` and `DELETE`.

## When is a view updatable?

PostgreSQL must be able to assign each row of the view to exactly **one** row of **one** table:

```mermaid
flowchart TD
    A["View"] --> B{"Exactly one table<br/>or updatable view in FROM?"}
    B -->|no| N["Not automatically updatable"]
    B -->|yes| C{"Grouping, DISTINCT, LIMIT,<br/>UNION, WITH, aggregate or<br/>window function?"}
    C -->|yes| N
    C -->|no| Y["Updatable"]
    N --> T["INSTEAD OF trigger possible"]
```

In full, the view must not contain `DISTINCT`, `GROUP BY`, `HAVING`, `LIMIT`, `OFFSET`, `WITH`, `UNION`, `INTERSECT` or `EXCEPT` at the top level, nor aggregates, window functions or set-returning functions in its columns.

Calculated columns are allowed, but cannot themselves be written to:

```sql
BEGIN;
CREATE VIEW book_prices AS
SELECT book_id, title, price, round(price * 1.2, 2) AS price_with_tax FROM books;

UPDATE book_prices SET price = 15.00 WHERE book_id = 1;
SELECT * FROM book_prices WHERE book_id = 1;
SAVEPOINT s;
UPDATE book_prices SET price_with_tax = 20.00 WHERE book_id = 1;
ROLLBACK TO s;

CREATE VIEW books_per_category AS
SELECT category_id, count(*) AS books FROM books GROUP BY category_id;
SAVEPOINT s;
DELETE FROM books_per_category WHERE category_id = 4;
ROLLBACK;
```

```text
BEGIN
CREATE VIEW
UPDATE 1
 book_id |       title        | price | price_with_tax
---------+--------------------+-------+----------------
       1 | The Silent Harbour | 15.00 |          18.00
(1 row)

SAVEPOINT
ERROR:  cannot update column "price_with_tax" of view "book_prices"
DETAIL:  View columns that are not columns of their base relation are not updatable.
ROLLBACK
CREATE VIEW
SAVEPOINT
ERROR:  cannot delete from view "books_per_category"
DETAIL:  Views containing GROUP BY are not automatically updatable.
HINT:  To enable deleting from the view, provide an INSTEAD OF DELETE trigger or an unconditional ON DELETE DO INSTEAD rule.
ROLLBACK
```

The errors are understandable. How should PostgreSQL know which new price leads to 20.00 after rounding? And does "delete a category from the count" mean deleting its books?

You can ask the database which views and columns can be written to:

```sql
BEGIN;
CREATE VIEW book_prices AS
SELECT book_id, title, price, round(price * 1.2, 2) AS price_with_tax FROM books;

SELECT column_name, is_updatable
FROM information_schema.columns
WHERE table_name = 'book_prices'
ORDER BY ordinal_position;
ROLLBACK;
```

```text
BEGIN
CREATE VIEW
  column_name   | is_updatable
----------------+--------------
 book_id        | YES
 title          | YES
 price          | YES
 price_with_tax | NO
(4 rows)

ROLLBACK
```

### Columns that the view does not show

On `INSERT`, columns that are missing from the view receive their default, or `NULL`. If a missing column is required and has no default, the insert fails:

```sql
BEGIN;
CREATE VIEW contacts AS SELECT customer_id, first_name, last_name, email FROM customers;
INSERT INTO contacts VALUES (50, 'Ivy', 'Stone', 'ivy@example.com');
ROLLBACK;
```

```text
BEGIN
CREATE VIEW
ERROR:  null value in column "joined_on" of relation "customers" violates not-null constraint
DETAIL:  Failing row contains (50, Ivy, Stone, ivy@example.com, null, null).
ROLLBACK
```

The view hides the column `joined_on`, but not the rule. A view can also have defaults of its own, with `ALTER VIEW ... ALTER COLUMN ... SET DEFAULT`. These take priority over the defaults of the table.

`RETURNING`, `ON CONFLICT` and, from version 17, `MERGE` also work with updatable views.

## WITH CHECK OPTION

Something odd is possible with the view of London customers. You can insert a customer from Paris, who is then nowhere to be seen:

![Without a check option, rows can leave the view. With it, such changes are refused.](images/view-window.svg)

*Figure 1. The view is a window. Without a check, you can put rows outside it.*

`WITH CHECK OPTION` demands that each row is still visible in the view after the change:

```sql
BEGIN;
CREATE VIEW london_unchecked AS
SELECT customer_id, first_name, city FROM customers WHERE city = 'London';
UPDATE london_unchecked SET city = 'Paris' WHERE customer_id = 2;
SELECT count(*) AS still_visible FROM london_unchecked WHERE customer_id = 2;

CREATE VIEW london_checked AS
SELECT customer_id, first_name, city FROM customers WHERE city = 'London'
WITH CHECK OPTION;
SAVEPOINT s;
UPDATE london_checked SET city = 'Paris' WHERE customer_id = 7;
ROLLBACK TO s;
UPDATE london_checked SET first_name = 'Gracie' WHERE customer_id = 7;
ROLLBACK;
```

```text
BEGIN
CREATE VIEW
UPDATE 1
 still_visible
---------------
             0
(1 row)

CREATE VIEW
SAVEPOINT
ERROR:  new row violates check option for view "london_checked"
DETAIL:  Failing row contains (7, Grace, Miller, grace.miller@example.com, Paris, 2025-04-01).
ROLLBACK
UPDATE 1
ROLLBACK
```

> [!TIP]
> If a view has a `WHERE` and is meant for writing, add `WITH CHECK OPTION`. The exceptions are rare, for example a view of open tasks in which a task is marked as done and is supposed to disappear.

If a view is based on another view, there are two variants:

| Variant | Checks |
|---|---|
| `WITH CASCADED CHECK OPTION` (default) | The conditions of this view and of all views below it |
| `WITH LOCAL CHECK OPTION` | The condition of this view, and those of views below it only if they have a check option of their own |

Stay with the default. Exercise 2 shows the difference.

## INSTEAD OF triggers

For a view with a join, *you* define what a change means. An `INSTEAD OF` trigger runs in place of the change. In this example, the category can be changed by its name:

```sql
BEGIN;
CREATE VIEW book_catalogue AS
SELECT b.book_id, b.title, c.name AS category
FROM books AS b
JOIN categories AS c ON c.category_id = b.category_id;

CREATE FUNCTION update_book_catalogue() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
    new_category_id int;
BEGIN
    SELECT category_id INTO new_category_id FROM categories WHERE name = NEW.category;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'unknown category: %', NEW.category;
    END IF;

    UPDATE books
    SET title = NEW.title, category_id = new_category_id
    WHERE book_id = OLD.book_id;
    RETURN NEW;
END;
$$;

CREATE TRIGGER update_book_catalogue
INSTEAD OF UPDATE ON book_catalogue
FOR EACH ROW EXECUTE FUNCTION update_book_catalogue();

UPDATE book_catalogue SET category = 'Literary' WHERE book_id = 1;
SELECT book_id, title, category_id FROM books WHERE book_id = 1;
UPDATE book_catalogue SET category = 'Gardening' WHERE book_id = 1;
ROLLBACK;
```

```text
BEGIN
CREATE VIEW
CREATE FUNCTION
CREATE TRIGGER
UPDATE 1
 book_id |       title        | category_id
---------+--------------------+-------------
       1 | The Silent Harbour |           4
(1 row)

ERROR:  unknown category: Gardening
CONTEXT:  PL/pgSQL function update_book_catalogue() line 7 at RAISE
ROLLBACK
```

The function looks up the id for the name, and changes the table. `INSERT` and `DELETE` would need further triggers. Module 16 explains [triggers](../16-functions-procedures-and-triggers/04-triggers.md) and [PL/pgSQL](../16-functions-procedures-and-triggers/02-plpgsql-fundamentals.md) in detail.

An `INSTEAD OF` trigger works row by row. An `UPDATE` of 10,000 rows calls the function 10,000 times. In addition, someone who reads `UPDATE book_catalogue` does not expect a program to run behind it. A function with a clear name, such as `move_book(book_id, category)`, is often more honest.

## When is writing through a view sensible?

| Situation | Recommendation |
|---|---|
| A table was renamed or a column moved, and old programs still use the old name | Yes, for the [transition](../14-schema-migrations/03-expand-and-contract.md) |
| A role may change only certain columns | Possible. `GRANT UPDATE (column)` is simpler ([Module 24](../24-security/02-privileges-and-least-privilege.md#privileges-on-columns)) |
| Each tenant should see only their own rows | Better with row-level security ([Module 24](../24-security/03-row-level-security.md)) |
| Convenience, because the view has pleasant names | Rather write to the table |
| Reports with joins and sums | No, read only |

If a view is meant only for reading, make sure that nobody writes to it by mistake. Grant only `SELECT` on it.

## Differences in other databases

- **MySQL** also allows changes to views with joins, provided that they concern only one table. It has `WITH CHECK OPTION`, but no `INSTEAD OF` triggers.
- **SQL Server** and **Oracle** have both, and also allow changes to one of the tables in a join under certain conditions.
- **SQLite**: views are never updatable without an `INSTEAD OF` trigger.

## Common mistakes

- **A writable view with `WHERE`, but without `WITH CHECK OPTION`.**
- **Assuming that an `UPDATE` reaches all rows of the table.** It reaches only those that the view shows.
- **`INSTEAD OF` triggers for everything**, which hide business logic where nobody looks for it.
- **Forgetting that a view is writable** when granting rights with `GRANT ALL`.
- **Hiding a required column**, and then inserting through the view.

## Interview questions

<details>
<summary><strong>1. When can you run an <code>UPDATE</code> on a view?</strong></summary>

If each row of the view corresponds to exactly one row of a single table: one table in `FROM`, without grouping, `DISTINCT`, set operations, `LIMIT`, aggregates or window functions. Calculated columns can be present, but not written to. Other views need an `INSTEAD OF` trigger.

</details>

<details>
<summary><strong>2. What does <code>WITH CHECK OPTION</code> do?</strong></summary>

It refuses inserts and updates through the view whose result would no longer be visible in the view. Without it, a row can disappear from the view, or never appear in it. By default, the conditions of the underlying views are checked too (`CASCADED`).

</details>

<details>
<summary><strong>3. What is an <code>INSTEAD OF</code> trigger?</strong></summary>

A trigger on a view that is executed in place of the insert, update or delete, for each row. It makes views with joins or calculations writable, by defining which tables are changed. The disadvantages are hidden logic and lower speed for many rows.

</details>

<details>
<summary><strong>4. An application inserts a row through a view, receives a success message, but cannot find the row. Why?</strong></summary>

The row does not meet the condition of the view. It is in the table, but the view does not show it. `WITH CHECK OPTION` would have reported an error.

</details>

## Exercises

**1.** Which of these views are automatically updatable? (a) `SELECT DISTINCT city FROM customers`, (b) `SELECT customer_id, upper(email) AS email FROM customers`, (c) `SELECT * FROM books ORDER BY price`, (d) `SELECT title, rank() OVER (ORDER BY price) FROM books`. Check your answer with `information_schema.views`.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE VIEW check_a AS SELECT DISTINCT city FROM customers;
CREATE VIEW check_b AS SELECT customer_id, upper(email) AS email FROM customers;
CREATE VIEW check_c AS SELECT * FROM books ORDER BY price;
CREATE VIEW check_d AS SELECT title, rank() OVER (ORDER BY price) FROM books;
SELECT table_name, is_updatable
FROM information_schema.views
WHERE table_name LIKE 'check\__'
ORDER BY table_name;
ROLLBACK;
```

```text
BEGIN
CREATE VIEW
CREATE VIEW
CREATE VIEW
CREATE VIEW
 table_name | is_updatable
------------+--------------
 check_a    | NO
 check_b    | YES
 check_c    | YES
 check_d    | NO
(4 rows)

ROLLBACK
```

In (b), only `customer_id` can be written to. `ORDER BY` in (c) does no harm, as it does not combine rows.

</details>

**2.** Create a view `small` with `WHERE n < 100` on a temporary table, and based on it a view `positive_small` with `WHERE n > 0`. Insert 500 through the upper view, first with `LOCAL` and then with `CASCADED`.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE TEMP TABLE numbers (n int);
CREATE TEMP VIEW small AS SELECT n FROM numbers WHERE n < 100;

CREATE TEMP VIEW positive_small AS SELECT n FROM small WHERE n > 0 WITH LOCAL CHECK OPTION;
INSERT INTO positive_small VALUES (500);
SELECT (SELECT count(*) FROM numbers) AS in_table, (SELECT count(*) FROM positive_small) AS in_view;

CREATE OR REPLACE TEMP VIEW positive_small AS SELECT n FROM small WHERE n > 0 WITH CASCADED CHECK OPTION;
INSERT INTO positive_small VALUES (500);
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
CREATE VIEW
CREATE VIEW
INSERT 0 1
 in_table | in_view
----------+---------
        1 |       0
(1 row)

CREATE VIEW
ERROR:  new row violates check option for view "small"
DETAIL:  Failing row contains (500).
ROLLBACK
```

With `LOCAL`, only `n > 0` was checked. The row was accepted, but is not visible. With `CASCADED`, the condition of the lower view applies too.

</details>

**3.** A view of open orders: `SELECT order_id, status FROM orders WHERE status = 'pending' WITH CHECK OPTION`. An employee wants to set an order to `shipped` through this view. What happens, and what would you change?

<details>
<summary>Show answer</summary>

The update fails, as the row would no longer be visible afterwards. Here, leaving the view is exactly what is intended. Omit the check option, or, better, change the status in the table or with a function that also checks whether the change of status is allowed.

</details>

## Summary

- A view on a single table without grouping can be written to directly.
- `UPDATE` and `DELETE` reach only rows that the view shows.
- `WITH CHECK OPTION` prevents rows from leaving the view.
- `INSTEAD OF` triggers make other views writable, but hide logic.
- Writing through views is mainly useful for transitions. Otherwise, write to the table.

---

Previous: [Creating and Using Views](01-creating-and-using-views.md) | [Module 15 contents](README.md) | Next: [Materialised Views](03-materialised-views.md)
