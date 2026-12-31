# Grouping Sets, ROLLUP and CUBE

Previous: [FILTER and Conditional Aggregation](04-filter-and-conditional-aggregation.md) | [Module 6 contents](README.md) | Next: [Statistical and Ordered-Set Aggregates](06-statistical-and-ordered-set-aggregates.md)

Reports often need totals at several levels: each department, each job within it, and the whole company at the bottom. A plain `GROUP BY` has only one level. `GROUPING SETS`, and its short forms `ROLLUP` and `CUBE`, calculate several levels in one query.

**You will learn to:**

- add subtotals and a grand total to a report
- choose between `ROLLUP`, `CUBE` and explicit grouping sets
- tell a subtotal row from a row with a missing value

## Subtotals with ROLLUP

`ROLLUP (a, b)` groups by `a, b`, then by `a` alone, then by nothing:

```sql
\pset null ''
SELECT department, job_title, count(*) AS employees, sum(salary) AS salaries
FROM employees
WHERE department <> 'Executive'
GROUP BY ROLLUP (department, job_title)
ORDER BY department NULLS LAST, job_title NULLS LAST;
```

```text
Null display is "".
 department  |      job_title      | employees | salaries
-------------+---------------------+-----------+-----------
 Engineering | Developer           |         2 | 156000.00
 Engineering | Head of Engineering |         1 | 120000.00
 Engineering | Senior Developer    |         1 |  95000.00
 Engineering |                     |         4 | 371000.00
 Operations  | Head of Operations  |         1 | 105000.00
 Operations  | Support Agent       |         1 |  42000.00
 Operations  | Warehouse Assistant |         2 |  77500.00
 Operations  | Warehouse Manager   |         1 |  64000.00
 Operations  |                     |         5 | 288500.00
             |                     |         9 | 659500.00
(10 rows)
```

Rows with an empty `job_title` are the subtotals of a department. The last row, with both columns empty, is the grand total.

`ROLLUP` removes columns from right to left, so it suits a **hierarchy**: year, month, day, or country, region, city. The order of the columns matters. `ROLLUP (job_title, department)` would give subtotals per job title.

## All combinations with CUBE

`CUBE (a, b)` calculates every combination: `a, b`, then `a`, then `b`, then the grand total:

```sql
SELECT method, status, count(*) AS payments, sum(amount) AS total
FROM payments
GROUP BY CUBE (method, status)
ORDER BY method NULLS LAST, status NULLS LAST;
```

```text
    method     |  status  | payments | total
---------------+----------+----------+--------
 bank_transfer | paid     |        1 |  27.49
 bank_transfer |          |        1 |  27.49
 card          | failed   |        2 | 102.47
 card          | paid     |        7 | 353.46
 card          | refunded |        1 |  38.00
 card          |          |       10 | 493.93
 wallet        | paid     |        4 | 115.98
 wallet        |          |        4 | 115.98
               | failed   |        2 | 102.47
               | paid     |       12 | 496.93
               | refunded |        1 |  38.00
               |          |       15 | 637.40
(12 rows)
```

Laid out as a cross table, the difference between the two becomes clear:

![A cross table of payments by method and status. ROLLUP adds the row totals and the grand total. CUBE also adds the column totals.](images/rollup-and-cube.svg)

*Figure 1. Which totals each form adds.*

`CUBE` suits independent categories, such as method and status, neither of which contains the other. The number of combinations doubles with every column: 3 columns give 8 groupings, and 6 give 64. Use it sparingly.

## Naming the levels with GROUPING SETS

`ROLLUP` and `CUBE` are short forms. `GROUPING SETS` lists exactly the levels you want:

```sql
SELECT method, status, sum(amount) AS total
FROM payments
GROUP BY GROUPING SETS ((method), (status), ())
ORDER BY method NULLS LAST, status NULLS LAST;
```

```text
    method     |  status  | total
---------------+----------+--------
 bank_transfer |          |  27.49
 card          |          | 493.93
 wallet        |          | 115.98
               | failed   | 102.47
               | paid     | 496.93
               | refunded |  38.00
               |          | 637.40
(7 rows)
```

