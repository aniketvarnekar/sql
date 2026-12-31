# Running Totals and Moving Averages

Previous: [Window Frames](04-window-frames.md) | [Module 9 contents](README.md) | Next: [Distribution Functions](06-distribution-functions.md)

Account balances, sales for the year so far, a smoothed curve in a dashboard: these are the most frequent reports built with window functions. The previous chapter gave you the syntax. This one applies it to real tasks, with the details that decide whether the numbers are right.

**You will learn to:**

- calculate running totals and balances
- restart a total for each month or customer
- smooth a series with a moving average
- find the few items that make up most of the total

## Running totals

The value of all orders so far:

```sql
WITH order_values AS (
    SELECT o.order_id, o.ordered_at, sum(oi.quantity * oi.unit_price) AS value
    FROM orders AS o
    JOIN order_items AS oi ON oi.order_id = o.order_id
    WHERE o.status <> 'cancelled'
    GROUP BY o.order_id
)
SELECT order_id,
       ordered_at::date AS day,
       value,
       sum(value) OVER (ORDER BY ordered_at, order_id ROWS UNBOUNDED PRECEDING) AS running_total
FROM order_values
ORDER BY ordered_at, order_id
LIMIT 6;
```

```text
 order_id |    day     | value | running_total
----------+------------+-------+---------------
        1 | 2025-03-02 | 42.98 |         42.98
        2 | 2025-03-05 | 42.00 |         84.98
        3 | 2025-03-20 | 25.98 |        110.96
        4 | 2025-04-03 | 34.75 |        145.71
        6 | 2025-05-06 | 92.48 |        238.19
        7 | 2025-05-14 | 22.00 |        260.19
(6 rows)
```

Three details make this dependable:

1. The CTE brings the data to **one row per order** first.
2. The order is unique, thanks to `order_id`.
3. The frame is written out as `ROWS`, for the reason explained in [Window Frames](04-window-frames.md).

### Restarting for each period

Put the period into `PARTITION BY`, and the total starts again:

```sql
WITH order_values AS (
    SELECT o.order_id,
           o.ordered_at,
           to_char(o.ordered_at AT TIME ZONE 'UTC', 'YYYY-MM') AS month,
           sum(oi.quantity * oi.unit_price) AS value
    FROM orders AS o
    JOIN order_items AS oi ON oi.order_id = o.order_id
    WHERE o.status <> 'cancelled'
    GROUP BY o.order_id
)
SELECT month,
       order_id,
       value,
       sum(value) OVER (PARTITION BY month ORDER BY ordered_at, order_id ROWS UNBOUNDED PRECEDING) AS month_to_date
FROM order_values
WHERE month IN ('2025-05', '2025-06')
ORDER BY ordered_at, order_id;
```

```text
  month  | order_id | value | month_to_date
---------+----------+-------+---------------
 2025-05 |        6 | 92.48 |         92.48
 2025-05 |        7 | 22.00 |        114.48
 2025-05 |        8 | 27.49 |        141.97
 2025-06 |        9 | 62.00 |         62.00
 2025-06 |       10 | 76.50 |        138.50
(5 rows)
```

The same technique gives sales for the year to date (`PARTITION BY` year) or the spending of each customer over time (`PARTITION BY customer_id`).

## Balances

If every change is recorded as a positive or negative amount, the balance is the running sum. The stock of book 3 after each movement:

```sql
SELECT moved_at::date AS day,
       reason,
       change,
       sum(change) OVER (ORDER BY moved_at, movement_id ROWS UNBOUNDED PRECEDING) AS stock_after
FROM stock_movements
WHERE book_id = 3
ORDER BY moved_at, movement_id;
```

```text
    day     |  reason  | change | stock_after
------------+----------+--------+-------------
 2025-01-01 | purchase |     16 |          16
 2025-04-03 | sale     |     -1 |          15
 2025-07-04 | sale     |     -1 |          14
 2025-07-15 | sale     |     -2 |          12
(4 rows)
```

The last balance must match the stock stored in `books`, which makes this a useful check:

