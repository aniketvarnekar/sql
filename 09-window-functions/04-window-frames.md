# Window Frames

Previous: [LAG, LEAD and Value Functions](03-lag-lead-and-value-functions.md) | [Module 9 contents](README.md) | Next: [Running Totals and Moving Averages](05-running-totals-and-moving-averages.md)

A partition says which rows belong together. A **frame** narrows this down further: which rows of the partition count *for the current row*? "The last seven days", "everything so far" and "one row on each side" are all frames. The default frame causes a well-known error that is hard to spot, so this chapter is worth reading slowly.

**You will learn to:**

- describe a frame with `ROWS`, `RANGE` or `GROUPS`
- know the default frame, and why it surprises people
- handle rows that are equal in the order
- choose the right kind of frame for data with gaps

## What a frame is

![Four frames for the same current row, from a running total to all the rows that follow.](images/window-frames.svg)

*Figure 1. Four common frames.*

A frame has a kind, a start and an end:

```text
function(...) OVER (
    PARTITION BY ...
    ORDER BY ...
    ROWS BETWEEN start AND end
)
```

| Boundary | Meaning with `ROWS` |
|---|---|
| `UNBOUNDED PRECEDING` | The first row of the partition |
| `n PRECEDING` | *n* rows before the current one |
| `CURRENT ROW` | The current row |
| `n FOLLOWING` | *n* rows after it |
| `UNBOUNDED FOLLOWING` | The last row of the partition |

Here are three frames side by side, with `array_agg` showing which rows each one contains:

```sql
SELECT n,
       array_agg(n) OVER (ORDER BY n ROWS BETWEEN UNBOUNDED PRECEDING AND CURRENT ROW) AS so_far,
       array_agg(n) OVER (ORDER BY n ROWS BETWEEN 1 PRECEDING AND 1 FOLLOWING) AS neighbours,
       array_agg(n) OVER (ORDER BY n ROWS BETWEEN CURRENT ROW AND UNBOUNDED FOLLOWING) AS remaining
FROM generate_series(1, 5) AS n;
```

```text
 n |   so_far    | neighbours |  remaining
---+-------------+------------+-------------
 1 | {1}         | {1,2}      | {1,2,3,4,5}
 2 | {1,2}       | {1,2,3}    | {2,3,4,5}
 3 | {1,2,3}     | {2,3,4}    | {3,4,5}
 4 | {1,2,3,4}   | {3,4,5}    | {4,5}
 5 | {1,2,3,4,5} | {4,5}      | {5}
(5 rows)
```

At the edges of the partition, the frame is simply shorter. There is no error and no `NULL`.

`array_agg` is the best tool for checking a frame. If you are unsure what a window function sees, replace it with `array_agg` for a moment.

If you write only the start, as in `ROWS 2 PRECEDING`, the frame ends at the current row.

## The default frame

| You write | The frame is |
|---|---|
| No `ORDER BY` | The whole partition |
| `ORDER BY` without a frame | `RANGE BETWEEN UNBOUNDED PRECEDING AND CURRENT ROW` |

This explains why `sum(x) OVER ()` is a total and `sum(x) OVER (ORDER BY day)` a running total. Notice that the default is `RANGE`, not `ROWS`. The difference shows when rows are equal.

## Peers: rows that are equal in the order

Rows with the same value in the `ORDER BY` are called **peers**. For `ROWS`, each row counts by itself. For `RANGE`, `CURRENT ROW` includes *all peers* of the current row:

```sql
SELECT first_name,
       salary,
       sum(salary) OVER (ORDER BY salary DESC) AS default_range,
       sum(salary) OVER (ORDER BY salary DESC ROWS UNBOUNDED PRECEDING) AS with_rows
FROM employees
WHERE department = 'Engineering'
ORDER BY salary DESC, with_rows;
```

```text
 first_name |  salary   | default_range | with_rows
------------+-----------+---------------+-----------
 Marcus     | 120000.00 |     120000.00 | 120000.00
 Tomas      |  95000.00 |     215000.00 | 215000.00
 Yuki       |  78000.00 |     371000.00 | 293000.00
 Amara      |  78000.00 |     371000.00 | 371000.00
(4 rows)
```

Yuki and Amara earn the same. In `default_range`, both show the total *including both of them*, so the running total jumps by two salaries at once and then stands still. In `with_rows` it grows row by row.

