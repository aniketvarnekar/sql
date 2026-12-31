# Ranking Functions

Previous: [OVER and PARTITION BY](01-over-and-partition-by.md) | [Module 9 contents](README.md) | Next: [LAG, LEAD and Value Functions](03-lag-lead-and-value-functions.md)

Ranking gives each row a number according to its position: the best-selling book, the three highest salaries per department, the latest order of each customer. There are three functions for it, and they differ in one point only: what happens when two rows are equal.

**You will learn to:**

- choose between `row_number`, `rank` and `dense_rank`
- select the first few rows of each group
- make a ranking repeatable
- divide rows into equal parts with `ntile`

## Three ways to number

```sql
SELECT first_name,
       salary,
       row_number() OVER (ORDER BY salary DESC) AS row_number,
       rank() OVER (ORDER BY salary DESC) AS rank,
       dense_rank() OVER (ORDER BY salary DESC) AS dense_rank
FROM employees
WHERE salary > 60000
ORDER BY salary DESC, first_name;
```

```text
 first_name |  salary   | row_number | rank | dense_rank
------------+-----------+------------+------+------------
 Priya      | 150000.00 |          1 |    1 |          1
 Marcus     | 120000.00 |          2 |    2 |          2
 Sofia      | 105000.00 |          3 |    3 |          3
 Tomas      |  95000.00 |          4 |    4 |          4
 Amara      |  78000.00 |          6 |    5 |          5
 Yuki       |  78000.00 |          5 |    5 |          5
 Nina       |  64000.00 |          7 |    7 |          6
(7 rows)
```

![row_number gives 1 to 7. rank gives 5, 5, 7 around the tie, and dense_rank gives 5, 5, 6.](images/ranking-functions.svg)

*Figure 1. The functions differ only where rows are equal.*

Amara and Yuki earn the same. `row_number` had to put one of them first, and its choice does not follow the alphabetical order in which the result is displayed.

| Function | Equal rows | Use it for |
|---|---|---|
| `row_number()` | Get different numbers, in an arbitrary order | Exactly *n* rows per group, removing duplicates |
| `rank()` | Share a number, then a gap | Competitions: two in fifth place, nobody in sixth |
| `dense_rank()` | Share a number, no gap | The *n*-th highest *value* |

`rank` answers "how many rows are ahead of me, plus one?" and `dense_rank` answers "how many different values are ahead of me, plus one?".

These functions take no arguments. The `ORDER BY` inside `OVER` says what to rank by, and without it the result is meaningless: `rank()` gives 1 to everyone, and `row_number()` numbers the rows as they happen to arrive.

## The first few of each group

With `PARTITION BY`, the numbering starts again for each group. The two best-paid people in each department:

```sql
WITH ranked AS (
    SELECT department,
           first_name,
           salary,
           row_number() OVER (PARTITION BY department ORDER BY salary DESC, employee_id) AS position
    FROM employees
)
SELECT department, position, first_name, salary
FROM ranked
WHERE position <= 2
ORDER BY department, position;
```

```text
 department  | position | first_name |  salary
-------------+----------+------------+-----------
 Engineering |        1 | Marcus     | 120000.00
 Engineering |        2 | Tomas      |  95000.00
 Executive   |        1 | Priya      | 150000.00
 Operations  |        1 | Sofia      | 105000.00
 Operations  |        2 | Nina       |  64000.00
(5 rows)
```

This is one of the most useful patterns in SQL. Remember its three parts: number the rows in a CTE, partition by the group, and filter outside.

Which function should it be? Consider what "top 3" means if third and fourth place are equal:

- `row_number()`: exactly three rows. One of the equals is left out.
- `rank()`: everyone who has fewer than three people ahead of them, so possibly four rows.
- `dense_rank()`: everyone with one of the three highest salaries, so possibly many rows.

The question decides, not the database. If it is unclear, ask.

[Module 10](../10-query-patterns/01-top-n-per-group.md) compares this pattern with `DISTINCT ON` and lateral joins, including their speed.

## Breaking ties

`row_number()` gives equal rows different numbers. Which row comes first is **not defined**, and may change from one run to the next:

```sql
SELECT first_name,
       salary,
       row_number() OVER (ORDER BY salary DESC) AS unstable,
       row_number() OVER (ORDER BY salary DESC, hired_on, employee_id) AS stable
FROM employees
WHERE salary = 78000
ORDER BY stable;
```

```text
 first_name |  salary  | unstable | stable
------------+----------+----------+--------
 Yuki       | 78000.00 |        1 |      1
 Amara      | 78000.00 |        2 |      2
(2 rows)
```