This gives the totals per method, the totals per status, and the grand total, `()`, without the detailed combinations.

| Short form | Means |
|---|---|
| `ROLLUP (a, b, c)` | `GROUPING SETS ((a, b, c), (a, b), (a), ())` |
| `CUBE (a, b)` | `GROUPING SETS ((a, b), (a), (b), ())` |
| `GROUP BY a, ROLLUP (b)` | `GROUPING SETS ((a, b), (a))`: subtotals, but no grand total |

You could get the same result by joining several queries with `UNION ALL`. Grouping sets are shorter, guarantee that all levels use the same filter, and usually read the table only once.

## Which NULL is it?

Subtotal rows show `NULL` in the columns that were left out. If the data itself contains `NULL`, the two look the same. Two customers have no city:

```sql
\pset null '(null)'
SELECT city, count(*) AS customers
FROM customers
WHERE city IS NULL OR city IN ('London', 'Paris')
GROUP BY ROLLUP (city)
ORDER BY city, customers;
```

```text
Null display is "(null)".
  city  | customers
--------+-----------
 London |         2
 Paris  |         1
 (null) |         2
 (null) |         5
(4 rows)
```

One of the last two rows means "city unknown", and the other "all cities". The function `grouping()` tells them apart. It returns 1 if the column was left out of this row's grouping, and 0 if not:

```sql
SELECT CASE
           WHEN grouping(city) = 1 THEN 'All cities'
           ELSE coalesce(city, 'Unknown')
       END AS city,
       count(*) AS customers
FROM customers
WHERE city IS NULL OR city IN ('London', 'Paris')
GROUP BY ROLLUP (city)
ORDER BY grouping(city), customers.city;
```

```text
    city    | customers
------------+-----------
 London     |         2
 Paris      |         1
 Unknown    |         2
 All cities |         5
(4 rows)
```

It is also the reliable way to put totals last: `ORDER BY grouping(city), city`. A common shortcut, `coalesce(city, 'All cities')`, labels *both* rows as totals. It is only safe for columns that are `NOT NULL`.

(The query sorts by `customers.city`, the column of the table, because `city` alone would refer to the calculated alias.)

With several arguments, `grouping(a, b)` returns a single number that identifies the level: 0 for full detail, 1 if `b` was left out, 2 if `a` was, and 3 for both. You can use it to keep only certain levels, as in `HAVING grouping(a, b) IN (0, 3)`.

## A complete report

Here are the monthly sales of delivered and shipped orders, with a total:

```sql
SELECT CASE
           WHEN grouping(month) = 1 THEN 'Total'
           ELSE to_char(month, 'YYYY-MM')
       END AS period,
       count(DISTINCT order_id) AS orders,
       sum(quantity) AS copies,
       sum(quantity * unit_price) AS sales
FROM (
    SELECT date_trunc('month', o.ordered_at AT TIME ZONE 'UTC') AS month,
           o.order_id, oi.quantity, oi.unit_price
    FROM orders AS o
    JOIN order_items AS oi ON oi.order_id = o.order_id
    WHERE o.status IN ('delivered', 'shipped')
) AS s
GROUP BY ROLLUP (month)
ORDER BY grouping(month), month;
```

```text
 period  | orders | copies | sales
---------+--------+--------+--------
 2025-03 |      3 |      5 | 110.96
 2025-04 |      1 |      2 |  34.75
 2025-05 |      3 |      7 | 141.97
 2025-06 |      2 |      5 | 138.50
 2025-07 |      2 |      4 |  70.75
 Total   |     11 |     23 | 496.93
(6 rows)
```

The total of 496.93 equals the sum of all successful payments, a reassuring check. The total row is calculated from the rows themselves and not by adding up the lines above. That matters for `count(DISTINCT ...)` and `avg`, whose totals are not the sum of the parts.

> [!WARNING]
> A result with subtotals mixes levels. If somebody adds up the column in a spreadsheet, everything is counted twice or more. Mark total rows clearly, and leave them out of data that other programs will process.

## Should the database do this?

Subtotals are partly a matter of presentation. If a report tool or your application already receives the detailed rows, it can add them up. Let the database do it when the detail is too large to transfer, when the total is not a simple sum, or when several consumers need the same result.

