# GROUP BY

Previous: [Aggregate Functions](01-aggregate-functions.md) | [Module 6 contents](README.md) | Next: [HAVING](03-having.md)

"How much did we sell?" has one answer. "How much did we sell *per month*?" has one for each month. The word "per", or "for each", is the sign that you need `GROUP BY`: it divides the rows into groups, and the aggregates are calculated for each one separately.

**You will learn to:**

- group by columns, by several columns and by expressions
- understand the error about columns that "must appear in the GROUP BY clause"
- include groups with no rows
- notice when a join has inflated a total

## How it works

![Ten employees are collected into three groups by department, and each group becomes one result row.](images/grouping.svg)

*Figure 1. Rows with the same value form a group, and each group becomes one row.*

```sql
SELECT department,
       count(*) AS employees,
       sum(salary) AS total_salary,
       round(avg(salary)) AS average_salary
FROM employees
GROUP BY department
ORDER BY department;
```

```text
 department  | employees | total_salary | average_salary
-------------+-----------+--------------+----------------
 Engineering |         4 |    371000.00 |          92750
 Executive   |         1 |    150000.00 |         150000
 Operations  |         5 |    288500.00 |          57700
(3 rows)
```

Read the query as a sentence: *for each department*, count the rows, add up the salaries and calculate the average.

Grouping does not sort. The result may look sorted, depending on the method PostgreSQL chooses, so add `ORDER BY` if the order matters.

## Choosing the level of detail

The columns in `GROUP BY` decide what one result row stands for, often called the **grain** of the result. With two columns, there is one row per *combination*:

```sql
SELECT department, job_title, count(*) AS employees
FROM employees
WHERE department <> 'Executive'
GROUP BY department, job_title
ORDER BY department, employees DESC, job_title;
```

```text
 department  |      job_title      | employees
-------------+---------------------+-----------
 Engineering | Developer           |         2
 Engineering | Head of Engineering |         1
 Engineering | Senior Developer    |         1
 Operations  | Warehouse Assistant |         2
 Operations  | Head of Operations  |         1
 Operations  | Support Agent       |         1
 Operations  | Warehouse Manager   |         1
(7 rows)
```

The order of the columns in `GROUP BY` does not change the result. Only combinations that occur in the data appear.

Before writing a grouped query, finish this sentence: "One row of the result is one ...". If you cannot, the query is not ready to be written.

## Grouping by an expression

Any expression can define the groups. Here are orders per month, and books by price band:

```sql
SELECT date_trunc('month', ordered_at, 'UTC')::date AS month,
       count(*) AS orders,
       count(DISTINCT customer_id) AS customers
FROM orders
GROUP BY month
ORDER BY month;
```

```text
   month    | orders | customers
------------+--------+-----------
 2025-03-01 |      3 |         2
 2025-04-01 |      2 |         2
 2025-05-01 |      3 |         2
 2025-06-01 |      2 |         2
 2025-07-01 |      4 |         3
(5 rows)
```

```sql
SELECT CASE
           WHEN price < 15 THEN 'under 15'
           WHEN price < 30 THEN '15 to 30'
           ELSE '30 and over'
       END AS band,
       count(*) AS books
FROM books
GROUP BY band
ORDER BY min(price);
```

```text
    band     | books
-------------+-------
 under 15    |     4
 15 to 30    |     5
 30 and over |     3
(3 rows)
```

Two things are worth noting. PostgreSQL lets you use the alias in `GROUP BY`, which avoids repeating the expression. And `ORDER BY min(price)` sorts the bands by their content, because sorting by name would put "15 to 30" first.

## The rule about columns

After grouping, every column in the `SELECT` list must have *one* value per group. This query breaks the rule:

```sql
SELECT department, job_title, count(*)
FROM employees
GROUP BY department;
```

```text
ERROR:  column "employees.job_title" must appear in the GROUP BY clause or be used in an aggregate function
LINE 1: SELECT department, job_title, count(*)
                           ^
```

Engineering has three job titles. Which one should be shown? You have three choices, and they mean different things:

| Intention | Solution |
|---|---|
| One row per department *and* job title | Add `job_title` to `GROUP BY` |
| One value that summarises them | An aggregate: `max(job_title)`, `string_agg(DISTINCT job_title, ', ')` |
| Any one of them, because they are all the same | `any_value(job_title)`, since PostgreSQL 16 |

Do not simply add columns to `GROUP BY` until the error goes away. Each one can change the grain of the result, and with it all the totals.

### The primary key exception

If you group by a table's primary key, you can use all its other columns freely. The key determines them, so there is only one value:

```sql
SELECT b.title, b.price, sum(oi.quantity) AS sold
FROM books AS b
JOIN order_items AS oi ON oi.book_id = b.book_id
GROUP BY b.book_id
ORDER BY sold DESC, b.title
LIMIT 2;
```