Neither is wrong as such. "The total up to and including this salary" is a sensible question. But if you expected one step per row, you have a silent error, and it appears only when two rows happen to be equal. For a running total, use `ROWS` *and* an order that is unique, such as `ORDER BY ordered_at, order_id`.

`ROWS` alone is not enough. With equal rows, their order would be arbitrary, and with it the intermediate totals.

`ROWS` is also a little faster, because the database does not have to look for peers.

## RANGE with a distance

`RANGE` can measure a distance in the *value* of the `ORDER BY` column, such as a number of days:

```sql
WITH visits (day, visitors) AS (
    VALUES (date '2025-06-01', 100), (date '2025-06-02', 150), (date '2025-06-03', 60),
           (date '2025-06-05', 160), (date '2025-06-06', 140)
)
SELECT day,
       visitors,
       round(avg(visitors) OVER (ORDER BY day ROWS 2 PRECEDING), 1) AS last_3_rows,
       round(avg(visitors) OVER (ORDER BY day RANGE '2 days' PRECEDING), 1) AS last_3_days
FROM visits
ORDER BY day;
```

```text
    day     | visitors | last_3_rows | last_3_days
------------+----------+-------------+-------------
 2025-06-01 |      100 |       100.0 |       100.0
 2025-06-02 |      150 |       125.0 |       125.0
 2025-06-03 |       60 |       103.3 |       103.3
 2025-06-05 |      160 |       123.3 |       110.0
 2025-06-06 |      140 |       120.0 |       150.0
(5 rows)
```

![Day 4 is missing. ROWS reaches back to day 2, while RANGE stops at day 3.](images/rows-and-range.svg)

*Figure 2. The frames for 5 June.*

There is no row for 4 June. "Two rows back" from 5 June is 2 June, so the first average covers four days. "Two days back" is 3 June, which is right for a three-day average.

`RANGE` with a distance requires exactly one column in the `ORDER BY`, of a type that has distances: a number, date or timestamp.

## GROUPS

`GROUPS` counts groups of peers. `GROUPS 1 PRECEDING` covers the current value and the next lower *different* value, however many rows they have:

```sql
SELECT v,
       array_agg(v) OVER (ORDER BY v ROWS 1 PRECEDING) AS rows_frame,
       array_agg(v) OVER (ORDER BY v RANGE 1 PRECEDING) AS range_frame,
       array_agg(v) OVER (ORDER BY v GROUPS 1 PRECEDING) AS groups_frame
FROM (VALUES (1), (1), (3), (4), (4)) AS t (v)
ORDER BY v;
```

```text
 v | rows_frame | range_frame | groups_frame
---+------------+-------------+--------------
 1 | {1}        | {1,1}       | {1,1}
 1 | {1,1}      | {1,1}       | {1,1}
 3 | {1,3}      | {3}         | {1,1,3}
 4 | {3,4}      | {3,4,4}     | {3,4,4}
 4 | {4,4}      | {3,4,4}     | {3,4,4}
(5 rows)
```

Follow the row with the value 3. `ROWS` takes one row before it, a 1. `RANGE` looks for values from 2 to 3, and finds only the 3 itself. `GROUPS` takes the previous group, which is both 1s.

| Kind | Counts | Good for |
|---|---|---|
| `ROWS` | Rows | Running totals, the last *n* events |
| `RANGE` | Distance in the value | The last *n* days, with gaps or several rows per day |
| `GROUPS` | Different values | The last *n* days *on which something happened* |

## Leaving out the current row

`EXCLUDE CURRENT ROW` compares a row with all the *others*. How does each salary compare with the average of the colleagues?

```sql
SELECT first_name,
       salary,
       round(avg(salary) OVER (
           ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING
           EXCLUDE CURRENT ROW
       ), 2) AS average_of_others
FROM employees
WHERE department = 'Engineering'
ORDER BY salary DESC, first_name;
```

```text
 first_name |  salary   | average_of_others
------------+-----------+-------------------
 Marcus     | 120000.00 |          83666.67
 Tomas      |  95000.00 |          92000.00
 Amara      |  78000.00 |          97666.67
 Yuki       |  78000.00 |          97666.67
(4 rows)
```

## Which functions use the frame?

| Functions | Frame |
|---|---|
| Aggregates (`sum`, `avg`, `count`, `min`, `max`, `array_agg`) | Used |
| `first_value`, `last_value`, `nth_value` | Used |
| `row_number`, `rank`, `dense_rank`, `ntile`, `percent_rank`, `cume_dist` | Ignored, always the whole partition |
| `lag`, `lead` | Ignored, always the whole partition |

