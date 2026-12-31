# OVER and PARTITION BY

Previous: [Recursive CTEs](../08-subqueries-ctes-and-set-operations/06-recursive-ctes.md) | [Module 9 contents](README.md) | Next: [Ranking Functions](02-ranking-functions.md)

`GROUP BY` turns many rows into one. That is a problem when you want the detail *and* the summary, such as each employee's salary next to the average of the department. A **window function** calculates over a set of rows and keeps every one of them. Many questions that would need a self join or a correlated subquery become a single line.

**You will learn to:**

- add a group's total or average to each of its rows
- know at which point in a query window functions are calculated
- filter on the result of a window function
- combine window functions with `GROUP BY`

## GROUP BY and OVER

![GROUP BY returns one row per department, while OVER returns every employee with the average of the department.](images/group-by-and-over.svg)

*Figure 1. The same average, calculated in two ways.*

```sql
SELECT first_name,
       department,
       salary,
       round(avg(salary) OVER (PARTITION BY department), 2) AS department_average
FROM employees
WHERE department IN ('Engineering', 'Executive')
ORDER BY department, salary DESC, first_name;
```

```text
 first_name | department  |  salary   | department_average
------------+-------------+-----------+--------------------
 Marcus     | Engineering | 120000.00 |           92750.00
 Tomas      | Engineering |  95000.00 |           92750.00
 Amara      | Engineering |  78000.00 |           92750.00
 Yuki       | Engineering |  78000.00 |           92750.00
 Priya      | Executive   | 150000.00 |          150000.00
(5 rows)
```

`avg` is the aggregate function you know. The word `OVER` turns it into a window function. The parentheses describe the **window**, meaning the rows that the function looks at for the current row:

- `OVER ()` means all rows of the result.
- `OVER (PARTITION BY department)` means all rows with the same department as the current row. Each such set is called a **partition**.

You can partition by several columns or by an expression, as in `GROUP BY`. Rows with `NULL` form a partition of their own.

## Comparing a row with its group

Once the group's figure stands in the row, you can calculate with it:

```sql
SELECT first_name,
       salary,
       round(salary - avg(salary) OVER (PARTITION BY department), 2) AS from_average,
       round(100 * salary / sum(salary) OVER (), 1) AS percent_of_all
FROM employees
WHERE department = 'Operations'
ORDER BY salary DESC;
```

```text
 first_name |  salary   | from_average | percent_of_all
------------+-----------+--------------+----------------
 Sofia      | 105000.00 |     47300.00 |           36.4
 Nina       |  64000.00 |      6300.00 |           22.2
 Callum     |  42000.00 |    -15700.00 |           14.6
 Fatima     |  39500.00 |    -18200.00 |           13.7
 Leo        |  38000.00 |    -19700.00 |           13.2
(5 rows)
```

Each window function has its own window, so one query can compare a row with several groups at once.

Note the last column. The total covers only Operations, because `WHERE` is applied first. **A window function sees only the rows that are left after `WHERE`.** If you need the percentage of the whole company, calculate it before filtering, in a CTE.

## When window functions are calculated

```mermaid
flowchart LR
    A["FROM<br/>joins"] --> B["WHERE"] --> C["GROUP BY<br/>HAVING"] --> D["Window<br/>functions"] --> E["DISTINCT"] --> F["ORDER BY<br/>LIMIT"]
```

Three rules follow from this order.

### They cannot be used in WHERE

```sql
SELECT first_name
FROM employees
WHERE salary > avg(salary) OVER (PARTITION BY department);
```

```text
ERROR:  window functions are not allowed in WHERE
LINE 3: WHERE salary > avg(salary) OVER (PARTITION BY department);
                       ^
```

`WHERE` comes before the window functions, so the result does not exist yet. Calculate it in a CTE or derived table, and filter outside:

```sql
WITH with_average AS (
    SELECT first_name, department, salary,
           avg(salary) OVER (PARTITION BY department) AS department_average
    FROM employees
)
SELECT first_name, department, salary
FROM with_average
WHERE salary > department_average
ORDER BY department, salary DESC;
```

```text
 first_name | department  |  salary
------------+-------------+-----------
 Marcus     | Engineering | 120000.00
 Tomas      | Engineering |  95000.00
 Sofia      | Operations  | 105000.00
 Nina       | Operations  |  64000.00
(4 rows)
```

This pattern, *calculate in a CTE, then filter*, appears in nearly every practical use of window functions.

### They can use aggregates

Window functions run after `GROUP BY`, so they work on the grouped rows. What share of the sales does each month have?

