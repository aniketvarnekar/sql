# LAG, LEAD and Value Functions

Previous: [Ranking Functions](02-ranking-functions.md) | [Module 9 contents](README.md) | Next: [Window Frames](04-window-frames.md)

"How much more than last month?" "How long since the previous order?" Such questions compare a row with its neighbour. SQL rows have no natural neighbours, but a window with an order gives them some. The functions in this chapter fetch a value from another row of the window.

**You will learn to:**

- compare a row with the one before or after it
- calculate changes and gaps between events
- use the first or last value of a group, and avoid the trap in `last_value`
- fill gaps with the last known value

## lag and lead

![lag moves the values down by one row, and lead moves them up.](images/lag-and-lead.svg)

*Figure 1. Each row receives a value from its neighbour.*

`lag(x)` returns `x` from the previous row, and `lead(x)` from the next one. Sales per month, with the change from the month before:

```sql
\pset null '(null)'
WITH monthly AS (
    SELECT to_char(o.ordered_at AT TIME ZONE 'UTC', 'YYYY-MM') AS month,
           sum(oi.quantity * oi.unit_price) AS sales
    FROM orders AS o
    JOIN order_items AS oi ON oi.order_id = o.order_id
    WHERE o.status <> 'cancelled'
    GROUP BY month
)
SELECT month,
       sales,
       lag(sales) OVER (ORDER BY month) AS previous,
       sales - lag(sales) OVER (ORDER BY month) AS change,
       round(100 * (sales / lag(sales) OVER (ORDER BY month) - 1), 1) AS percent
FROM monthly
ORDER BY month;
```

```text
Null display is "(null)".
  month  | sales  | previous | change | percent
---------+--------+----------+--------+---------
 2025-03 | 110.96 |   (null) | (null) |  (null)
 2025-04 |  34.75 |   110.96 | -76.21 |   -68.7
 2025-05 | 141.97 |    34.75 | 107.22 |   308.5
 2025-06 | 138.50 |   141.97 |  -3.47 |    -2.4
 2025-07 | 162.73 |   138.50 |  24.23 |    17.5
(5 rows)
```

The first month has no predecessor, so the result is `NULL`, and so is everything calculated from it. That is honest: no comparison is possible. If the previous value could be 0, protect the division with `nullif(..., 0)`.

Both functions accept two more arguments, the distance and a default value:

```sql
SELECT n,
       lag(n, 2) OVER (ORDER BY n) AS two_before,
       lead(n, 1, 0) OVER (ORDER BY n) AS next_or_zero
FROM generate_series(1, 4) AS n;
```

```text
 n | two_before | next_or_zero
---+------------+--------------
 1 |            |            2
 2 |            |            3
 3 |          1 |            4
 4 |          2 |            0
(4 rows)
```

With monthly data, `lag(sales, 12)` gives the same month of the previous year.

> [!WARNING]
> `lag` returns the previous *row*, not the previous *month*. If a month has no sales, and therefore no row, the comparison silently skips it. Create the complete series first, with `generate_series` and a left join.

## Time between events

How many days passed between the orders of a customer?

```sql
\pset null '(null)'
SELECT customer_id,
       order_id,
       ordered_at::date AS day,
       ordered_at::date
           - lag(ordered_at::date) OVER (PARTITION BY customer_id ORDER BY ordered_at) AS days_since_last
FROM orders
WHERE customer_id IN (1, 2, 4)
ORDER BY customer_id, ordered_at;
```

```text
Null display is "(null)".
 customer_id | order_id |    day     | days_since_last
-------------+----------+------------+-----------------
           1 |        1 | 2025-03-02 |          (null)
           1 |        3 | 2025-03-20 |              18
           1 |       11 | 2025-07-04 |             106
           2 |        2 | 2025-03-05 |          (null)
           2 |        6 | 2025-05-06 |              62
           4 |        5 | 2025-04-11 |          (null)
           4 |       14 | 2025-07-22 |             102
(7 rows)
```

`PARTITION BY` is essential here. Without it, the first order of one customer would be compared with the last order of another.

The same technique recognises sessions, meaning visits separated by more than 30 minutes, and gaps in a series of numbers. [Module 10](../10-query-patterns/03-gaps-and-islands.md) builds on it.

## Finding changes

Compare a value with the previous one to find the rows where something *changed*. When did a price go up or down?

```sql
SELECT b.title, p.valid_from, p.previous_price, p.price
FROM (
    SELECT book_id,
           valid_from,
           price,
           lag(price) OVER (PARTITION BY book_id ORDER BY valid_from) AS previous_price
    FROM price_history
) AS p
JOIN books AS b ON b.book_id = p.book_id
WHERE p.price <> p.previous_price
ORDER BY p.valid_from;
```

