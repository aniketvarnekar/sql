# Common Table Expressions

Previous: [UNION, INTERSECT and EXCEPT](04-union-intersect-and-except.md) | [Module 8 contents](README.md) | Next: [Recursive CTEs](06-recursive-ctes.md)

Nested subqueries are read from the inside out, and beyond two levels few people can follow them. A **common table expression**, or **CTE**, gives a subquery a name and puts it at the top. The query then reads like a series of steps. Think of it as extracting well-named functions from a long block of code.

**You will learn to:**

- break a long query into named steps
- test each step, even with data of your own
- understand when a CTE is calculated separately, and what that means for speed
- change data in one step and use the result in the next

## Naming a step

In [chapter 1](01-scalar-subqueries-and-derived-tables.md), "orders above the average order value" required the order totals twice. With a CTE, they are defined once:

```sql
WITH order_totals AS (
    SELECT order_id, sum(quantity * unit_price) AS total
    FROM order_items
    GROUP BY order_id
)
SELECT order_id, total
FROM order_totals
WHERE total > (SELECT avg(total) FROM order_totals)
ORDER BY total DESC;
```

```text
 order_id | total
----------+-------
        6 | 92.48
       14 | 81.99
       10 | 76.50
        9 | 62.00
       12 | 52.75
(5 rows)
```

`WITH name AS (query)` defines the CTE. After that, it can be used like a table, any number of times, until the end of the statement. It is not stored anywhere, and the next statement does not know it.

## Building a pipeline

Several CTEs are separated by commas, and each can use the ones before it. "Compare each customer's spending with the average, leaving out cancelled orders":

```mermaid
flowchart LR
    A["orders and<br/>order_items"] --> B["customer_totals<br/>one row per customer"]
    B --> C["overall<br/>one row"]
    B --> D["Result"]
    C --> D
```

```sql
WITH customer_totals AS (
    SELECT o.customer_id, sum(oi.quantity * oi.unit_price) AS spent
    FROM orders AS o
    JOIN order_items AS oi ON oi.order_id = o.order_id
    WHERE o.status <> 'cancelled'
      AND o.customer_id IS NOT NULL
    GROUP BY o.customer_id
),
overall AS (
    SELECT avg(spent) AS average
    FROM customer_totals
)
SELECT c.first_name,
       t.spent,
       round(t.spent - overall.average, 2) AS difference
FROM customer_totals AS t
JOIN customers AS c ON c.customer_id = t.customer_id
CROSS JOIN overall
ORDER BY t.spent DESC
LIMIT 4;
```

```text
 first_name | spent  | difference
------------+--------+------------
 Ben        | 134.48 |      64.87
 Asha       |  86.96 |      17.35
 Daniel     |  81.99 |      12.38
 Grace      |  76.50 |       6.89
(4 rows)
```

The word `WITH` is written only once. A good CTE does one thing, and its name says what *one row* stands for or what the step achieves: `customer_totals`, `active_books`, `ranked`. Names such as `t1` and `temp2` waste the advantage.

### Testing a step

To see what a step produces, change the last part of the query to `SELECT * FROM customer_totals`, and leave the rest as it is. Check the number of rows at each step, as you did with [joins](../07-joins/04-multi-table-joins.md).

### Testing with your own data

A CTE hides a real table of the same name. You can use that to test a query against a few rows you made up, without touching the database:

```sql
WITH order_items (order_id, quantity, unit_price) AS (
    VALUES (1, 2, 10.00), (1, 1, 5.00), (2, 1, 100.00)
)
SELECT order_id, sum(quantity * unit_price) AS total
FROM order_items
GROUP BY order_id
ORDER BY order_id;
```

```text
 order_id | total
----------+--------
        1 |  25.00
        2 | 100.00
(2 rows)
```

The names in parentheses after the CTE's name are its column names. For the same reason, never give a CTE the name of a real table by accident.

## Is a CTE calculated separately?

There are two ways to execute a CTE:

- **Inlined:** it is merged into the main query, as if you had written a derived table.
- **Materialised:** it is calculated once, and the result is kept until the statement ends.

PostgreSQL inlines a CTE that is used **once**, and materialises one that is used **more than once**. Here it is used once:

```sql
EXPLAIN (COSTS OFF)
WITH b AS (
    SELECT book_id, title, price FROM books
)
SELECT title FROM b WHERE book_id = 7 AND price > 5;
```