```sql
SELECT to_char(o.ordered_at AT TIME ZONE 'UTC', 'YYYY-MM') AS month,
       sum(oi.quantity * oi.unit_price) AS sales,
       round(100 * sum(oi.quantity * oi.unit_price)
             / sum(sum(oi.quantity * oi.unit_price)) OVER (), 1) AS percent
FROM orders AS o
JOIN order_items AS oi ON oi.order_id = o.order_id
WHERE o.status <> 'cancelled'
GROUP BY month
ORDER BY month;
```

```text
  month  | sales  | percent
---------+--------+---------
 2025-03 | 110.96 |    18.8
 2025-04 |  34.75 |     5.9
 2025-05 | 141.97 |    24.1
 2025-06 | 138.50 |    23.5
 2025-07 | 162.73 |    27.6
(5 rows)
```

`sum(sum(x)) OVER ()` looks strange, but is easy to read from the inside. The inner `sum` adds up the items of one month. The outer one is a window function, and adds up the months.

### DISTINCT and LIMIT come later

`DISTINCT` sees the finished values, so `SELECT DISTINCT department, avg(salary) OVER (PARTITION BY department)` works, but does more work than `GROUP BY`. `LIMIT` does not affect the calculation: a total over all rows stays the same, however few of them you display.

## ORDER BY inside OVER

A window can also have an order. For aggregates, this changes the meaning: the function then covers the rows *from the start of the partition up to the current one*. The result is a running total:

```sql
SELECT order_id,
       ordered_at::date AS day,
       count(*) OVER (ORDER BY ordered_at) AS orders_so_far,
       count(*) OVER () AS all_orders
FROM orders
WHERE order_id <= 4
ORDER BY ordered_at;
```

```text
 order_id |    day     | orders_so_far | all_orders
----------+------------+---------------+------------
        1 | 2025-03-02 |             1 |          4
        2 | 2025-03-05 |             2 |          4
        3 | 2025-03-20 |             3 |          4
        4 | 2025-04-03 |             4 |          4
(4 rows)
```

If a total unexpectedly grows from row to row, look for an `ORDER BY` inside `OVER`. [Window Frames](04-window-frames.md) explains the exact rule.

The `ORDER BY` inside `OVER` controls the calculation. It does not sort the result. For that, you still need an `ORDER BY` at the end of the query.

## Naming a window

If several functions use the same window, define it once:

```sql
SELECT first_name,
       salary,
       min(salary) OVER dept AS lowest,
       max(salary) OVER dept AS highest,
       count(*) OVER dept AS people
FROM employees
WHERE department = 'Engineering'
WINDOW dept AS (PARTITION BY department)
ORDER BY salary DESC, first_name;
```

```text
 first_name |  salary   |  lowest  |  highest  | people
------------+-----------+----------+-----------+--------
 Marcus     | 120000.00 | 78000.00 | 120000.00 |      4
 Tomas      |  95000.00 | 78000.00 | 120000.00 |      4
 Amara      |  78000.00 | 78000.00 | 120000.00 |      4
 Yuki       |  78000.00 | 78000.00 | 120000.00 |      4
(4 rows)
```

The `WINDOW` clause comes after `HAVING` and before `ORDER BY`. A named window can be extended, as in `OVER (dept ORDER BY hired_on)`.

`FILTER` works too: `count(*) FILTER (WHERE salary > 50000) OVER dept`. What does *not* work in PostgreSQL is `DISTINCT` inside a window function:

```sql
SELECT count(DISTINCT department) OVER () FROM employees;
```

```text
ERROR:  DISTINCT is not implemented for window functions
LINE 1: SELECT count(DISTINCT department) OVER () FROM employees;
               ^
```

Count the distinct values in a separate step with `GROUP BY`, and join the result.

## What does it cost?

```sql
EXPLAIN (COSTS OFF)
SELECT first_name, avg(salary) OVER (PARTITION BY department)
FROM employees;
```

```text
                QUERY PLAN
-------------------------------------------
 WindowAgg
   Window: w1 AS (PARTITION BY department)
   ->  Sort
         Sort Key: department
         ->  Seq Scan on employees
(5 rows)
```

The table is read once. The rows are then sorted by the partition, so that each group is together, and `WindowAgg` passes through them. The [correlated subquery](../08-subqueries-ctes-and-set-operations/02-correlated-subqueries.md) for the same question read the table once per row.