## Differences in other databases

- **SQL Server** supports `RANGE` only with `UNBOUNDED` and `CURRENT ROW`, not with a distance, and has neither `GROUPS` nor `EXCLUDE`.
- **MySQL** supports `ROWS` and `RANGE`, including intervals, but not `GROUPS` or `EXCLUDE`.
- **SQLite** supports all three kinds and `EXCLUDE`, with numeric distances only for `RANGE`.
- The default frame is the same in all of them, and so is the error it causes.

## Common mistakes

- **Relying on the default frame for running totals.**
- **Using `ROWS` for "the last seven days"** when days can be missing, or can have several rows.
- **Using an order that is not unique with `ROWS`.**
- **Off by one.** The last seven days *including today* are `6 PRECEDING`.
- **Using `last_value` without a full frame.**

## Interview questions

<details>
<summary><strong>1. What is the default window frame?</strong></summary>

Without an `ORDER BY` in the window, the whole partition. With one, `RANGE BETWEEN UNBOUNDED PRECEDING AND CURRENT ROW`, which runs from the start of the partition to the last peer of the current row.

</details>

<details>
<summary><strong>2. What is the difference between <code>ROWS</code> and <code>RANGE</code>?</strong></summary>

`ROWS` counts physical rows. `RANGE` works with the value of the sort column: `CURRENT ROW` includes all rows with the same value, and a distance such as `'7 days' PRECEDING` covers all rows within that distance, however many there are. They differ when there are equal values or gaps.

</details>

<details>
<summary><strong>3. A running total shows the same value on two rows and then jumps. Why?</strong></summary>

The two rows are equal in the `ORDER BY`, and the default `RANGE` frame includes peers, so both show the total after both of them. Use `ROWS UNBOUNDED PRECEDING` together with a unique order.

</details>

<details>
<summary><strong>4. How do you calculate a seven-day sum if some days have no rows and others have several?</strong></summary>

In PostgreSQL, `sum(x) OVER (ORDER BY day RANGE BETWEEN '6 days' PRECEDING AND CURRENT ROW)`. A more portable solution first aggregates to one row per day and adds the missing days from a calendar. After that, `ROWS 6 PRECEDING` is correct.

</details>

## Exercises

**1.** For the numbers 1 to 6, show the sum of each number and the two before it.

<details>
<summary>Show answer</summary>

```sql
SELECT n, sum(n) OVER (ORDER BY n ROWS 2 PRECEDING) AS sum_of_three
FROM generate_series(1, 6) AS n;
```

```text
 n | sum_of_three
---+--------------
 1 |            1
 2 |            3
 3 |            6
 4 |            9
 5 |           12
 6 |           15
(6 rows)
```

The first two rows have shorter frames.

</details>

**2.** For each order from customers 1 and 2, show how many orders the same customer had placed *before* it, with a frame that ends at `1 PRECEDING`.

<details>
<summary>Show answer</summary>

```sql
SELECT customer_id,
       order_id,
       count(*) OVER (
           PARTITION BY customer_id
           ORDER BY ordered_at, order_id
           ROWS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING
       ) AS earlier_orders
FROM orders
WHERE customer_id IN (1, 2)
ORDER BY customer_id, order_id;
```

```text
 customer_id | order_id | earlier_orders
-------------+----------+----------------
           1 |        1 |              0
           1 |        3 |              1
           1 |       11 |              2
           2 |        2 |              0
           2 |        6 |              1
(5 rows)
```

For the first order, the frame is empty, and `count` returns 0. `sum`, `avg`, `min` and `max` would return `NULL`.

</details>

**3.** What does this return on the row for 10 June, if there is one row per day? `max(x) OVER (ORDER BY day ROWS BETWEEN 3 PRECEDING AND 1 PRECEDING)`

<details>
<summary>Show answer</summary>

The highest `x` of 7, 8 and 9 June. The current day is not included. Such frames are used to test whether today's value exceeds the recent maximum.

</details>

## Summary

- A frame selects the rows of the partition that count for the current row.
- The default with `ORDER BY` runs up to the current row *and its peers*.
- Use `ROWS` with a unique order for running totals.
- Use `RANGE` with a distance for periods of time that may have gaps.
- Check a frame with `array_agg`.

---

Previous: [LAG, LEAD and Value Functions](03-lag-lead-and-value-functions.md) | [Module 9 contents](README.md) | Next: [Running Totals and Moving Averages](05-running-totals-and-moving-averages.md)