```text
                      QUERY PLAN
------------------------------------------------------
 Seq Scan on books
   Filter: ((price > '5'::numeric) AND (book_id = 7))
(2 rows)
```

The conditions reached the table itself, as if there were no CTE. You can ask for the other behaviour:

```sql
EXPLAIN (COSTS OFF)
WITH b AS MATERIALIZED (
    SELECT book_id, title, price FROM books
)
SELECT title FROM b WHERE book_id = 7 AND price > 5;
```

```text
                      QUERY PLAN
------------------------------------------------------
 CTE Scan on b
   Filter: ((price > '5'::numeric) AND (book_id = 7))
   CTE b
     ->  Seq Scan on books
(4 rows)
```

Now all books are read into the CTE, and filtered afterwards (`CTE Scan`). For a large table, this can turn a query of one millisecond into one of several seconds, because no index can be used for the filter.

| Write | When |
|---|---|
| Nothing | Nearly always |
| `AS NOT MATERIALIZED` | The CTE is used several times, and each use filters it to a few rows |
| `AS MATERIALIZED` | The CTE is expensive and must be calculated only once, or you need to keep the planner from merging it |

CTEs that change data, are recursive, or call volatile functions such as `random()` are never inlined.

> [!NOTE]
> Before version 12, PostgreSQL always materialised CTEs. Older articles therefore warn that "CTEs are slow" or recommend them as an "optimisation fence". For current versions, that advice is out of date.

## Changing data in a CTE

`INSERT`, `UPDATE` and `DELETE` can stand in a CTE. With `RETURNING`, they pass the affected rows to the next step. This moves reviews with a low rating to an archive in a single statement:

```sql
BEGIN;
CREATE TEMP TABLE archived_reviews (LIKE reviews);

WITH moved AS (
    DELETE FROM reviews
    WHERE rating <= 2
    RETURNING *
)
INSERT INTO archived_reviews
SELECT * FROM moved;

SELECT count(*) AS archived FROM archived_reviews;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 1
 archived
----------
        1
(1 row)

ROLLBACK
```

Because it is one statement, either both parts happen or neither does, and no row can slip in between the copy and the deletion. The transaction with `ROLLBACK` is there only so that the sample data stays unchanged. [Module 12](../12-modifying-data/README.md) covers these statements properly.

There is one rule to remember. **All parts of the statement see the data as it was at the start:**

```sql
BEGIN;
WITH updated AS (
    UPDATE books SET price = price + 1
    WHERE book_id = 1
    RETURNING book_id, price
)
SELECT u.price AS returned, b.price AS seen_in_table
FROM updated AS u
JOIN books AS b ON b.book_id = u.book_id;
ROLLBACK;
```

```text
BEGIN
 returned | seen_in_table
----------+---------------
    13.99 |         12.99
(1 row)

ROLLBACK
```

The main query still sees the old price in `books`. New values are available only through `RETURNING`.

## CTE, derived table, view or temporary table?

| Tool | Lives for | Good for |
|---|---|---|
| Derived table | One place in one query | A small step, used once |
| CTE | One statement | Several steps, or one step used several times |
| Temporary table | The session | Large intermediate results used by several statements. Can have indexes and statistics |
| View | Permanently | Logic shared by many queries ([Module 15](../15-views/01-creating-and-using-views.md)) |

If a query needs ten CTEs, consider whether some of them should be views, or whether the query tries to answer several questions at once.

## Differences in other databases

- CTEs work in all major systems: MySQL from 8.0, SQLite from 3.8.3.
- **SQL Server** always inlines CTEs, so one that is used twice is calculated twice. The statement before `WITH` must end with a semicolon.
- `MATERIALIZED` is also understood by SQLite. Other systems use hints or decide by themselves.
- Changing data inside a CTE is a PostgreSQL extension. In SQL Server, `OUTPUT` serves a similar purpose.

## Common mistakes

- **Expecting a CTE to exist in the next statement.**
- **Writing `WITH` before every CTE**, or leaving a comma after the last.
- **Adding `MATERIALIZED` because an old article said so.**
- **Reading a table after changing it in the same statement**, and expecting the new values.
- **Splitting a simple query into many steps.** A CTE that only renames a table helps nobody.

