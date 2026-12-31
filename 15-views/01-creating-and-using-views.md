# Creating and Using Views

Previous: [Backfilling Large Tables](../14-schema-migrations/04-backfilling-large-tables.md) | [Module 15 contents](README.md) | Next: [Updatable Views](02-updatable-views.md)

How much is an order worth? The answer needs a join of `orders` and `order_items`, a multiplication and a sum. The website, the invoices and three reports all need it, and each has its own copy of the query. One of them forgets the quantity. A **view** gives such a query a name and stores it in the database, once, for everyone.

**You will learn to:**

- create views and use them like tables
- explain what PostgreSQL does when you query one
- change a view, and deal with the objects that depend on it
- understand whose rights apply when a view is read
- recognise views that make queries slow

## A query with a name

```sql
BEGIN;
CREATE VIEW order_totals AS
SELECT o.order_id,
       o.customer_id,
       o.status,
       sum(oi.quantity * oi.unit_price) AS total
FROM orders AS o
JOIN order_items AS oi ON oi.order_id = o.order_id
GROUP BY o.order_id;

SELECT * FROM order_totals WHERE customer_id = 1 ORDER BY order_id;

SELECT c.first_name, sum(t.total) AS spent
FROM order_totals AS t
JOIN customers AS c ON c.customer_id = t.customer_id
WHERE t.status <> 'cancelled'
GROUP BY c.customer_id
ORDER BY spent DESC
LIMIT 3;
ROLLBACK;
```

```text
BEGIN
CREATE VIEW
 order_id | customer_id |  status   | total
----------+-------------+-----------+-------
        1 |           1 | delivered | 42.98
        3 |           1 | delivered | 25.98
       11 |           1 | shipped   | 18.00
(3 rows)

 first_name | spent
------------+--------
 Ben        | 134.48
 Asha       |  86.96
 Daniel     |  81.99
(3 rows)

ROLLBACK
```

You can filter, join and group a view like a table. The examples in this module end with `ROLLBACK`, so that the bookstore database stays as it is. In your own project, a view belongs in a [migration](../14-schema-migrations/01-versioned-migrations.md).

## What happens when a view is read

An ordinary view stores **no data**, only its definition. PostgreSQL inserts this definition into your query and then plans everything together:

![The query and the view definition become one query, which reads the tables.](images/view-expansion.svg)

*Figure 1. The view disappears before the query is planned.*

You can see this in the execution plan. The view is not mentioned anywhere, and the filter is applied directly to the table:

```sql
BEGIN;
CREATE VIEW affordable_books AS
SELECT book_id, title, price FROM books WHERE price < 20;

EXPLAIN (COSTS OFF) SELECT title FROM affordable_books WHERE book_id = 3;
ROLLBACK;
```

```text
BEGIN
CREATE VIEW
                      QUERY PLAN
-------------------------------------------------------
 Seq Scan on books
   Filter: ((price < '20'::numeric) AND (book_id = 3))
(2 rows)

ROLLBACK
```

Two consequences:

- A view always shows the **current** data.
- A view makes a query neither faster nor, normally, slower. If you want to store the result, you need a [materialised view](03-materialised-views.md).

## What views are good for

| Purpose | Example |
|---|---|
| One definition for a calculation | `order_totals`, so that nobody forgets the quantity |
| A simpler structure for reports | One view with book, category and authors in place of four joins |
| A stable interface | The table is split, but the view keeps the old form |
| Restricted access | A view without salaries for all employees |

The first is the most important. If the finance department decides that cancelled orders no longer count, you change one place.

A view is not the right tool for a query that is used only once, nor for logic that needs parameters. For the latter there are functions ([Module 16](../16-functions-procedures-and-triggers/01-sql-functions.md)).

## Changing a view

`CREATE OR REPLACE VIEW` replaces the definition, but only within limits. New columns may be added **at the end**. Existing columns must keep their name, type and position:

```sql
BEGIN;
CREATE VIEW book_list AS SELECT book_id, title FROM books;
CREATE OR REPLACE VIEW book_list AS SELECT book_id, title, price FROM books;
SAVEPOINT s;
CREATE OR REPLACE VIEW book_list AS SELECT book_id, price, title FROM books;
ROLLBACK TO s;
CREATE OR REPLACE VIEW book_list AS SELECT book_id, title FROM books;
ROLLBACK TO s;
ALTER VIEW book_list RENAME COLUMN title TO book_title;
SELECT * FROM book_list ORDER BY book_id LIMIT 1;
ROLLBACK;
```