The columns may agree today, but only the second is guaranteed. Add columns until the order is unique. The primary key as the last one always achieves that. Unstable numbering is a common cause of reports that differ slightly on each run, and of rows that appear twice when a user goes from page to page.

With `rank()` and `dense_rank()`, do the opposite, and leave the tie-breaker out. With the key in the `ORDER BY`, no two rows would be equal, and all three functions would return the same.

## Ranking groups

Ranking works on aggregated rows too. Which books sold the most copies?

```sql
SELECT b.title,
       sum(oi.quantity) AS copies,
       rank() OVER (ORDER BY sum(oi.quantity) DESC) AS place
FROM order_items AS oi
JOIN books AS b ON b.book_id = oi.book_id
JOIN orders AS o ON o.order_id = oi.order_id
WHERE o.status <> 'cancelled'
GROUP BY b.book_id
ORDER BY place, b.title
LIMIT 6;
```

```text
          title          | copies | place
-------------------------+--------+-------
 Queries in Practice     |      5 |     1
 A Winter in Kyoto       |      4 |     2
 Bread and Salt          |      3 |     3
 Collected Folk Tales    |      3 |     3
 The Glass Orchard       |      3 |     3
 Designing Small Systems |      2 |     6
(6 rows)
```

## NULL in a ranking

In descending order, PostgreSQL puts `NULL` first, so missing values win the ranking:

```sql
\pset null '(null)'
SELECT title,
       published_year,
       rank() OVER (ORDER BY published_year DESC) AS wrong,
       rank() OVER (ORDER BY published_year DESC NULLS LAST) AS newest
FROM books
ORDER BY newest
LIMIT 3;
```

```text
Null display is "(null)".
         title          | published_year | wrong | newest
------------------------+----------------+-------+--------
 The Quiet Algorithm    |           2025 |     2 |      1
 Mountains Without Maps |           2024 |     3 |      2
 Bread and Salt         |           2023 |     4 |      3
(3 rows)
```

"Collected Folk Tales", whose year is unknown, holds first place in the column `wrong`. That is why the newest book is only second there. Write `NULLS LAST` whenever a column can be `NULL` and the order is descending.

## Equal parts with ntile

`ntile(n)` divides the rows into *n* parts of the same size, as far as possible:

```sql
SELECT title, price, ntile(4) OVER (ORDER BY price DESC, book_id) AS quarter
FROM books
WHERE book_id <= 10
ORDER BY quarter, price DESC, book_id;
```

```text
            title            | price | quarter
-----------------------------+-------+---------
 Designing Small Systems     | 42.00 |       1
 Data Structures Illustrated | 38.00 |       1
 Queries in Practice         | 34.50 |       1
 Bread and Salt              | 22.00 |       2
 A Winter in Kyoto           | 18.00 |       2
 Rivers of Lagos             | 18.00 |       2
 Mountains Without Maps      | 16.75 |       3
 The Last Cartographer       | 14.50 |       3
 The Silent Harbour          | 12.99 |       4
 The Glass Orchard           | 12.99 |       4
(10 rows)
```

Ten rows cannot be divided by four, so the first two parts receive one extra row each.

Note that `ntile` counts rows and ignores values. Two books with the same price can end up in different quarters. For parts based on values, use `width_bucket` or `percent_rank` ([Distribution Functions](06-distribution-functions.md)).

## Performance

A ranking requires sorted rows. PostgreSQL can stop early when the filter says that only the first few numbers are needed:

```sql
EXPLAIN (COSTS OFF)
SELECT * FROM (
    SELECT order_id, row_number() OVER (ORDER BY ordered_at DESC) AS n
    FROM orders
) AS o
WHERE n <= 3;
```

```text
                                 QUERY PLAN
-----------------------------------------------------------------------------
 Subquery Scan on o
   ->  WindowAgg
         Window: w1 AS (ORDER BY orders.ordered_at ROWS UNBOUNDED PRECEDING)
         Run Condition: (row_number() OVER w1 <= 3)
         ->  Sort
               Sort Key: orders.ordered_at DESC
               ->  Seq Scan on orders
(7 rows)
```