```text
        title        | valid_from | previous_price | price
---------------------+------------+----------------+-------
 The Glass Orchard   | 2025-03-01 |          14.99 | 12.99
 Queries in Practice | 2025-04-01 |          29.99 | 34.50
 Bread and Salt      | 2025-05-01 |          24.00 | 22.00
(3 rows)
```

For the first price of a book, `previous_price` is `NULL`, the comparison is unknown, and the row is left out, as intended. If a column can contain `NULL`, use `IS DISTINCT FROM` to detect changes to or from `NULL`, and treat the first row separately.

## first_value and last_value

`first_value(x)` returns `x` from the first row of the window. How much more or less does each engineer earn than the first person hired in the department?

```sql
SELECT first_name,
       hired_on,
       salary,
       first_value(first_name) OVER w AS first_hired,
       salary - first_value(salary) OVER w AS difference
FROM employees
WHERE department = 'Engineering'
WINDOW w AS (PARTITION BY department ORDER BY hired_on)
ORDER BY hired_on;
```

```text
 first_name |  hired_on  |  salary   | first_hired | difference
------------+------------+-----------+-------------+------------
 Marcus     | 2019-06-17 | 120000.00 | Marcus      |       0.00
 Tomas      | 2020-09-01 |  95000.00 | Marcus      |  -25000.00
 Yuki       | 2022-03-14 |  78000.00 | Marcus      |  -42000.00
 Amara      | 2023-05-08 |  78000.00 | Marcus      |  -42000.00
(4 rows)
```

Unlike `min` or `max`, `first_value` can return a *different* column from the one that sets the order: here the name of the person with the earliest date.

### The trap in last_value

`last_value` seems to be the counterpart, but look at the result:

```sql
SELECT first_name,
       hired_on,
       last_value(first_name) OVER (ORDER BY hired_on) AS wrong,
       last_value(first_name) OVER (
           ORDER BY hired_on
           ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING
       ) AS last_hired
FROM employees
WHERE department = 'Engineering'
ORDER BY hired_on;
```

```text
 first_name |  hired_on  | wrong  | last_hired
------------+------------+--------+------------
 Marcus     | 2019-06-17 | Marcus | Amara
 Tomas      | 2020-09-01 | Tomas  | Amara
 Yuki       | 2022-03-14 | Yuki   | Amara
 Amara      | 2023-05-08 | Amara  | Amara
(4 rows)
```

With an `ORDER BY`, the window reaches only *up to the current row* by default. The last row of that range is the current row itself. Either extend the frame as in the last column, or, more simply, reverse the order and use `first_value`:

`first_value(first_name) OVER (ORDER BY hired_on DESC)`

The next chapter explains frames in detail. `lag`, `lead` and the ranking functions ignore the frame, so they are not affected.

`nth_value(x, n)` returns the value from the *n*-th row. It depends on the frame as well, and gives `NULL` as long as the frame has fewer than *n* rows.

## Filling gaps with the last known value

A sensor reports only when its value changes. The rows in between are empty, but you want to see the value that was valid at the time. PostgreSQL 18 has no option to skip `NULL`s in `lag`, so this takes two steps:

```sql
\pset null '(null)'
WITH readings (minute, temperature) AS (
    VALUES (1, 20.5), (2, NULL), (3, NULL), (4, 21.0), (5, NULL)
),
grouped AS (
    SELECT minute,
           temperature,
           count(temperature) OVER (ORDER BY minute) AS block
    FROM readings
)
SELECT minute,
       temperature,
       block,
       max(temperature) OVER (PARTITION BY block) AS filled
FROM grouped
ORDER BY minute;
```

```text
Null display is "(null)".
 minute | temperature | block | filled
--------+-------------+-------+--------
      1 |        20.5 |     1 |   20.5
      2 |      (null) |     1 |   20.5
      3 |      (null) |     1 |   20.5
      4 |        21.0 |     2 |   21.0
      5 |      (null) |     2 |   21.0
(5 rows)
```

`count(temperature)` counts only known values, so the running count goes up with each new reading and stays the same for the empty rows after it. Each `block` therefore has exactly one known value, and `max` passes it on to the whole block.

## Differences in other databases

- `lag`, `lead`, `first_value` and `last_value` are available in all major systems, and the trap in `last_value` is the same everywhere.
- **Oracle**, **SQL Server** (from 2022), **Snowflake** and **BigQuery** support `IGNORE NULLS`, so a gap can be filled with `last_value(x IGNORE NULLS)` or, depending on the system, `last_value(x) IGNORE NULLS`.
- **SQL Server** has no `nth_value`.