```text
        title        | price | sold
---------------------+-------+------
 Queries in Practice | 34.50 |    5
 A Winter in Kyoto   | 18.00 |    4
(2 rows)
```

`title` and `price` are not in `GROUP BY`, and that is fine. Grouping by `title` alone would be a mistake, because two different books can have the same title and would be added together. **Group by the key, and show the name.**

## NULL forms a group

Rows in which the grouping column is `NULL` are collected in one group:

```sql
\pset null '(null)'
SELECT country, count(*) AS authors
FROM authors
GROUP BY country
HAVING count(*) > 1 OR country IS NULL
ORDER BY country;
```

```text
Null display is "(null)".
    country    | authors
---------------+---------
 United States |       2
 (null)        |       1
(2 rows)
```

(`HAVING` filters groups, and is the subject of the next chapter.) Think about whether that group makes sense. For orders, the group with no `customer_id` contains all guests, who are different people with nothing in common.

## Groups with no rows

`GROUP BY` works with rows that exist. Which books have *never* been sold? They have no rows in `order_items`, so they cannot form a group there. Start from the table that has them all, and use a left join:

```sql
SELECT b.title,
       count(oi.order_id) AS orders,
       coalesce(sum(oi.quantity), 0) AS copies
FROM books AS b
LEFT JOIN order_items AS oi ON oi.book_id = b.book_id
WHERE b.book_id >= 9
GROUP BY b.book_id
ORDER BY b.book_id;
```

```text
            title            | orders | copies
-----------------------------+--------+--------
 Data Structures Illustrated |      2 |      2
 Mountains Without Maps      |      2 |      2
 Collected Folk Tales        |      2 |      3
 The Quiet Algorithm         |      0 |      0
(4 rows)
```

