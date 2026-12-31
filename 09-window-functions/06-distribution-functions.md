# Distribution Functions

Previous: [Running Totals and Moving Averages](05-running-totals-and-moving-averages.md) | [Module 9 contents](README.md) | Next: [Top N per Group](../10-query-patterns/01-top-n-per-group.md)

"You are faster than 90% of all users." "This price is in the lowest quarter of its category." Such statements describe where a value stands among the others, independently of how many there are. This chapter covers the functions for relative positions, and two common applications: segments and outliers.

**You will learn to:**

- express a position as a fraction with `percent_rank` and `cume_dist`
- divide customers or products into segments
- show a group's median next to each row
- find values that are far from normal

## percent_rank and cume_dist

Both return a number between 0 and 1:

```sql
SELECT first_name,
       salary,
       rank() OVER w AS rank,
       round(percent_rank() OVER w::numeric, 3) AS percent_rank,
       round(cume_dist() OVER w::numeric, 3) AS cume_dist
FROM employees
WINDOW w AS (ORDER BY salary)
ORDER BY salary, first_name;
```

```text
 first_name |  salary   | rank | percent_rank | cume_dist
------------+-----------+------+--------------+-----------
 Leo        |  38000.00 |    1 |        0.000 |     0.100
 Fatima     |  39500.00 |    2 |        0.111 |     0.200
 Callum     |  42000.00 |    3 |        0.222 |     0.300
 Nina       |  64000.00 |    4 |        0.333 |     0.400
 Amara      |  78000.00 |    5 |        0.444 |     0.600
 Yuki       |  78000.00 |    5 |        0.444 |     0.600
 Tomas      |  95000.00 |    7 |        0.667 |     0.700
 Sofia      | 105000.00 |    8 |        0.778 |     0.800
 Marcus     | 120000.00 |    9 |        0.889 |     0.900
 Priya      | 150000.00 |   10 |        1.000 |     1.000
(10 rows)
```

| Function | Formula | Meaning |
|---|---|---|
| `percent_rank()` | (rank − 1) / (rows − 1) | The share of the *other* rows that are lower. The lowest is 0 |
| `cume_dist()` | Rows up to and including this value / rows | The share of all rows that are at or below this value. The highest is 1 |

Take Yuki and Amara, who both earn 78000. Four of the nine other people earn less, so `percent_rank` is 4/9, or 0.444. Six of ten people earn 78000 or less, so `cume_dist` is 0.6.

The direction of the `ORDER BY` decides what "lower" means. With `ORDER BY salary DESC`, `cume_dist() <= 0.1` selects the top 10%.

If a partition has only one row, `percent_rank` is 0 and `cume_dist` is 1.

## The top 10 or 25 percent

There are several ways to define "the top quarter of the books by price":

```sql
SELECT title,
       price,
       ntile(4) OVER (ORDER BY price DESC, book_id) AS quarter,
       round(cume_dist() OVER (ORDER BY price DESC)::numeric, 3) AS cume_dist
FROM books
ORDER BY price DESC, book_id
LIMIT 5;
```

```text
            title            | price | quarter | cume_dist
-----------------------------+-------+---------+-----------
 Designing Small Systems     | 42.00 |       1 |     0.083
 Data Structures Illustrated | 38.00 |       1 |     0.167
 Queries in Practice         | 34.50 |       1 |     0.250
 The Quiet Algorithm         | 29.00 |       2 |     0.333
 Bread and Salt              | 22.00 |       2 |     0.417
(5 rows)
```

| Method | Selects | With equal values |
|---|---|---|
| `ntile(4) = 1` | A quarter of the *rows*, rounded up | May separate equal values |
| `cume_dist() <= 0.25` | Rows within the first 25% | Keeps equal values together, may return fewer |
| `price >= percentile_cont(0.75)` | Rows at or above a *value* | Keeps equal values together |

For groups of the same size, such as test groups for a mailing, use `ntile`. For a statement about a value, such as "belongs to the most expensive quarter", use one of the others.