## Differences in other databases

- **SQL Server, Oracle, Snowflake and BigQuery** support `ROLLUP`, `CUBE` and `GROUPING SETS`.
- **MySQL** has `GROUP BY a, b WITH ROLLUP`, but not `CUBE` or `GROUPING SETS`.
- **SQLite** has none of them. Use `UNION ALL`.

## Common mistakes

- **Labelling totals with `coalesce` when the column can be `NULL`.**
- **Listing the columns of `ROLLUP` in the wrong order.**
- **Using `CUBE` with many columns.**
- **Adding up a result that already contains totals.**
- **Expecting totals at the bottom without `ORDER BY grouping(...)`.**

## Interview questions

<details>
<summary><strong>1. What is the difference between <code>ROLLUP</code> and <code>CUBE</code>?</strong></summary>

`ROLLUP (a, b)` produces the groupings `(a, b)`, `(a)` and `()`, dropping columns from the right, which suits hierarchies. `CUBE (a, b)` produces all combinations, so `(b)` as well. For *n* columns, `ROLLUP` has *n* + 1 groupings and `CUBE` has 2ⁿ.

</details>

<details>
<summary><strong>2. How do you distinguish a subtotal row from a row whose value is <code>NULL</code>?</strong></summary>

With `grouping(column)`. It returns 1 when the column is not part of the current grouping, which means the row is a subtotal, and 0 when the value comes from the data.

</details>

<details>
<summary><strong>3. How would you produce the same result without grouping sets?</strong></summary>

One `GROUP BY` query per level, combined with `UNION ALL`, with `NULL` in place of the missing columns. It is longer, reads the table once per level, and the filters have to be kept identical. Grouping sets avoid all three problems.

</details>

## Exercises

**1.** Show the number of books per publication year, with a total, for 2020 and later. Label the total.

<details>
<summary>Show answer</summary>

```sql
SELECT CASE WHEN grouping(published_year) = 1 THEN 'Total'
            ELSE published_year::text END AS year,
       count(*) AS books
FROM books
WHERE published_year >= 2020
GROUP BY ROLLUP (published_year)
ORDER BY grouping(published_year), published_year;
```

```text
 year  | books
-------+-------
 2020  |     2
 2021  |     2
 2022  |     1
 2023  |     1
 2024  |     1
 2025  |     1
 Total |     8
(7 rows)
```

</details>

**2.** How many groupings do these produce: (a) `ROLLUP (year, month, day)`, (b) `CUBE (country, device, plan)`, (c) `GROUP BY country, ROLLUP (year, month)`?

<details>
<summary>Show answer</summary>

(a) 4: day, month, year and the grand total. (b) 2³ = 8. (c) 3: `(country, year, month)`, `(country, year)` and `(country)`. Because `country` stands outside the `ROLLUP`, it is part of every grouping, and there is no grand total.

</details>

**3.** Show the average salary per department and for the whole company in one result. Is the last figure the average of those above it?

<details>
<summary>Show answer</summary>

```sql
SELECT CASE WHEN grouping(department) = 1 THEN 'Company' ELSE department END AS department,
       round(avg(salary)) AS average_salary
FROM employees
GROUP BY ROLLUP (department)
ORDER BY grouping(employees.department), employees.department;
```

```text
 department  | average_salary
-------------+----------------
 Engineering |          92750
 Executive   |         150000
 Operations  |          57700
 Company     |          80950
(4 rows)
```

No. It is calculated from all ten salaries, so it is the correct average. The mean of the three figures above would be 100,150.

</details>

## Summary

- `ROLLUP` adds subtotals along a hierarchy, plus a grand total.
- `CUBE` adds totals for every combination of columns.
- `GROUPING SETS` lists the levels explicitly.
- Use `grouping()` to recognise, label and sort total rows.
- Totals are calculated from the original rows, so averages and distinct counts are right.

---

Previous: [FILTER and Conditional Aggregation](04-filter-and-conditional-aggregation.md) | [Module 6 contents](README.md) | Next: [Statistical and Ordered-Set Aggregates](06-statistical-and-ordered-set-aggregates.md)