```sql
SELECT count(*) AS books_checked,
       count(*) FILTER (WHERE b.stock = m.balance) AS correct
FROM books AS b
JOIN (
    SELECT book_id, sum(change) AS balance
    FROM stock_movements
    GROUP BY book_id
) AS m ON m.book_id = b.book_id;
```

```text
 books_checked | correct
---------------+---------
            12 |      12
(1 row)
```

Bank accounts work in the same way. To find the moment at which a balance became negative, put the running sum into a CTE, filter on `balance < 0`, and take the first row.

## Moving averages

Daily figures jump up and down. A **moving average** replaces each value with the average of the last few, so that the trend becomes visible:

```sql
WITH visits (day, visitors) AS (
    VALUES (date '2025-06-02', 120), (date '2025-06-03', 90), (date '2025-06-04', 150),
           (date '2025-06-05', 60), (date '2025-06-06', 180), (date '2025-06-07', 120)
)
SELECT day,
       visitors,
       round(avg(visitors) OVER w, 1) AS average_3_days,
       count(*) OVER w AS days_included
FROM visits
WINDOW w AS (ORDER BY day ROWS 2 PRECEDING)
ORDER BY day;
```

```text
    day     | visitors | average_3_days | days_included
------------+----------+----------------+---------------
 2025-06-02 |      120 |          120.0 |             1
 2025-06-03 |       90 |          105.0 |             2
 2025-06-04 |      150 |          120.0 |             3
 2025-06-05 |       60 |          100.0 |             3
 2025-06-06 |      180 |          130.0 |             3
 2025-06-07 |      120 |          120.0 |             3
(6 rows)
```

The first two averages are based on fewer than three days, so they are less smooth than the rest. If that would mislead the reader, hide them:

`CASE WHEN count(*) OVER w = 3 THEN avg(visitors) OVER w END`

A few points to decide:

- **Length.** A longer window is smoother, but reacts later. For daily data, seven days is a natural choice, because it always contains each weekday once.
- **Trailing or centred.** `ROWS 6 PRECEDING` uses only the past, and is right for current reports. `ROWS BETWEEN 3 PRECEDING AND 3 FOLLOWING` follows the curve better, but needs values from the future.
- **Gaps.** If days can be missing, `ROWS` covers too long a period. Fill the gaps or use `RANGE`.

### Missing days are zeros

Is a missing day unknown, or zero? For sales, a day without rows means *zero sales*, and that zero belongs in the average. `RANGE` does not help with this, because it averages only the days that exist. Add the missing days with a calendar:

```sql
WITH daily AS (
    SELECT d.day::date AS day,
           count(o.order_id) AS orders
    FROM generate_series(date '2025-07-12', '2025-07-22', '1 day') AS d (day)
    LEFT JOIN orders AS o ON (o.ordered_at AT TIME ZONE 'UTC')::date = d.day::date
    GROUP BY d.day
),
averages AS (
    SELECT day,
           orders,
           round(avg(orders) OVER (ORDER BY day ROWS 6 PRECEDING), 2) AS average_7_days
    FROM daily
)
SELECT day, orders, average_7_days
FROM averages
WHERE day >= '2025-07-18'
ORDER BY day;
```

```text
    day     | orders | average_7_days
------------+--------+----------------
 2025-07-18 |      0 |           0.14
 2025-07-19 |      1 |           0.29
 2025-07-20 |      0 |           0.29
 2025-07-21 |      0 |           0.29
 2025-07-22 |      1 |           0.29
(5 rows)
```

Two details are easy to miss. The calendar begins six days *before* the first day shown, so that even the first average covers a full week. And the filter on the displayed days is in the outer query, because a filter in the CTE would remove the rows that the average needs.

> [!WARNING]
> Do not average averages. A weekly average rating is not the average of seven daily averages, since the days have different numbers of ratings. Divide the sum of the last seven days by their count: `1.0 * sum(total) OVER w / sum(number) OVER w`.

## Share of the total so far

Which books bring in most of the revenue? Sort them by revenue, and calculate the running share:

```sql
WITH book_sales AS (
    SELECT b.book_id, b.title, sum(oi.quantity * oi.unit_price) AS sales
    FROM order_items AS oi
    JOIN orders AS o ON o.order_id = oi.order_id
    JOIN books AS b ON b.book_id = oi.book_id
    WHERE o.status <> 'cancelled'
    GROUP BY b.book_id
)
SELECT title,
       sales,
       round(100 * sales / sum(sales) OVER (), 1) AS percent,
       round(100 * sum(sales) OVER (ORDER BY sales DESC, book_id ROWS UNBOUNDED PRECEDING)
             / sum(sales) OVER (), 1) AS running_percent
FROM book_sales
ORDER BY sales DESC, book_id
LIMIT 6;
```

```text
            title            | sales  | percent | running_percent
-----------------------------+--------+---------+-----------------
 Queries in Practice         | 167.99 |    28.5 |            28.5
 Designing Small Systems     |  84.00 |    14.3 |            42.8
 A Winter in Kyoto           |  72.00 |    12.2 |            55.0
 Bread and Salt              |  66.00 |    11.2 |            66.2
 The Glass Orchard           |  38.97 |     6.6 |            72.8
 Data Structures Illustrated |  38.00 |     6.5 |            79.3
(6 rows)
```

The column `running_percent` is the basis of an *ABC analysis*. Items up to 80% of the revenue form class A, those up to 95% class B, and the rest class C.

## Counting people only once

"How many different customers have we had so far?" `count(DISTINCT ...)` is not allowed in a window. Mark each customer's first order and add up the marks:

```sql
WITH first_orders AS (
    SELECT ordered_at,
           order_id,
           row_number() OVER (PARTITION BY customer_id ORDER BY ordered_at, order_id) = 1 AS is_new
    FROM orders
    WHERE customer_id IS NOT NULL
)
SELECT order_id,
       ordered_at::date AS day,
       is_new,
       count(*) FILTER (WHERE is_new) OVER (ORDER BY ordered_at, order_id ROWS UNBOUNDED PRECEDING) AS customers_so_far
FROM first_orders
ORDER BY ordered_at, order_id
LIMIT 6;
```

```text
 order_id |    day     | is_new | customers_so_far
----------+------------+--------+------------------
        1 | 2025-03-02 | t      |                1
        2 | 2025-03-05 | t      |                2
        3 | 2025-03-20 | f      |                2
        4 | 2025-04-03 | t      |                3
        5 | 2025-04-11 | t      |                4
        6 | 2025-05-06 | f      |                4
(6 rows)
```

Window functions cannot be nested directly, so each layer needs its own step.

## Performance

A running total or moving sum passes through the sorted rows once. When a row leaves the frame, PostgreSQL subtracts it from the total and does not add up the whole frame again. This works for `sum`, `count` and `avg` of integers and `numeric`. For `double precision` it is not done, because rounding errors would build up. Nor is it done for `min` and `max`, since a maximum cannot be "subtracted". For these, a moving frame of 2,000 rows means reading up to 2,000 rows for every row of the result.

For balances that are read constantly from very long histories, store a balance at regular intervals and add up only the changes since then.

## Differences in other databases

The examples work in other systems with small changes: `generate_series` needs a replacement, and `FILTER` becomes `CASE` in MySQL, SQL Server and Oracle. Before window functions existed, running totals were written with a self join on `b.day <= a.day`. If you find such a query in old code, replace it, since its cost grows with the square of the number of rows.

## Common mistakes

- **Joining before adding up**, so that rows are multiplied.
- **Leaving out the frame**, or ordering by a column with equal values.
- **Filtering the period in the same step**, so that the first averages have too few rows.
- **Ignoring missing days.**
- **Averaging averages.**

## Interview questions

<details>
<summary><strong>1. How do you calculate a running total per customer?</strong></summary>

`sum(amount) OVER (PARTITION BY customer_id ORDER BY created_at, id ROWS UNBOUNDED PRECEDING)`. The `id` makes the order unique, and `ROWS` prevents equal timestamps from being added in one step.

</details>