## Common mistakes

- **Leaving out `PARTITION BY`** and comparing with somebody else's row.
- **Assuming that the previous row is the previous day or month.**
- **Using `last_value` with the default frame.**
- **Replacing the first `NULL` with 0.** The change then looks as if the value had started from nothing.
- **An order that is not unique**, which makes the "previous" row arbitrary.

## Interview questions

<details>
<summary><strong>1. What do <code>lag</code> and <code>lead</code> do?</strong></summary>

They return a value from an earlier or later row of the same partition, in the order given in `OVER`. Optional arguments set the distance (1 by default) and the value used if there is no such row (`NULL` by default). Typical uses are changes over time and the time between events.

</details>

<details>
<summary><strong>2. How do you calculate month-over-month growth?</strong></summary>

Aggregate by month, then calculate `sales / lag(sales) OVER (ORDER BY month) - 1`. Make sure that every month has a row, and protect against division by zero with `nullif`.

</details>

<details>
<summary><strong>3. Why does <code>last_value</code> often return the value of the current row?</strong></summary>

Because the default frame with an `ORDER BY` ends at the current row, or rather at the last row equal to it in the order. Specify `ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING`, or use `first_value` with the opposite order.

</details>

<details>
<summary><strong>4. Find customers who placed two orders within seven days.</strong></summary>

Calculate `ordered_at - lag(ordered_at) OVER (PARTITION BY customer_id ORDER BY ordered_at)` in a CTE. Then select the distinct customers for which this is at most `interval '7 days'`. This needs one pass, while a self join would compare all pairs of a customer's orders.

</details>

## Exercises

**1.** Show each engineer with the name of the person hired before them in the department, or "first" if there was nobody.

<details>
<summary>Show answer</summary>

```sql
SELECT first_name,
       hired_on,
       lag(first_name, 1, 'first') OVER (ORDER BY hired_on, employee_id) AS hired_after
FROM employees
WHERE department = 'Engineering'
ORDER BY hired_on;
```

```text
 first_name |  hired_on  | hired_after
------------+------------+-------------
 Marcus     | 2019-06-17 | first
 Tomas      | 2020-09-01 | Marcus
 Yuki       | 2022-03-14 | Tomas
 Amara      | 2023-05-08 | Yuki
(4 rows)
```

</details>

**2.** What is the average number of days between two orders of the same customer?

<details>
<summary>Show answer</summary>

```sql
WITH gaps AS (
    SELECT ordered_at::date
               - lag(ordered_at::date) OVER (PARTITION BY customer_id ORDER BY ordered_at) AS days
    FROM orders
    WHERE customer_id IS NOT NULL
)
SELECT count(days) AS gaps, round(avg(days), 1) AS average_days
FROM gaps;
```

```text
 gaps | average_days
------+--------------
    4 |         72.0
(1 row)
```

`count` and `avg` skip the `NULL` of each customer's first order. Without the condition, the guest orders would form a partition and be treated as one customer.

</details>

**3.** The table `price_history` stores `valid_to`. Show that it can be derived: calculate it with `lead` for books 2 and 6, next to the stored value.

<details>
<summary>Show answer</summary>

```sql
\pset null '(null)'
SELECT book_id,
       valid_from,
       valid_to,
       lead(valid_from) OVER (PARTITION BY book_id ORDER BY valid_from) AS calculated
FROM price_history
WHERE book_id IN (2, 6)
ORDER BY book_id, valid_from;
```

```text
Null display is "(null)".
 book_id | valid_from |  valid_to  | calculated
---------+------------+------------+------------
       2 | 2025-01-01 | 2025-04-01 | 2025-04-01
       2 | 2025-04-01 | (null)     | (null)
       6 | 2025-01-01 | 2025-05-01 | 2025-05-01
       6 | 2025-05-01 | (null)     | (null)
(4 rows)
```

The end of each period is the start of the next. [Module 13](../13-data-modelling/07-history-auditing-and-soft-deletes.md#should-valid_to-be-stored) discusses whether to store such values.

</details>

## Summary

- `lag` and `lead` fetch a value from the row before or after.
- Always check three things: the partition, a unique order, and missing rows.
- `first_value` works as expected. `last_value` needs a full frame.
- A running `count` marks blocks, which lets you carry the last known value forward.

---

Previous: [Ranking Functions](02-ranking-functions.md) | [Module 9 contents](README.md) | Next: [Window Frames](04-window-frames.md)
