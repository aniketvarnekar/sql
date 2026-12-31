# Scalar Subqueries and Derived Tables

Previous: [Join Pitfalls and Row Multiplication](../07-joins/07-join-pitfalls-and-row-multiplication.md) | [Module 8 contents](README.md) | Next: [Correlated Subqueries](02-correlated-subqueries.md)

Some questions need an answer before they can be asked. "Which books cost more than average?" needs the average first. A **subquery** is a query inside another one that supplies such an answer. You have already used several in earlier modules. This chapter sets out the rules: where a subquery may stand, how many rows and columns it may return, and what happens when it returns nothing.

**You will learn to:**

- use a query as a single value, or as a table
- predict what happens when a subquery finds no row, or too many
- aggregate a result that is already aggregated
- judge whether a subquery costs extra time

## Where subqueries can stand

![A subquery in SELECT returns one value, in FROM a table, and in WHERE a value or a list.](images/subquery-places.svg)

*Figure 1. The place decides what the subquery may return.*

A subquery is always written in parentheses, with no semicolon inside. What matters is the *shape* of its result:

| Shape | Name | Where it fits |
|---|---|---|
| One row, one column | Scalar subquery | Anywhere a value is allowed |
| One column, any number of rows | List | After `IN`, `ANY` or `ALL` ([chapter 3](03-exists-in-any-and-all.md)) |
| Any rows and columns | Derived table | In `FROM` |

## Scalar subqueries

Which books cost more than the average?

```sql
SELECT title, price
FROM books
WHERE price > (SELECT avg(price) FROM books)
ORDER BY price DESC;
```

```text
            title            | price
-----------------------------+-------
 Designing Small Systems     | 42.00
 Data Structures Illustrated | 38.00
 Queries in Practice         | 34.50
 The Quiet Algorithm         | 29.00
(4 rows)
```

`WHERE price > avg(price)` would be an error, because `WHERE` is evaluated before there are any groups. The subquery is a separate query with its own `FROM`, so it is allowed.

A scalar subquery is also useful in the `SELECT` list, to show a value next to a total:

```sql
SELECT title,
       stock,
       round(100.0 * stock / (SELECT sum(stock) FROM books), 1) AS percent_of_stock
FROM books
ORDER BY stock DESC
LIMIT 3;
```

```text
        title         | stock | percent_of_stock
----------------------+-------+------------------
 The Quiet Algorithm  |    50 |             18.1
 The Silent Harbour   |    40 |             14.5
 Collected Folk Tales |    35 |             12.7
(3 rows)
```

### When it returns no row

A scalar subquery that finds nothing gives `NULL`. There is no error:

```sql
\pset null '(null)'
SELECT (SELECT price FROM books WHERE book_id = 99) AS missing_price;
```

```text
Null display is "(null)".
 missing_price
---------------
        (null)
(1 row)
```

In a comparison, that `NULL` makes the condition unknown, and the outer query returns nothing:

```sql
SELECT title
FROM books
WHERE price > (SELECT price FROM books WHERE title = 'The Silent Harbor');
```

```text
 title
-------
(0 rows)
```

The title was misspelled (it is "Harbour"). The empty result looks as if no book were more expensive. When a query with a scalar subquery returns nothing, run the subquery on its own first.

### When it returns several rows

```sql
SELECT title
FROM books
WHERE category_id = (SELECT category_id FROM categories WHERE parent_id = 5);
```

```text
ERROR:  more than one row returned by a subquery used as an expression
```

Technology has three sub-categories, and `=` can compare with only one value. This error is dangerous because it depends on the *data*. The query works as long as there is one sub-category, and fails on the day someone adds a second.

- If several rows are normal, use `IN`.
- If there must be only one, search by a unique column, or use an aggregate such as `max`.
- Do not silence the error with `LIMIT 1`, unless an `ORDER BY` makes clear *which* row you want.

### Comparing several columns

A subquery can supply several values at once, compared as a row. Which books have the same category and price as book 1?