"The Quiet Algorithm" has 0 orders. `count(*)` would show 1, because the left join produces one row for the book, filled with `NULL`. Always count a column of the *joined* table. [Outer Joins](../07-joins/02-outer-joins.md#counting-after-a-left-join) in Module 7 explains left joins.

## Joins multiply before grouping

This is the most expensive mistake in reporting, because the result looks plausible. Order 9 has two items worth 62.00, and was paid in two parts that also add up to 62.00. Join both tables at once:

```sql
SELECT o.order_id,
       sum(oi.quantity * oi.unit_price) AS items_total,
       sum(p.amount) AS paid_total
FROM orders AS o
JOIN order_items AS oi ON oi.order_id = o.order_id
JOIN payments AS p ON p.order_id = o.order_id
WHERE o.order_id = 9
GROUP BY o.order_id;
```

```text
 order_id | items_total | paid_total
----------+-------------+------------
        9 |      124.00 |     124.00
(1 row)
```

Both totals are doubled. Two items and two payments make four combinations, and every amount was added twice. The join happened first, and the grouping never knew.

The cure is to aggregate each table separately, before joining:

```sql
SELECT o.order_id, i.items_total, p.paid_total
FROM orders AS o
JOIN (
    SELECT order_id, sum(quantity * unit_price) AS items_total
    FROM order_items
    GROUP BY order_id
) AS i ON i.order_id = o.order_id
JOIN (
    SELECT order_id, sum(amount) AS paid_total
    FROM payments
    WHERE status = 'paid'
    GROUP BY order_id
) AS p ON p.order_id = o.order_id
WHERE o.order_id = 9;
```

```text
 order_id | items_total | paid_total
----------+-------------+------------
        9 |       62.00 |      62.00
(1 row)
```

Whenever you add a table to a query that has totals, check whether it can match more than one row. Module 7 has [a chapter on this problem](../07-joins/07-join-pitfalls-and-row-multiplication.md).

## How PostgreSQL groups

There are two main methods, which you will see in execution plans:

| Method | How | Suits |
|---|---|---|
| **HashAggregate** | Keeps a table of groups in memory and updates it for each row | Most cases |
| **GroupAggregate** | Reads rows in sorted order and finishes one group at a time | Input that is already sorted, for example by an index, or a very large number of groups |

The choice is automatic. [Module 20](../20-query-planner/06-sorting-memory-and-parallelism.md#grouping) covers plans and the memory setting that influences them.

## Differences in other databases

- **MySQL** used to allow columns that are neither grouped nor aggregated, and returned an arbitrary value. Since version 5.7 this is an error by default. **SQLite** still allows it.
- **Aliases in `GROUP BY`** work in PostgreSQL, MySQL and SQLite, but not in SQL Server.
- **SQL Server** and **Oracle** do not have the primary key exception. List all the columns there.

## Common mistakes

- **Grouping by a name instead of a key.**
- **Adding columns to `GROUP BY` just to silence the error.**
- **Joining two "many" tables and then adding up.**
- **Using `count(*)` after a left join.**
- **Expecting the result to be sorted.**

## Interview questions

<details>
<summary><strong>1. Why must non-aggregated columns appear in <code>GROUP BY</code>?</strong></summary>

A group can contain many different values of such a column, and the result has room for one, so the query would be ambiguous. The exception is a column that depends on a grouped primary key, which PostgreSQL recognises.

</details>

<details>
<summary><strong>2. You join orders to items and to payments, and the totals are too high. Why?</strong></summary>

Both tables have several rows per order. The join produces every combination of items and payments for the order, so each item amount is repeated once per payment, and each payment once per item. Aggregate each table in its own subquery before joining, or use a correlated or lateral subquery.

</details>

<details>
<summary><strong>3. How do you show categories that have zero products?</strong></summary>

Start with the categories, `LEFT JOIN` the products, group by the category's key, and count a column of the products table, such as `count(p.product_id)`. An inner join would drop the empty categories, and `count(*)` would report 1 for them.

</details>

<details>
<summary><strong>4. How do you find duplicate email addresses?</strong></summary>

`SELECT lower(email), count(*) FROM customers GROUP BY lower(email) HAVING count(*) > 1`. To see which rows are involved, add `array_agg(customer_id ORDER BY customer_id)`.

</details>

## Exercises

**1.** For each order status, show the number of orders, and the dates of the first and the latest.

<details>
<summary>Show answer</summary>

```sql
SELECT status,
       count(*) AS orders,
       min(ordered_at)::date AS first,
       max(ordered_at)::date AS latest
FROM orders
GROUP BY status
ORDER BY orders DESC, status;
```

```text
  status   | orders |   first    |   latest
-----------+--------+------------+------------
 delivered |      8 | 2025-03-02 | 2025-06-09
 shipped   |      3 | 2025-06-21 | 2025-07-15
 pending   |      2 | 2025-07-19 | 2025-07-22
 cancelled |      1 | 2025-04-11 | 2025-04-11
(4 rows)
```

</details>

**2.** Which customers have spent the most? Show the top three by the total value of their items, leaving out cancelled orders and guests.

<details>
<summary>Show answer</summary>

One row of the result is one customer.

```sql
SELECT c.first_name,
       count(DISTINCT o.order_id) AS orders,
       sum(oi.quantity * oi.unit_price) AS total
FROM customers AS c
JOIN orders AS o ON o.customer_id = c.customer_id
JOIN order_items AS oi ON oi.order_id = o.order_id
WHERE o.status <> 'cancelled'
GROUP BY c.customer_id
ORDER BY total DESC
LIMIT 3;
```

```text
 first_name | orders | total
------------+--------+--------
 Ben        |      2 | 134.48
 Asha       |      3 |  86.96
 Daniel     |      1 |  81.99
(3 rows)
```

`count(o.order_id)` without `DISTINCT` would count items, since each order is repeated once per item. The inner join leaves out guests, whose `customer_id` is `NULL`.

</details>

**3.** Count the books in each category, including categories without any. Show only the categories that belong directly to category 1 (Fiction).

<details>
<summary>Show answer</summary>

```sql
SELECT c.name, count(b.book_id) AS books
FROM categories AS c
LEFT JOIN books AS b ON b.category_id = c.category_id
WHERE c.parent_id = 1
GROUP BY c.category_id
ORDER BY c.name;
```

```text
   name   | books
----------+-------
 Literary |     2
 Mystery  |     1
 Poetry   |     0
(3 rows)
```

</details>

**4.** For each month, how many orders were placed per *different* customer, on average? Guests should not be counted.

<details>
<summary>Show answer</summary>

```sql
SELECT date_trunc('month', ordered_at, 'UTC')::date AS month,
       round(count(*)::numeric / count(DISTINCT customer_id), 2) AS orders_per_customer
FROM orders
WHERE customer_id IS NOT NULL
GROUP BY month
ORDER BY month;
```

```text
   month    | orders_per_customer
------------+---------------------
 2025-03-01 |                1.50
 2025-04-01 |                1.00
 2025-05-01 |                1.00
 2025-06-01 |                1.00
 2025-07-01 |                1.00
(5 rows)
```

The cast to `numeric` avoids integer division. A month with only guest orders disappears because of the `WHERE`, so there can be no division by zero.

</details>

## Summary

- `GROUP BY` forms one group for each different value or combination, and returns one row per group.
- Decide on the grain first: "one row is one ...".
- Every selected column must be grouped, aggregated, or determined by a grouped primary key.
- `NULL` forms a group of its own. Groups without rows need a left join.
- Aggregate each "many" table separately before joining.

---

Previous: [Aggregate Functions](01-aggregate-functions.md) | [Module 6 contents](README.md) | Next: [HAVING](03-having.md)