```text
BEGIN
CREATE VIEW
CREATE VIEW
SAVEPOINT
ERROR:  cannot change name of view column "title" to "price"
HINT:  Use ALTER VIEW ... RENAME COLUMN ... to change name of view column instead.
ROLLBACK
ERROR:  cannot drop columns from view
ROLLBACK
ALTER VIEW
 book_id |     book_title     | price
---------+--------------------+-------
       1 | The Silent Harbour | 12.99
(1 row)

ROLLBACK
```

The limits protect everybody who already uses the view. For a larger change, use `DROP VIEW` and `CREATE VIEW` in one transaction. The rights granted on the view are lost in the process, and must be granted again.

### SELECT * is frozen

A view with `SELECT *` does not grow with its table. The star is replaced by the column names once, at the moment of creation:

```sql
BEGIN;
CREATE TEMP TABLE items (item_id int, name text);
INSERT INTO items VALUES (1, 'Lamp');
CREATE TEMP VIEW all_items AS SELECT * FROM items;

ALTER TABLE items ADD COLUMN colour text;
ALTER TABLE items RENAME COLUMN name TO item_name;

SELECT * FROM all_items;
SELECT pg_get_viewdef('all_items'::regclass, true);
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 1
CREATE VIEW
ALTER TABLE
ALTER TABLE
 item_id | name
---------+------
       1 | Lamp
(1 row)

    pg_get_viewdef
-----------------------
  SELECT item_id,     +
     item_name AS name+
    FROM items;
(1 row)

ROLLBACK
```

The new column `colour` is missing. The renaming, on the other hand, did no harm. Internally, the view refers to the column itself and not to its name, and it keeps its own output name. List the columns explicitly, so that nobody expects anything else.

## Dependencies

PostgreSQL knows which views use a table, and prevents changes that would break them:

```sql
BEGIN;
CREATE TEMP TABLE items (item_id int, name text, price numeric(8, 2));
CREATE TEMP VIEW price_list AS SELECT name, price FROM items;
SAVEPOINT s;
ALTER TABLE items DROP COLUMN price;
ROLLBACK TO s;
ALTER TABLE items ALTER COLUMN price TYPE numeric(12, 4);
ROLLBACK TO s;

DROP VIEW price_list;
ALTER TABLE items ALTER COLUMN price TYPE numeric(12, 4);
CREATE TEMP VIEW price_list AS SELECT name, price FROM items;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
CREATE VIEW
SAVEPOINT
ERROR:  cannot drop column price of table items because other objects depend on it
DETAIL:  view price_list depends on column price of table items
HINT:  Use DROP ... CASCADE to drop the dependent objects too.
ROLLBACK
ERROR:  cannot alter type of a column used by a view or rule
DETAIL:  rule _RETURN on view price_list depends on column "price"
ROLLBACK
DROP VIEW
ALTER TABLE
CREATE VIEW
ROLLBACK
```

The last three statements are the usual solution: remove the view, change the table and create the view again, all in one transaction. Other users see either the old state or the new one.

> [!WARNING]
> The hint recommends `DROP ... CASCADE`. This deletes all dependent views, and the views that depend on those. Always look first at what would be affected.

This query lists the views that use a table directly:

```sql
BEGIN;
CREATE VIEW affordable_books AS SELECT book_id, title FROM books WHERE price < 20;
CREATE VIEW book_reviews AS
SELECT b.title, r.rating FROM books AS b JOIN reviews AS r ON r.book_id = b.book_id;

SELECT view_schema, view_name
FROM information_schema.view_table_usage
WHERE table_name = 'books' AND view_name IN ('affordable_books', 'book_reviews')
ORDER BY view_name;
ROLLBACK;
```

```text
BEGIN
CREATE VIEW
CREATE VIEW
 view_schema |    view_name
-------------+------------------
 public      | affordable_books
 public      | book_reviews
(2 rows)

ROLLBACK
```

## Whose rights apply?

By default, a view reads its tables with the rights of its **owner**. So you can allow access to a view without allowing access to the table behind it:

```sql
BEGIN;
CREATE ROLE staff_reader;
CREATE VIEW staff_directory AS
SELECT first_name, last_name, job_title, department FROM employees;
GRANT SELECT ON staff_directory TO staff_reader;

SET LOCAL ROLE staff_reader;
SELECT count(*) AS visible FROM staff_directory;
SAVEPOINT s;
SELECT salary FROM employees;
ROLLBACK TO s;
RESET ROLE;

ALTER VIEW staff_directory SET (security_invoker = true);
SET LOCAL ROLE staff_reader;
SELECT count(*) AS visible FROM staff_directory;
ROLLBACK;
```

```text
BEGIN
CREATE ROLE
CREATE VIEW
GRANT
SET
 visible
---------
      10
(1 row)

SAVEPOINT
ERROR:  permission denied for table employees
ROLLBACK
RESET
ALTER VIEW
SET
ERROR:  permission denied for table employees
ROLLBACK
```

