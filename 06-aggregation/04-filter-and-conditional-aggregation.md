# FILTER and Conditional Aggregation

Previous: [HAVING](03-having.md) | [Module 6 contents](README.md) | Next: [Grouping Sets, ROLLUP and CUBE](05-grouping-sets-rollup-and-cube.md)

A dashboard needs the number of orders, how many were delivered, how many are waiting, and what share was cancelled. You could run four queries. With **conditional aggregation**, one query calculates all of them in a single pass, and the figures are certain to come from the same data.

**You will learn to:**

- calculate several filtered totals in one query
- turn rows into columns
- calculate shares and rates correctly
- choose between `FILTER`, `CASE` and `WHERE`

## FILTER

`FILTER (WHERE ...)` after an aggregate limits the rows which *that* aggregate sees. The others are not affected:

```sql
SELECT count(*) AS orders,
       count(*) FILTER (WHERE status = 'delivered') AS delivered,
       count(*) FILTER (WHERE status = 'pending') AS pending,
       count(*) FILTER (WHERE customer_id IS NULL) AS by_guests
FROM orders;
```

```text
 orders | delivered | pending | by_guests
--------+-----------+---------+-----------
     14 |         8 |       2 |         2
(1 row)
```

The conditions are independent and may overlap. A guest order that was delivered counts in both columns.

It works with every aggregate, and combines with `DISTINCT` and `ORDER BY`:

```sql
SELECT count(DISTINCT order_id) FILTER (WHERE status = 'failed') AS orders_with_failures,
       max(amount) FILTER (WHERE method = 'wallet') AS largest_wallet_payment,
       string_agg(order_id::text, ', ' ORDER BY order_id)
           FILTER (WHERE status = 'refunded') AS refunded_orders
FROM payments;
```

```text
 orders_with_failures | largest_wallet_payment | refunded_orders
----------------------+------------------------+-----------------
                    2 |                  50.00 | 5
(1 row)
```

## Turning rows into columns

With `GROUP BY`, each condition becomes a column. This is called a **pivot**, or cross table:

```sql
SELECT date_trunc('month', ordered_at, 'UTC')::date AS month,
       count(*) AS orders,
       count(*) FILTER (WHERE status = 'delivered') AS delivered,
       count(*) FILTER (WHERE status = 'shipped') AS shipped,
       count(*) FILTER (WHERE status NOT IN ('delivered', 'shipped')) AS other
FROM orders
GROUP BY month
ORDER BY month;
```

```text
   month    | orders | delivered | shipped | other
------------+--------+-----------+---------+-------
 2025-03-01 |      3 |         3 |       0 |     0
 2025-04-01 |      2 |         1 |       0 |     1
 2025-05-01 |      3 |         3 |       0 |     0
 2025-06-01 |      2 |         1 |       1 |     0
 2025-07-01 |      4 |         0 |       2 |     2
(5 rows)
```

The columns have to be written out, since SQL must know the shape of a result before it runs the query. The final `other` column is a useful habit: a status that is added next year will show up there and not vanish. The columns then always add up to the total. [Module 10](../10-query-patterns/04-pivoting-and-unpivoting.md) returns to pivoting.

## FILTER or WHERE?

`WHERE` removes rows for the whole query. That has a side effect: groups with no remaining rows disappear.

```sql
SELECT method, count(*) AS failed
FROM payments
WHERE status = 'failed'
GROUP BY method;

SELECT method, count(*) FILTER (WHERE status = 'failed') AS failed
FROM payments
GROUP BY method
ORDER BY method;
```

```text
 method | failed
--------+--------
 card   |      2
(1 row)

    method     | failed
---------------+--------
 bank_transfer |      0
 card          |      2
 wallet        |      0
(3 rows)
```

The first query does not mention wallets and bank transfers. The second reports zero for them, which is information. Use `WHERE` when all figures share the condition, and `FILTER` when only some do.

If every aggregate has its own filter and together they need only a small part of the table, add a `WHERE` as well. For instance, `WHERE status IN ('failed', 'refunded')` lets PostgreSQL skip the other rows, perhaps with an index. The price is that groups without any of these rows disappear again.

## Missing sums