> [!NOTE]
> With very few rows these functions say little. In a group of three, the highest is automatically in the "top 34%". Show the number of rows together with the percentage.

## Segments

Marketing teams often divide customers by how recently they ordered, how often, and how much they spent. This is known as **RFM** (recency, frequency, monetary value). With `ntile`, each customer receives a score for each:

```sql
WITH customer_figures AS (
    SELECT o.customer_id,
           max(o.ordered_at)::date AS last_order,
           count(DISTINCT o.order_id) AS orders,
           sum(oi.quantity * oi.unit_price) AS spent
    FROM orders AS o
    JOIN order_items AS oi ON oi.order_id = o.order_id
    WHERE o.status <> 'cancelled'
      AND o.customer_id IS NOT NULL
    GROUP BY o.customer_id
)
SELECT c.first_name,
       f.last_order,
       f.orders,
       f.spent,
       ntile(3) OVER (ORDER BY f.last_order, f.customer_id) AS recency,
       ntile(3) OVER (ORDER BY f.orders, f.customer_id) AS frequency,
       ntile(3) OVER (ORDER BY f.spent, f.customer_id) AS monetary
FROM customer_figures AS f
JOIN customers AS c ON c.customer_id = f.customer_id
ORDER BY f.spent DESC;
```

```text
 first_name | last_order | orders | spent  | recency | frequency | monetary
------------+------------+--------+--------+---------+-----------+----------
 Ben        | 2025-05-06 |      2 | 134.48 |       1 |         3 |        3
 Asha       | 2025-07-04 |      3 |  86.96 |       2 |         3 |        3
 Daniel     | 2025-07-22 |      1 |  81.99 |       3 |         1 |        2
 Grace      | 2025-06-21 |      1 |  76.50 |       2 |         2 |        2
 Farid      | 2025-06-09 |      1 |  62.00 |       2 |         2 |        2
 Hiro       | 2025-07-15 |      1 |  52.75 |       3 |         2 |        1
 Chloe      | 2025-04-03 |      1 |  34.75 |       1 |         1 |        1
 Elena      | 2025-05-28 |      1 |  27.49 |       1 |         1 |        1
(8 rows)
```

A score of 3 is best. Look at the column `frequency`, though. Six of the eight customers have exactly one order, and yet some of them score 1 and others 2. `ntile` has to fill its parts, so it separates equal customers, here by their id. For a column with few different values, fixed limits with `CASE` are fairer.

## A median next to each row

`percentile_cont` is an aggregate, and PostgreSQL does not allow it with `OVER`:

```sql
SELECT first_name, percentile_cont(0.5) WITHIN GROUP (ORDER BY salary) OVER (PARTITION BY department)
FROM employees;
```

```text
ERROR:  OVER is not supported for ordered-set aggregate percentile_cont
LINE 1: SELECT first_name, percentile_cont(0.5) WITHIN GROUP (ORDER ...
                           ^
```

Calculate it per group and join:

```sql
WITH medians AS (
    SELECT department, percentile_cont(0.5) WITHIN GROUP (ORDER BY salary) AS median
    FROM employees
    GROUP BY department
)
SELECT e.first_name, e.department, e.salary, m.median
FROM employees AS e
JOIN medians AS m ON m.department = e.department
WHERE e.department = 'Operations'
ORDER BY e.salary DESC;
```

```text
 first_name | department |  salary   | median
------------+------------+-----------+--------
 Sofia      | Operations | 105000.00 |  42000
 Nina       | Operations |  64000.00 |  42000
 Callum     | Operations |  42000.00 |  42000
 Fatima     | Operations |  39500.00 |  42000
 Leo        | Operations |  38000.00 |  42000
(5 rows)
```

The median, 42000, is far below the average of 57700, because the average is pulled up by one high salary.

## Finding outliers

Which values are unusual? A common measure is the **z-score**: how many standard deviations a value lies from the average. Here are response times in milliseconds, with one that stands out:

```sql
WITH responses (request, ms) AS (
    VALUES (1, 102), (2, 98), (3, 110), (4, 95), (5, 105),
           (6, 99), (7, 480), (8, 101), (9, 97), (10, 104)
),
scored AS (
    SELECT request,
           ms,
           (ms - avg(ms) OVER ()) / nullif(stddev_samp(ms) OVER (), 0) AS z_score
    FROM responses
)
SELECT request, ms, round(z_score, 2) AS z_score
FROM scored
ORDER BY abs(z_score) DESC
LIMIT 3;
```

```text
 request | ms  | z_score
---------+-----+---------
       7 | 480 |    2.84
       4 |  95 |   -0.37
       9 |  97 |   -0.35
(3 rows)
```

Requests other than number 7 are all within half a standard deviation. `nullif` protects against division by zero when all values are equal.

The method has a weakness: an extreme value raises the average and the deviation, and so partly hides itself. With only ten values, the z-score cannot exceed about 2.85, so the often-quoted limit of 3 would never be reached. The **interquartile range** is more robust. It is the distance between the first and third quartile. A value is treated as an outlier if it lies more than 1.5 times that distance below the first or above the third quartile:

```sql
WITH responses (request, ms) AS (
    VALUES (1, 102), (2, 98), (3, 110), (4, 95), (5, 105),
           (6, 99), (7, 480), (8, 101), (9, 97), (10, 104)
),
quartiles AS (
    SELECT percentile_cont(0.25) WITHIN GROUP (ORDER BY ms) AS q1,
           percentile_cont(0.75) WITHIN GROUP (ORDER BY ms) AS q3
    FROM responses
)
SELECT r.request, r.ms, q.q1, q.q3, q.q3 + 1.5 * (q.q3 - q.q1) AS upper_limit
FROM responses AS r
CROSS JOIN quartiles AS q
WHERE r.ms > q.q3 + 1.5 * (q.q3 - q.q1)
   OR r.ms < q.q1 - 1.5 * (q.q3 - q.q1);
```

```text
 request | ms  |  q1   |   q3   | upper_limit
---------+-----+-------+--------+-------------
       7 | 480 | 98.25 | 104.75 |       114.5
(1 row)
```

An outlier is not necessarily an error. Look into it before you remove it.

## Ranking a value that does not exist

`percent_rank` ranks the rows you have. To find out where a *new* value would stand, use the hypothetical-set form from [Module 6](../06-aggregation/06-statistical-and-ordered-set-aggregates.md): `percent_rank(80000) WITHIN GROUP (ORDER BY salary)`.

## Differences in other databases

- `percent_rank`, `cume_dist` and `ntile` are standard, and available in all major systems.
- **SQL Server** and **Oracle** allow `percentile_cont(0.5) WITHIN GROUP (ORDER BY x) OVER (PARTITION BY ...)`, so no join is needed there.
- **MySQL** and **SQLite** have no `percentile_cont` in their standard builds. Number the rows with `row_number` and take the middle one or two.

## Common mistakes

- **Confusing `percent_rank` with "percent of the total".** The first is about position, the second about amount.
- **Using `ntile` for values with many ties.**
- **Sorting in the wrong direction**, so that the "top 10%" are the lowest.
- **Forgetting the cast.** Both functions return `double precision`, and `round(x, 3)` needs `numeric`.
- **Applying percentages to tiny groups.**

## Interview questions

<details>
<summary><strong>1. What is the difference between <code>percent_rank</code> and <code>cume_dist</code>?</strong></summary>

`percent_rank` is (rank − 1) / (rows − 1), the share of the other rows that come before. It starts at 0. `cume_dist` is the number of rows up to and including the current value, divided by all rows. It ends at 1 and is never 0.

</details>

<details>
<summary><strong>2. How do you select the top 10% of customers by revenue?</strong></summary>