The line `Run Condition` means that numbering stops once `n` exceeds 3. This works for all three ranking functions. The rows still have to be sorted, unless an index supplies them in order. For "the first few of each group", that would be an index on the partition column followed by the order column, such as `(customer_id, ordered_at DESC)`. It pays off only if it also contains the other columns the query needs, as the measurements in [Top N per Group](../10-query-patterns/01-top-n-per-group.md#which-is-fastest) show.

If you need the first few rows of the *whole* result, plain `ORDER BY ... LIMIT` is simpler and faster.

## Differences in other databases

- The four functions are standard, and behave the same everywhere.
- **SQL Server** requires an `ORDER BY` for all four.
- **SQL Server**, **MySQL** and **SQLite** treat `NULL` as the smallest value, so it comes last in descending order. A ranking moved from there to PostgreSQL can change.

## Common mistakes

- **Using `row_number()` when ties matter**, and hiding someone who is equally good.
- **Using `rank()` to pick one row per group.** With a tie, you get two.
- **An order that is not unique** with `row_number()`.
- **Forgetting `PARTITION BY`**, so that the ranking covers all groups together.
- **Forgetting `NULLS LAST`.**

## Interview questions

<details>
<summary><strong>1. What is the difference between <code>row_number</code>, <code>rank</code> and <code>dense_rank</code>?</strong></summary>

They differ for equal rows. For values 90, 80, 80, 70 they give 1, 2, 3, 4, then 1, 2, 2, 4, and finally 1, 2, 2, 3. `row_number` is always unique, `rank` leaves gaps after ties, and `dense_rank` does not.

</details>

<details>
<summary><strong>2. How do you find the second-highest salary in each department?</strong></summary>

`dense_rank() OVER (PARTITION BY department ORDER BY salary DESC)` in a CTE, and `WHERE r = 2` outside. `dense_rank` is right, because two people with the highest salary should not hide the second-highest value. A department with only one salary level has no result.

</details>

<details>
<summary><strong>3. How do you select the latest row of each group?</strong></summary>

`row_number() OVER (PARTITION BY group_id ORDER BY created_at DESC, id DESC)` and keep number 1. The `id` makes the choice definite if two rows have the same time. In PostgreSQL, `DISTINCT ON` is a shorter alternative, and a lateral join with `LIMIT 1` is fast for a small number of groups.

</details>

<details>
<summary><strong>4. A query with <code>row_number()</code> returns different rows on different days, although the data has not changed. Why?</strong></summary>

The `ORDER BY` in the window is not unique, so equal rows can be numbered in any order. That order depends on the plan and on the physical storage. Add the primary key as the last sort column.

</details>

## Exercises

**1.** For each customer with orders, show their first order. Use `row_number`, and list customers 1 to 4.

<details>
<summary>Show answer</summary>

```sql
WITH numbered AS (
    SELECT customer_id,
           order_id,
           ordered_at::date AS day,
           row_number() OVER (PARTITION BY customer_id ORDER BY ordered_at, order_id) AS n
    FROM orders
    WHERE customer_id <= 4
)
SELECT customer_id, order_id, day
FROM numbered
WHERE n = 1
ORDER BY customer_id;
```

```text
 customer_id | order_id |    day
-------------+----------+------------
           1 |        1 | 2025-03-02
           2 |        2 | 2025-03-05
           3 |        4 | 2025-04-03
           4 |        5 | 2025-04-11
(4 rows)
```

</details>

**2.** Find all books with the third-highest price.

<details>
<summary>Show answer</summary>

```sql
SELECT title, price
FROM (
    SELECT title, price, dense_rank() OVER (ORDER BY price DESC) AS r
    FROM books
) AS b
WHERE r = 3;
```

```text
        title        | price
---------------------+-------
 Queries in Practice | 34.50
(1 row)
```

With `dense_rank`, this stays correct if several books share the highest price.

</details>

**3.** Which book is the most expensive in each category? List categories 4 to 7, and show all books in case of a tie.

<details>
<summary>Show answer</summary>

```sql
SELECT category_id, title, price
FROM (
    SELECT category_id, title, price,
           rank() OVER (PARTITION BY category_id ORDER BY price DESC) AS r
    FROM books
    WHERE category_id BETWEEN 4 AND 7
) AS b
WHERE r = 1
ORDER BY category_id;
```

```text
 category_id |         title         | price
-------------+-----------------------+-------
           4 | The Last Cartographer | 14.50
           5 | The Quiet Algorithm   | 29.00
           6 | A Winter in Kyoto     | 18.00
           7 | Bread and Salt        | 22.00
(4 rows)
```

</details>

## Summary

- `row_number` is always unique, `rank` leaves gaps after ties, and `dense_rank` does not.
- For the first few of each group, number the rows in a CTE and filter outside.
- Give `row_number` a unique order, with the primary key as the last column.
- Use `NULLS LAST` in descending rankings.

---

Previous: [OVER and PARTITION BY](01-over-and-partition-by.md) | [Module 9 contents](README.md) | Next: [LAG, LEAD and Value Functions](03-lag-lead-and-value-functions.md)