The role can see the directory, but not the salaries. After the change to `security_invoker = true` (from version 15), the rights of the person *asking* count, and the view no longer opens up anything.

| Setting | Rights on the tables | Suitable for |
|---|---|---|
| Default | Owner of the view | Deliberately opening a part of a table |
| `security_invoker = true` | Whoever is asking | Convenience views, and tables with row-level security |

> [!IMPORTANT]
> With the default, a view also bypasses row-level security, if that does not apply to its owner. This is a common security hole. [Module 24](../24-security/03-row-level-security.md#views) covers roles, row-level security, and the option `security_barrier`, which is necessary if a view hides *rows* from untrusted users.

## Views on views

Views can use other views. This is useful for one or two levels, and unpleasant for more:

```mermaid
flowchart LR
    O["orders"] --> T["order_totals"]
    I["order_items"] --> T
    T --> C["customer_spending"]
    U["customers"] --> C
    C --> R["monthly_report"]
    O --> R
```

`monthly_report` reads `orders` twice, once directly and once deep inside `customer_spending`. Nobody can see that from the query. PostgreSQL does not notice either, and executes the work twice.

## When views become slow

Usually, a filter on a view is as fast as the same filter in the query. PostgreSQL moves it to the tables. Sometimes, however, it must not do that. I compared two views on a table with two million rows, filtering each for one customer:

| View | Can the filter move inside? | Time |
|---|---|---|
| `SELECT customer_id, sum(amount) ... GROUP BY customer_id` | Yes, only this customer's rows are read | 1.5 ms |
| The same, plus `rank() OVER (ORDER BY sum(amount) DESC)` | No, the rank needs all customers | 125 ms |

The second view first has to calculate everything. The filter can move inside only if it does not change the result. It is blocked by:

- window functions, unless the filter concerns a column in `PARTITION BY`
- `LIMIT` and `OFFSET` in the view
- filters on an aggregate, such as `total > 100`, for which all groups have to be calculated

A second cause is **unnecessary joins**. A view that joins everything does work for columns that you do not need. PostgreSQL can leave out a join to another table only if it is a `LEFT JOIN` on a unique column, because then the join cannot change the number of rows:

```sql
BEGIN;
CREATE VIEW book_details AS
SELECT b.book_id, b.title, c.name AS category
FROM books AS b
LEFT JOIN categories AS c ON c.category_id = b.category_id;

EXPLAIN (COSTS OFF) SELECT title FROM book_details;

CREATE VIEW book_details_inner AS
SELECT b.book_id, b.title, c.name AS category
FROM books AS b
JOIN categories AS c ON c.category_id = b.category_id;

EXPLAIN (COSTS OFF) SELECT title FROM book_details_inner;
ROLLBACK;
```

```text
BEGIN
CREATE VIEW
     QUERY PLAN
---------------------
 Seq Scan on books b
(1 row)

CREATE VIEW
                  QUERY PLAN
----------------------------------------------
 Hash Join
   Hash Cond: (b.category_id = c.category_id)
   ->  Seq Scan on books b
   ->  Hash
         ->  Seq Scan on categories c
(5 rows)

ROLLBACK
```

In the first plan, `categories` is not read at all. In the second, it is, although no column from it is needed.

Finally, `ORDER BY` in a view is misleading. The order is not guaranteed once the view is joined or grouped, and may cause an unnecessary sort. Sort in the final query.

## Temporary and recursive views

`CREATE TEMP VIEW` creates a view that only your session sees, and that disappears at the end of it. It is practical for exploring data. A view that uses a temporary table automatically becomes temporary too.

A view can contain a [recursive query](../08-subqueries-ctes-and-set-operations/06-recursive-ctes.md), such as the full path of each category. This is a good use, as recursive queries are difficult to write repeatedly.

## Differences in other databases

- **MySQL** executes some views by first storing their result in a temporary table (`ALGORITHM = TEMPTABLE`), for example with `GROUP BY`. Filters then help less.
- **SQL Server** has `WITH SCHEMABINDING`, which prevents changes to the tables. Without it, a view can become invalid. **Oracle** marks views as invalid, and compiles them again when they are next used.
- **SQLite** knows ordinary and temporary views, but no `CREATE OR REPLACE VIEW`.

## Common mistakes

- **Expecting a view to make a query faster.**
- **`SELECT *` in a view.**
- **`DROP ... CASCADE` without looking.**
- **Several levels of views**, whose cost nobody can see.
- **One view for everything**, with ten joins, used for two columns.
- **Relying on the `ORDER BY` in a view.**
- **Overlooking that the owner's rights apply.**

## Interview questions

<details>
<summary><strong>1. What is a view, and does it store data?</strong></summary>

A named query stored in the database. An ordinary view stores only the definition, which is inserted into each query and planned together with it. It therefore always shows current data. Only a materialised view stores the result.

</details>

<details>
<summary><strong>2. What are the advantages and disadvantages of views?</strong></summary>

Advantages: one definition for shared logic, simpler queries, a stable interface when tables change, and controlled access. Disadvantages: hidden costs, especially with nested views, dependencies that make changes to tables more laborious, and joins that are not always necessary.

</details>

<details>
<summary><strong>3. A query on a view is slow, although it filters for a single customer. What could be the reason?</strong></summary>

The filter may not be pushed into the view, for example because of a window function or a `LIMIT`. Then the whole view is calculated first. Other reasons are unnecessary joins, nested views that read the same tables several times, or simply a missing index. The execution plan shows where the filter is applied.

</details>

<details>
<summary><strong>4. How can a view help with access control?</strong></summary>

A role is given access to the view, but not to the table. Because the view reads with the rights of its owner by default, the role sees only the columns and rows of the view. With `security_invoker`, the rights of the caller apply instead. To hide rows reliably, use `security_barrier` or row-level security.

</details>

## Exercises

**1.** Create a view `stock_overview` with the title, category name, stock, and a column `availability` (`sold out`, `low` for fewer than 15, otherwise `available`). Query all books that are not `available`.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE VIEW stock_overview AS
SELECT b.title,
       c.name AS category,
       b.stock,
       CASE
           WHEN b.stock = 0 THEN 'sold out'
           WHEN b.stock < 15 THEN 'low'
           ELSE 'available'
       END AS availability
FROM books AS b
JOIN categories AS c ON c.category_id = b.category_id;

SELECT * FROM stock_overview WHERE availability <> 'available' ORDER BY stock;
ROLLBACK;
```

```text
BEGIN
CREATE VIEW
         title         | category | stock | availability
-----------------------+----------+-------+--------------
 The Last Cartographer | Literary |     0 | sold out
 Rivers of Lagos       | History  |     9 | low
 A Winter in Kyoto     | Travel   |    12 | low
(3 rows)

ROLLBACK
```

</details>

**2.** A view `prices` contains `SELECT book_id, title, price FROM books`. You need `published_year` between `title` and `price`. What are your options?

<details>
<summary>Show answer</summary>

`CREATE OR REPLACE VIEW` can only add it at the end. This is almost always good enough, as the order of the columns should not matter to anyone. If it has to be in the middle, drop the view and create it again in one transaction, and restore its rights. Dependent views have to be recreated as well.

</details>

**3.** Test whether a filter on `department` moves into a view that calculates the rank of the salary **within each department**. Compare the plans for a filter on `department` and on `last_name`.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE VIEW salary_ranks AS
SELECT last_name, department, salary,
       rank() OVER (PARTITION BY department ORDER BY salary DESC) AS position
FROM employees;

EXPLAIN (COSTS OFF) SELECT * FROM salary_ranks WHERE department = 'Engineering';
EXPLAIN (COSTS OFF) SELECT * FROM salary_ranks WHERE last_name = 'Sato';
ROLLBACK;
```

```text
BEGIN
CREATE VIEW
                              QUERY PLAN
----------------------------------------------------------------------
 WindowAgg
   Window: w1 AS (ORDER BY employees.salary ROWS UNBOUNDED PRECEDING)
   ->  Sort
         Sort Key: employees.salary DESC
         ->  Seq Scan on employees
               Filter: (department = 'Engineering'::text)
(6 rows)

                                                  QUERY PLAN
--------------------------------------------------------------------------------------------------------------
 Subquery Scan on salary_ranks
   Filter: (salary_ranks.last_name = 'Sato'::text)
   ->  WindowAgg
         Window: w1 AS (PARTITION BY employees.department ORDER BY employees.salary ROWS UNBOUNDED PRECEDING)
         ->  Sort
               Sort Key: employees.department, employees.salary DESC
               ->  Seq Scan on employees
(7 rows)

ROLLBACK
```

For `department`, the filter is at the table (`Seq Scan`), because other departments cannot influence the rank. For `last_name`, it is applied only after the calculation, in the `Subquery Scan`. Otherwise everyone would be in first place.

</details>

## Summary

- A view is a stored query. It is merged with your query, and always shows current data.
- Use views for shared definitions, stable interfaces and controlled access.
- Columns can only be added at the end. Dependent objects protect a table from changes.
- By default, the rights of the view's owner apply.
- Look at the plan if a view is slow, and avoid deep nesting.

---

Previous: [Backfilling Large Tables](../14-schema-migrations/04-backfilling-large-tables.md) | [Module 15 contents](README.md) | Next: [Updatable Views](02-updatable-views.md)