Calculate the revenue per customer in a CTE, then `cume_dist() OVER (ORDER BY revenue DESC)` and filter on `<= 0.1`, or `ntile(10)` and take part 1. `ntile` gives a fixed number of rows but may separate equal customers. Clarify whether "10%" refers to customers or to revenue. For the latter, use a running share.

</details>

<details>
<summary><strong>3. How do you calculate the median without <code>percentile_cont</code>?</strong></summary>

Number the rows with `row_number() OVER (ORDER BY x)` and count them with `count(*) OVER ()`. Then average the rows whose number is `(n + 1) / 2` or `(n + 2) / 2`, using integer division. This handles odd and even counts.

</details>

<details>
<summary><strong>4. How would you detect unusual values in SQL?</strong></summary>

With a z-score, using `avg` and `stddev_samp` as window functions, if the values are roughly normal and numerous. For skewed data or small samples, use quartiles and 1.5 times the interquartile range, since they are hardly affected by the outliers themselves. For time series, compare with a moving average of the preceding days.

</details>

## Exercises

**1.** For each book, calculate the percentage of the other books that are cheaper. Show the three most expensive.

<details>
<summary>Show answer</summary>

```sql
SELECT title,
       price,
       round(100 * percent_rank() OVER (ORDER BY price)::numeric, 1) AS percent_cheaper
FROM books
ORDER BY price DESC
LIMIT 3;
```

```text
            title            | price | percent_cheaper
-----------------------------+-------+-----------------
 Designing Small Systems     | 42.00 |           100.0
 Data Structures Illustrated | 38.00 |            90.9
 Queries in Practice         | 34.50 |            81.8
(3 rows)
```

`LIMIT` is applied after the window function, so the percentage refers to all books.

</details>

**2.** Classify orders by value as "small" (lowest third), "medium" and "large" (highest third), and show the number and total value of each class. Leave out cancelled orders.

<details>
<summary>Show answer</summary>

```sql
WITH order_values AS (
    SELECT o.order_id, sum(oi.quantity * oi.unit_price) AS value
    FROM orders AS o
    JOIN order_items AS oi ON oi.order_id = o.order_id
    WHERE o.status <> 'cancelled'
    GROUP BY o.order_id
),
classified AS (
    SELECT order_id, value, ntile(3) OVER (ORDER BY value, order_id) AS part
    FROM order_values
)
SELECT CASE part WHEN 1 THEN 'small' WHEN 2 THEN 'medium' ELSE 'large' END AS class,
       count(*) AS orders,
       sum(value) AS total
FROM classified
GROUP BY part
ORDER BY part;
```

```text
 class  | orders | total
--------+--------+--------
 small  |      5 | 103.46
 medium |      4 | 172.48
 large  |      4 | 312.97
(3 rows)
```

</details>

**3.** Calculate the median price of all books with `row_number` and `count`, as in interview question 3, and compare it with `percentile_cont`.

<details>
<summary>Show answer</summary>

```sql
WITH numbered AS (
    SELECT price,
           row_number() OVER (ORDER BY price) AS position,
           count(*) OVER () AS n
    FROM books
)
SELECT avg(price)::numeric(10, 2) AS median,
       (SELECT percentile_cont(0.5) WITHIN GROUP (ORDER BY price) FROM books) AS with_percentile_cont
FROM numbered
WHERE position IN ((n + 1) / 2, (n + 2) / 2);
```

```text
 median | with_percentile_cont
--------+----------------------
  18.00 |                   18
(1 row)
```

With 12 books, these are positions 6 and 7.

</details>

## Summary

- `percent_rank` and `cume_dist` express a position as a number from 0 to 1.
- `ntile` makes parts of equal size, and may separate equal values.
- For a median per row, calculate it per group and join.
- For outliers, use the z-score with many values, and quartiles with few or skewed ones.

---

Previous: [Running Totals and Moving Averages](05-running-totals-and-moving-averages.md) | [Module 9 contents](README.md) | Next: [Top N per Group](../10-query-patterns/01-top-n-per-group.md)