```sql
SELECT count(*) AS same_category_and_price
FROM books
WHERE (category_id, price) = (SELECT category_id, price FROM books WHERE book_id = 1);
```

```text
 same_category_and_price
-------------------------
                       1
(1 row)
```

Only book 1 itself.

## Derived tables

A subquery in `FROM` is called a **derived table**. The outer query treats its result like any other table. The most common reason to need one is to **aggregate twice**.

What is the average value of an order? The value of an order is a sum, so this is the average of sums. `avg(sum(...))` is not allowed. Calculate the sums first:

```sql
SELECT count(*) AS orders, round(avg(order_total), 2) AS average_order
FROM (
    SELECT order_id, sum(quantity * unit_price) AS order_total
    FROM order_items
    GROUP BY order_id
) AS totals;
```

```text
 orders | average_order
--------+---------------
     14 |         44.78
(1 row)
```

Read a query like this from the inside out. The inner query produces one row per order, and the outer one summarises those rows.

The second common use is to filter on a calculated column, since its name is not yet known in `WHERE`:

```sql
SELECT title, stock_value
FROM (
    SELECT title, price * stock AS stock_value
    FROM books
) AS b
WHERE stock_value > 800;
```

```text
        title        | stock_value
---------------------+-------------
 Queries in Practice |      862.50
 The Quiet Algorithm |     1450.00
(2 rows)
```

Give every derived table a meaningful alias, such as `totals`. PostgreSQL 16 and later allow you to leave it out, but most other systems do not, and a name helps the reader.

A derived table cannot use columns of the other tables in the same `FROM`, unless you add `LATERAL` ([Lateral Joins](../07-joins/06-lateral-joins.md)).

### Joining to a derived table

A derived table is the standard way to attach totals without multiplying rows:

```sql
SELECT c.first_name, t.orders, t.last_order::date AS last_order
FROM customers AS c
JOIN (
    SELECT customer_id, count(*) AS orders, max(ordered_at) AS last_order
    FROM orders
    GROUP BY customer_id
) AS t ON t.customer_id = c.customer_id
WHERE t.orders > 1
ORDER BY c.first_name;
```

```text
 first_name | orders | last_order
------------+--------+------------
 Asha       |      3 | 2025-07-04
 Ben        |      2 | 2025-05-06
 Daniel     |      2 | 2025-07-22
(3 rows)
```

The derived table has one row per customer, so each customer appears once.

## What does a subquery cost?

A subquery that does not depend on the outer row is evaluated **once**, not once for each row. The plan shows it as an `InitPlan`:

```sql
EXPLAIN (COSTS OFF)
SELECT title
FROM books
WHERE price > (SELECT avg(price) FROM books);
```

```text
               QUERY PLAN
-----------------------------------------
 Seq Scan on books
   Filter: (price > (InitPlan 1).col1)
   InitPlan 1
     ->  Aggregate
           ->  Seq Scan on books books_1
(5 rows)
```

A simple derived table costs nothing at all, since the planner merges it with the outer query. Here is the plan of the stock value example:

```sql
EXPLAIN (COSTS OFF)
SELECT title, stock_value
FROM (
    SELECT title, price * stock AS stock_value
    FROM books
) AS b
WHERE stock_value > 800;
```

```text
                       QUERY PLAN
---------------------------------------------------------
 Seq Scan on books
   Filter: ((price * (stock)::numeric) > '800'::numeric)
(2 rows)
```

There is no trace of the subquery left. A derived table with `GROUP BY`, `DISTINCT` or `LIMIT` cannot be merged, and is calculated as a separate step. So write derived tables for clarity, without worrying about the nesting itself.

## Differences in other databases

- Scalar subqueries and derived tables work everywhere. **MySQL** and **SQL Server** always require an alias for a derived table. **Oracle** does not, and rejects the word `AS` before it.
- Comparing rows, as in `(a, b) = (SELECT ...)`, is not available in SQL Server.
- **SQLite** does not raise an error when a scalar subquery returns several rows. It uses the first.