## Interview questions

<details>
<summary><strong>1. What is a CTE, and why use one?</strong></summary>

A named subquery defined with `WITH`, valid for one statement. It makes long queries readable from top to bottom, allows a result to be used several times, and makes recursion possible. In PostgreSQL it can also contain data-changing statements with `RETURNING`.

</details>

<details>
<summary><strong>2. Does a CTE improve performance?</strong></summary>

Not by itself. Since PostgreSQL 12, a CTE that is used once is inlined and performs like a derived table. One that is used several times is calculated once and kept, which helps if it is expensive, and hurts if each use needs only a few rows, because filters are not passed into it. `MATERIALIZED` and `NOT MATERIALIZED` override the choice.

</details>

<details>
<summary><strong>3. What is the difference between a CTE and a temporary table?</strong></summary>

A CTE exists for one statement, and has no indexes or statistics of its own. A temporary table exists for the session, is written to storage, can be indexed and analysed, and can be used by many statements. For a large intermediate result used repeatedly, a temporary table is often faster.

</details>

<details>
<summary><strong>4. How can you move rows from one table to another in a single statement?</strong></summary>

`WITH moved AS (DELETE FROM a WHERE ... RETURNING *) INSERT INTO b SELECT * FROM moved`. It is atomic, and exactly the deleted rows are inserted.

</details>

## Exercises

**1.** Rewrite this with a CTE: the number of orders and the average order value per month, for orders that were not cancelled.

<details>
<summary>Show answer</summary>

```sql
WITH order_values AS (
    SELECT o.order_id,
           to_char(o.ordered_at AT TIME ZONE 'UTC', 'YYYY-MM') AS month,
           sum(oi.quantity * oi.unit_price) AS value
    FROM orders AS o
    JOIN order_items AS oi ON oi.order_id = o.order_id
    WHERE o.status <> 'cancelled'
    GROUP BY o.order_id
)
SELECT month, count(*) AS orders, round(avg(value), 2) AS average_value
FROM order_values
GROUP BY month
ORDER BY month;
```

```text
  month  | orders | average_value
---------+--------+---------------
 2025-03 |      3 |         36.99
 2025-04 |      1 |         34.75
 2025-05 |      3 |         47.32
 2025-06 |      2 |         69.25
 2025-07 |      4 |         40.68
(5 rows)
```

</details>

**2.** Use two CTEs, `sold` and `paid`, with one row per order each, to list the orders whose successful payments do not cover their value. Leave out cancelled orders.

<details>
<summary>Show answer</summary>

```sql
WITH sold AS (
    SELECT order_id, sum(quantity * unit_price) AS total
    FROM order_items
    GROUP BY order_id
),
paid AS (
    SELECT order_id, sum(amount) AS total
    FROM payments
    WHERE status = 'paid'
    GROUP BY order_id
)
SELECT o.order_id, sold.total AS value, coalesce(paid.total, 0) AS paid
FROM orders AS o
JOIN sold ON sold.order_id = o.order_id
LEFT JOIN paid ON paid.order_id = o.order_id
WHERE o.status <> 'cancelled'
  AND sold.total > coalesce(paid.total, 0)
ORDER BY o.order_id;
```

```text
 order_id | value | paid
----------+-------+------
       13 |  9.99 |    0
       14 | 81.99 |    0
(2 rows)
```

Each CTE has one row per order, so the joins cannot multiply anything.

</details>

**3.** A CTE reads a table of 50 million events and is used twice, each time with a filter on a different `user_id`. The query is slow, although `user_id` is indexed. Why, and what would you change?

<details>
<summary>Show answer</summary>

Because it is used twice, the CTE is materialised: all 50 million rows are read and kept, and then filtered without an index. With `AS NOT MATERIALIZED`, it is merged into both places, and each filter can use the index.

</details>

## Summary

- `WITH` names a step, and later steps can build on it.
- Name each CTE after what its rows represent, and test the steps one by one.
- A CTE used once is inlined. One used several times is calculated once and kept.
- Data-changing CTEs with `RETURNING` do several things atomically, but every part sees the data as it was at the start.

---

Previous: [UNION, INTERSECT and EXCEPT](04-union-intersect-and-except.md) | [Module 8 contents](README.md) | Next: [Recursive CTEs](06-recursive-ctes.md)