A filtered `count` with no matches is 0. A filtered `sum` is `NULL`, following the rule for [no rows](01-aggregate-functions.md#no-rows):

```sql
\pset null '(null)'
SELECT method,
       sum(amount) FILTER (WHERE status = 'refunded') AS refunded,
       coalesce(sum(amount) FILTER (WHERE status = 'refunded'), 0) AS refunded_or_zero
FROM payments
GROUP BY method
ORDER BY method;
```

```text
Null display is "(null)".
    method     | refunded | refunded_or_zero
---------------+----------+------------------
 bank_transfer |   (null) |                0
 card          |    38.00 |            38.00
 wallet        |   (null) |                0
(3 rows)
```

This matters when you calculate with the result. `sales - refunds` is `NULL` if there were no refunds.

## Shares and rates

A rate is a filtered count divided by a total count:

```sql
SELECT method,
       count(*) AS attempts,
       round(100.0 * count(*) FILTER (WHERE status = 'failed') / count(*), 1) AS failure_rate
FROM payments
GROUP BY method
ORDER BY failure_rate DESC, method;
```

```text
    method     | attempts | failure_rate
---------------+----------+--------------
 card          |       10 |         20.0
 bank_transfer |        1 |          0.0
 wallet        |        4 |          0.0
(3 rows)
```

`count(*)` cannot be zero here, since a group has at least one row. If the denominator is filtered too, protect it with `nullif`. Of the reviews *with a comment*, what share gave five stars?

```sql
SELECT book_id,
       count(*) AS reviews,
       count(comment) AS with_comment,
       round(100.0 * count(*) FILTER (WHERE rating = 5 AND comment IS NOT NULL)
             / nullif(count(comment), 0), 1) AS five_star_percent
FROM reviews
WHERE book_id IN (2, 7)
GROUP BY book_id
ORDER BY book_id;
```

```text
 book_id | reviews | with_comment | five_star_percent
---------+---------+--------------+-------------------
       2 |       3 |            3 |              33.3
       7 |       1 |            0 |
(2 rows)
```

The only review of book 7 has no comment, so the denominator is 0 and the rate is empty. Notice that both parts of the fraction use the same condition. If the numerator included reviews without a comment, the share could exceed 100%.

There is a compact alternative for a plain share. Convert the condition to 0 or 1 and take the average: `avg((status = 'failed')::integer)`. It gives the same number between 0 and 1. If the condition can be `NULL`, though, those rows are left out of the average, so the two forms can differ.

> [!NOTE]
> Always show the number of cases next to a rate. "10% of 10 payments" and "10% of 10,000 payments" deserve different reactions.

## Comparing periods

Conditions on dates put two periods side by side:

```sql
SELECT count(*) FILTER (WHERE ordered_at >= '2025-06-01 00:00+00'
                          AND ordered_at <  '2025-07-01 00:00+00') AS june,
       count(*) FILTER (WHERE ordered_at >= '2025-07-01 00:00+00'
                          AND ordered_at <  '2025-08-01 00:00+00') AS july
FROM orders
WHERE ordered_at >= '2025-06-01 00:00+00'
  AND ordered_at <  '2025-08-01 00:00+00';
```

```text
 june | july
------+------
    2 |    4
(1 row)
```

The `WHERE` repeats the outer limits, so that PostgreSQL reads two months of data and not the whole history.

## The portable form: CASE

`FILTER` is part of the SQL standard, but few systems support it. The same can be written with `CASE`:

| With `FILTER` | With `CASE` |
|---|---|
| `count(*) FILTER (WHERE c)` | `count(CASE WHEN c THEN 1 END)` |
| `sum(x) FILTER (WHERE c)` | `sum(CASE WHEN c THEN x END)` |
| `avg(x) FILTER (WHERE c)` | `avg(CASE WHEN c THEN x END)` |
| `array_agg(x) FILTER (WHERE c)` | No direct equivalent: rows that do not match add `NULL` elements |

The absence of an `ELSE` is important. `avg(CASE WHEN c THEN x ELSE 0 END)` would include zeros for all the other rows. In PostgreSQL, prefer `FILTER`. It says what it means, and avoids this trap.

## Differences in other databases

`FILTER` works in PostgreSQL, SQLite and DuckDB. MySQL, SQL Server and Oracle need `CASE`. MySQL also allows `sum(status = 'failed')`, because it treats true as 1. SQL Server and Oracle have a separate `PIVOT` syntax, and Snowflake and BigQuery have `COUNTIF` or `COUNT_IF`.

## Common mistakes

- **Using `WHERE` and losing groups that should show zero.**
- **Adding `ELSE 0` inside `count` or `avg`.**
- **Dividing two counts without a decimal.**
- **Subtracting a filtered `sum` that may be `NULL`.**
- **Leaving out an "other" column**, so that the parts do not add up.

## Interview questions

<details>
<summary><strong>1. What is conditional aggregation?</strong></summary>

Calculating an aggregate over only those rows of a group that meet a condition, with `FILTER (WHERE ...)` or a `CASE` inside the aggregate. It allows several different figures in one result row from one pass over the table, and is the usual way to pivot rows into columns.

</details>

<details>
<summary><strong>2. When would you use <code>FILTER</code> instead of <code>WHERE</code>?</strong></summary>

When different aggregates in the same query need different conditions, or when groups without matching rows must still appear. `WHERE` applies to everything and removes such groups. If all figures share a condition, `WHERE` is simpler and faster.

</details>

<details>
<summary><strong>3. Why is one query with several filtered counts better than several queries?</strong></summary>

The table is read once instead of several times. The figures are also consistent, since they come from the same snapshot of the data. Separate queries can see changes made in between, so that the parts do not add up to the total. If each condition matches very few rows and has its own index, separate queries can still be faster.

</details>

<details>
<summary><strong>4. How would you calculate a conversion rate per country?</strong></summary>

`round(100.0 * count(*) FILTER (WHERE converted) / count(*), 1)`, grouped by country. Multiply by `100.0` to avoid integer division, and show the group size alongside. If one person can appear several times, count distinct persons in both parts.

</details>

## Exercises

**1.** For each department, show the number of employees, and how many were hired before 2021 and since then.

<details>
<summary>Show answer</summary>

```sql
SELECT department,
       count(*) AS employees,
       count(*) FILTER (WHERE hired_on < '2021-01-01') AS before_2021,
       count(*) FILTER (WHERE hired_on >= '2021-01-01') AS since_2021
FROM employees
GROUP BY department
ORDER BY department;
```

```text
 department  | employees | before_2021 | since_2021
-------------+-----------+-------------+------------
 Engineering |         4 |           2 |          2
 Executive   |         1 |           1 |          0
 Operations  |         5 |           2 |          3
(3 rows)
```

</details>

**2.** For each reason in `stock_movements`, show how many copies came in and how many went out, as positive numbers.

<details>
<summary>Show answer</summary>

```sql
SELECT reason,
       coalesce(sum(change) FILTER (WHERE change > 0), 0) AS copies_in,
       coalesce(-sum(change) FILTER (WHERE change < 0), 0) AS copies_out
FROM stock_movements
GROUP BY reason
ORDER BY reason;
```

```text
  reason  | copies_in | copies_out
----------+-----------+------------
 purchase |       303 |          0
 return   |         1 |          0
 sale     |         0 |         28
(3 rows)
```

</details>

**3.** This query is meant to show the average *paid* amount per method, but the result for cards is too low. Why? `SELECT method, avg(CASE WHEN status = 'paid' THEN amount ELSE 0 END) FROM payments GROUP BY method;`

<details>
<summary>Show answer</summary>

Failed and refunded payments count as 0 and are included in the average. Remove the `ELSE`, or use `FILTER`:

```sql
SELECT method,
       round(avg(CASE WHEN status = 'paid' THEN amount ELSE 0 END), 2) AS wrong,
       round(avg(amount) FILTER (WHERE status = 'paid'), 2) AS right
FROM payments
GROUP BY method
ORDER BY method;
```

```text
    method     | wrong | right
---------------+-------+-------
 bank_transfer | 27.49 | 27.49
 card          | 35.35 | 50.49
 wallet        | 29.00 | 29.00
(3 rows)
```

The methods without failures show the same value in both columns, which is why the mistake can go unnoticed.

</details>

## Summary

- `FILTER (WHERE ...)` restricts one aggregate, and `WHERE` restricts the whole query.
- One query with several filters reads the data once and gives consistent figures.
- Combined with `GROUP BY`, it turns rows into columns.
- A filtered `sum` without matches is `NULL`. Add `coalesce` where zero is meant.
- In databases without `FILTER`, use `CASE` without an `ELSE`.

---

Previous: [HAVING](03-having.md) | [Module 6 contents](README.md) | Next: [Grouping Sets, ROLLUP and CUBE](05-grouping-sets-rollup-and-cube.md)