<details>
<summary><strong>2. How do you calculate a seven-day moving average correctly?</strong></summary>

Aggregate to one row per day, add missing days as zero with a calendar, and use `avg(x) OVER (ORDER BY day ROWS 6 PRECEDING)`. Load six additional days before the period, and filter in an outer query. For ratios, divide a moving sum by a moving count.

</details>

<details>
<summary><strong>3. How do you count the cumulative number of distinct users?</strong></summary>

Find the first event of each user, count new users per day, and form the running sum of those counts. This is also fast, because each user is counted once.

</details>

<details>
<summary><strong>4. When would you store a balance rather than calculate it?</strong></summary>

When it is read often, the history is long, or a rule must be enforced on it, such as no negative balance. The changes remain the source of truth, the balance is updated in the same transaction, and a regular check compares the two. Otherwise, calculating it avoids the risk of the two disagreeing.

</details>

## Exercises

**1.** Show the running number of employees by hiring date.

<details>
<summary>Show answer</summary>

```sql
SELECT hired_on,
       first_name,
       count(*) OVER (ORDER BY hired_on, employee_id ROWS UNBOUNDED PRECEDING) AS headcount
FROM employees
ORDER BY hired_on, employee_id;
```

```text
  hired_on  | first_name | headcount
------------+------------+-----------
 2019-02-01 | Priya      |         1
 2019-06-17 | Marcus     |         2
 2020-01-13 | Sofia      |         3
 2020-04-20 | Nina       |         4
 2020-09-01 | Tomas      |         5
 2022-03-14 | Yuki       |         6
 2022-08-22 | Fatima     |         7
 2023-05-08 | Amara      |         8
 2023-11-06 | Leo        |         9
 2024-02-05 | Callum     |        10
(10 rows)
```

</details>

**2.** On which day did the total of successful payments pass 200?

<details>
<summary>Show answer</summary>

```sql
WITH running AS (
    SELECT processed_at,
           sum(amount) OVER (ORDER BY processed_at, payment_id ROWS UNBOUNDED PRECEDING) AS total
    FROM payments
    WHERE status = 'paid'
)
SELECT processed_at::date AS day, total
FROM running
WHERE total > 200
ORDER BY total
LIMIT 1;
```

```text
    day     | total
------------+--------
 2025-05-06 | 238.19
(1 row)
```

</details>

**3.** For each customer with more than one order that was not cancelled, show how their total spending grew.

<details>
<summary>Show answer</summary>

```sql
WITH order_values AS (
    SELECT o.customer_id, o.order_id, o.ordered_at, sum(oi.quantity * oi.unit_price) AS value
    FROM orders AS o
    JOIN order_items AS oi ON oi.order_id = o.order_id
    WHERE o.status <> 'cancelled'
      AND o.customer_id IS NOT NULL
    GROUP BY o.order_id
),
running AS (
    SELECT customer_id,
           order_id,
           value,
           sum(value) OVER (PARTITION BY customer_id ORDER BY ordered_at, order_id ROWS UNBOUNDED PRECEDING) AS spent,
           count(*) OVER (PARTITION BY customer_id) AS orders
    FROM order_values
)
SELECT customer_id, order_id, value, spent
FROM running
WHERE orders > 1
ORDER BY customer_id, spent;
```

```text
 customer_id | order_id | value | spent
-------------+----------+-------+--------
           1 |        1 | 42.98 |  42.98
           1 |        3 | 25.98 |  68.96
           1 |       11 | 18.00 |  86.96
           2 |        2 | 42.00 |  42.00
           2 |        6 | 92.48 | 134.48
(5 rows)
```

</details>

## Summary

- A running total needs one row per step, a unique order and a `ROWS` frame.
- `PARTITION BY` restarts it for each period or customer.
- A moving average needs complete days, and extra rows before the period.
- A running share finds the few items that matter most.
- For running distinct counts, mark the first occurrence and add up the marks.

---

Previous: [Window Frames](04-window-frames.md) | [Module 9 contents](README.md) | Next: [Distribution Functions](06-distribution-functions.md)