## Common mistakes

- **Using `=` where several rows are possible.**
- **Adding `LIMIT 1` without `ORDER BY`** to stop the error.
- **Forgetting that no row means `NULL`.**
- **Repeating the same subquery many times.** Name it once, in a derived table or a common table expression ([chapter 5](05-common-table-expressions.md)).
- **Relying on `ORDER BY` in a derived table.** Only the outer `ORDER BY` determines the order of the result.

## Interview questions

<details>
<summary><strong>1. What is a scalar subquery, and what if it returns zero or several rows?</strong></summary>

A subquery that returns one column and at most one row, used as a value. With no row, its value is `NULL`. With more than one row, PostgreSQL raises an error when the query runs, so the problem may appear only when the data changes.

</details>

<details>
<summary><strong>2. How do you calculate the average of a sum?</strong></summary>

In two steps, because aggregates cannot be nested. Group and sum in a derived table or common table expression, then apply `avg` to it in the outer query.

</details>

<details>
<summary><strong>3. How do you find the second-highest price?</strong></summary>

`SELECT max(price) FROM books WHERE price < (SELECT max(price) FROM books)`. It handles ties at the top correctly, and gives `NULL` if there is no second price. An alternative is `SELECT DISTINCT price FROM books ORDER BY price DESC OFFSET 1 LIMIT 1`. For the *n*-th highest, use `dense_rank()` ([Module 9](../09-window-functions/02-ranking-functions.md)).

</details>

<details>
<summary><strong>4. Are subqueries slower than joins?</strong></summary>

Not as such. An independent subquery runs once, simple derived tables are merged into the outer query, and `IN` and `EXISTS` become joins. The case to watch is a correlated scalar subquery, which runs once for every outer row.

</details>

## Exercises

**1.** Which book or books have the lowest price among those in stock?

<details>
<summary>Show answer</summary>

```sql
SELECT title, price
FROM books
WHERE stock > 0
  AND price = (SELECT min(price) FROM books WHERE stock > 0);
```

```text
        title         | price
----------------------+-------
 Collected Folk Tales |  9.99
(1 row)
```

The condition on the stock is needed twice. Without the inner one, the lowest price could belong to a book that is sold out, and the result would be empty.

</details>

**2.** What are the average and the largest number of *copies* per order?

<details>
<summary>Show answer</summary>

```sql
SELECT round(avg(copies), 2) AS average_copies, max(copies) AS largest_order
FROM (
    SELECT order_id, sum(quantity) AS copies
    FROM order_items
    GROUP BY order_id
) AS o;
```

```text
 average_copies | largest_order
----------------+---------------
           2.00 |             4
(1 row)
```

</details>

**3.** Find the orders whose value is above the average order value.

<details>
<summary>Show answer</summary>

```sql
SELECT order_id, sum(quantity * unit_price) AS order_total
FROM order_items
GROUP BY order_id
HAVING sum(quantity * unit_price) > (
    SELECT avg(order_total)
    FROM (
        SELECT sum(quantity * unit_price) AS order_total
        FROM order_items
        GROUP BY order_id
    ) AS t
)
ORDER BY order_total DESC;
```

```text
 order_id | order_total
----------+-------------
        6 |       92.48
       14 |       81.99
       10 |       76.50
        9 |       62.00
       12 |       52.75
(5 rows)
```

This works, but the calculation of the totals appears twice. Chapter 5 shows how to write it once.

</details>

## Summary

- A subquery's place decides its shape: one value, a list, or a table.
- A scalar subquery gives `NULL` for no row, and an error for several.
- Use a derived table to aggregate twice, to filter on a calculation, or to join to totals.
- An independent subquery runs once, and simple derived tables disappear from the plan.

---

Previous: [Join Pitfalls and Row Multiplication](../07-joins/07-join-pitfalls-and-row-multiplication.md) | [Module 8 contents](README.md) | Next: [Correlated Subqueries](02-correlated-subqueries.md)