The sort is usually the expensive part. Functions with the same window share it, and each *different* window may need another. An index in the right order can make the sort unnecessary ([Module 19](../19-indexes/02-composite-indexes-and-skip-scan.md#avoiding-a-sort)).

## Differences in other databases

- `OVER` and `PARTITION BY` are standard and work in all major systems: MySQL from 8.0, SQLite from 3.25.
- `FILTER` with window functions is missing in MySQL and SQL Server. Use `CASE` inside the aggregate.
- The `WINDOW` clause is available in PostgreSQL, MySQL and SQLite, in SQL Server from 2022, and in Oracle from 21c.
- Oracle allows `count(DISTINCT x) OVER (PARTITION BY ...)`.

## Common mistakes

- **Using a window function in `WHERE` or `HAVING`.**
- **Forgetting that `WHERE` reduces the window.**
- **Adding `ORDER BY` inside `OVER`** and getting a running total instead of the total.
- **Expecting the result to be sorted** by the order inside `OVER`.
- **Using a window and `DISTINCT` where `GROUP BY` is meant.**

## Interview questions

<details>
<summary><strong>1. What is the difference between <code>GROUP BY</code> and <code>PARTITION BY</code>?</strong></summary>

`GROUP BY` combines the rows of a group into one. `PARTITION BY` divides the rows for a window function, and every row stays in the result, with the calculated value added.

</details>

<details>
<summary><strong>2. Why can you not use a window function in <code>WHERE</code>?</strong></summary>

`WHERE` is evaluated before the window functions, and determines which rows they see. Calculate the function in a CTE or derived table and filter in the outer query. Some systems have `QUALIFY` for this purpose, but PostgreSQL does not.

</details>

<details>
<summary><strong>3. How do you show each product's share of the total sales?</strong></summary>

`100.0 * sales / sum(sales) OVER ()` if there is one row per product. If the query groups by product itself, use `100.0 * sum(amount) / sum(sum(amount)) OVER ()`.

</details>

<details>
<summary><strong>4. Find employees who earn more than their department's average, in two ways.</strong></summary>

With a correlated subquery, `salary > (SELECT avg(salary) FROM employees WHERE department = e.department)`, or with `avg(salary) OVER (PARTITION BY department)` in a CTE and a filter outside. The window version reads the table once, and is generally better for large tables.

</details>

## Exercises

**1.** Show each book with its price and the average price of its category, for categories 4 and 6.

<details>
<summary>Show answer</summary>

```sql
SELECT title,
       category_id,
       price,
       round(avg(price) OVER (PARTITION BY category_id), 2) AS category_average
FROM books
WHERE category_id IN (4, 6)
ORDER BY category_id, price DESC;
```

```text
         title          | category_id | price | category_average
------------------------+-------------+-------+------------------
 The Last Cartographer  |           4 | 14.50 |            13.75
 The Glass Orchard      |           4 | 12.99 |            13.75
 A Winter in Kyoto      |           6 | 18.00 |            17.38
 Mountains Without Maps |           6 | 16.75 |            17.38
(4 rows)
```

</details>

**2.** List books that make up more than 10% of the total stock value (`price * stock`).

<details>
<summary>Show answer</summary>

```sql
WITH shares AS (
    SELECT title,
           price * stock AS stock_value,
           100 * price * stock / sum(price * stock) OVER () AS percent
    FROM books
)
SELECT title, stock_value, round(percent, 1) AS percent
FROM shares
WHERE percent > 10
ORDER BY percent DESC;
```

```text
          title          | stock_value | percent
-------------------------+-------------+---------
 The Quiet Algorithm     |     1450.00 |    23.5
 Queries in Practice     |      862.50 |    14.0
 Designing Small Systems |      756.00 |    12.3
 Bread and Salt          |      660.00 |    10.7
(4 rows)
```

</details>

**3.** For each customer with orders, show the number of orders and that number as a percentage of all orders by known customers. Limit the list to three rows.

<details>
<summary>Show answer</summary>

```sql
SELECT customer_id,
       count(*) AS orders,
       round(100.0 * count(*) / sum(count(*)) OVER (), 1) AS percent
FROM orders
WHERE customer_id IS NOT NULL
GROUP BY customer_id
ORDER BY orders DESC, customer_id
LIMIT 3;
```

```text
 customer_id | orders | percent
-------------+--------+---------
           1 |      3 |    25.0
           2 |      2 |    16.7
           4 |      2 |    16.7
(3 rows)
```

The percentages refer to all 12 orders, although only three rows are displayed.

</details>

## Summary

- `OVER` turns an aggregate into a window function, which keeps all rows.
- `PARTITION BY` divides the rows into groups for the calculation.
- Window functions run after `WHERE` and `GROUP BY`. To filter on them, use a CTE.
- `ORDER BY` inside `OVER` turns a total into a running total.
- The table is read once, and the main cost is sorting.

---

Previous: [Recursive CTEs](../08-subqueries-ctes-and-set-operations/06-recursive-ctes.md) | [Module 9 contents](README.md) | Next: [Ranking Functions](02-ranking-functions.md)
