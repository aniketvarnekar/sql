# Statistical and Ordered-Set Aggregates

Previous: [Grouping Sets, ROLLUP and CUBE](05-grouping-sets-rollup-and-cube.md) | [Module 6 contents](README.md) | Next: [Inner Joins](../07-joins/01-inner-joins.md)

An average can hide more than it shows. If nine requests take 50 milliseconds and one takes 10 seconds, the average is about one second, a time that nobody experienced. This chapter covers the aggregates that describe how values are *spread*: medians, percentiles, the most frequent value, and measures of variation.

**You will learn to:**

- calculate medians and percentiles
- explain why response times are reported as p95 and p99
- find the most frequent value
- use standard deviation and correlation with care

No knowledge of statistics is needed. The ideas are explained as they appear.

## Average and median

The **median** is the middle value when all values are sorted. Half are lower and half are higher.

![Five salaries. The median is 42.0 thousand, and the average is 57.7 thousand, pulled up by one high salary.](images/mean-and-median.svg)

*Figure 1. One high salary moves the average, but not the median.*

```sql
SELECT department,
       count(*) AS employees,
       round(avg(salary)) AS average,
       percentile_cont(0.5) WITHIN GROUP (ORDER BY salary) AS median
FROM employees
GROUP BY department
ORDER BY department;
```

```text
 department  | employees | average | median
-------------+-----------+---------+--------
 Engineering |         4 |   92750 |  86500
 Executive   |         1 |  150000 | 150000
 Operations  |         5 |   57700 |  42000
(3 rows)
```

In Operations, the two are far apart, because one manager earns much more than the rest. As a rule, **if the average and the median differ a lot, the values are unevenly spread**, and the average alone is misleading. This is typical of incomes, order values, response times and house prices.

## Percentiles

The median is the 50th **percentile**: 50% of values are at or below it. Any other share works in the same way. The 95th percentile, or *p95*, is the value that 95% do not exceed.

The syntax is unusual. These functions are called **ordered-set aggregates**, since they need sorted input. The share goes in the first parentheses, and the values after `WITHIN GROUP`:

```text
percentile_cont(0.95) WITHIN GROUP (ORDER BY duration)
```

Several percentiles can be requested in one call, as an array:

```sql
SELECT percentile_cont(ARRAY[0.25, 0.5, 0.75])
           WITHIN GROUP (ORDER BY price) AS quartiles
FROM books;
```

```text
      quartiles
---------------------
 {14.1225,18,30.375}
(1 row)
```

A quarter of the books cost no more than the first value, half no more than the second, and three quarters no more than the third.

### cont or disc?

With an even number of values, there is no middle one. The two versions deal with this differently:

```sql
SELECT percentile_cont(0.5) WITHIN GROUP (ORDER BY n) AS continuous,
       percentile_disc(0.5) WITHIN GROUP (ORDER BY n) AS discrete
FROM (VALUES (10), (20), (30), (40)) AS t (n);
```

```text
 continuous | discrete
------------+----------
         25 |       20
(1 row)
```

| Function | Returns | Use for |
|---|---|---|
| `percentile_cont` (*continuous*) | A calculated value between two neighbours, as `double precision` or `interval` | Measurements and amounts |
| `percentile_disc` (*discrete*) | A value that really occurs | Dates, text, ratings, "which order was typical?" |

`percentile_cont` works only for numbers and intervals. `percentile_disc` works for anything that can be sorted. With many values, the difference is negligible.

## Why operations teams use p95 and p99

Here are 1,000 simulated web requests. Most take between 40 and 60 milliseconds, and 2% are very slow:

```sql
SELECT round(avg(ms)) AS average,
       percentile_disc(0.5) WITHIN GROUP (ORDER BY ms) AS p50,
       percentile_disc(0.95) WITHIN GROUP (ORDER BY ms) AS p95,
       percentile_disc(0.99) WITHIN GROUP (ORDER BY ms) AS p99,
       max(ms) AS max
FROM (
    SELECT CASE WHEN n % 50 = 0 THEN 4000 + n ELSE 40 + n % 20 END AS ms
    FROM generate_series(1, 1000) AS n
) AS requests;
```

```text
 average | p50 | p95 | p99  | max
---------+-----+-----+------+------
     139 |  50 |  59 | 4500 | 5000
(1 row)
```

The average of about 139 ms suggests that every request is a little slow, and that is false. The p50 shows that a typical request is quick, and the p99 shows that at least one in a hundred takes over four seconds. A user who makes 50 requests in a visit will probably meet a slow one.

> [!WARNING]
> Percentiles cannot be combined. The average of the p95 values of 24 hours is not the p95 of the day. Calculate from the raw values, or store a *histogram*, the number of requests in each range of duration.

## The most frequent value

`mode()` returns the value that occurs most often:

```sql
SELECT mode() WITHIN GROUP (ORDER BY rating) AS most_common_rating
FROM reviews;
```

```text
 most_common_rating
--------------------
                  4
(1 row)
```

If several values are equally frequent, only one of them is returned, with no sign that there was a tie. To see all the frequencies, use an ordinary `GROUP BY` with a count.

## Spread: standard deviation

The **standard deviation** says how far values typically are from their average. Two sets can have the same average and be very different:

```sql
SELECT name,
       avg(n) AS average,
       round(stddev_pop(n), 2) AS standard_deviation
FROM (VALUES ('steady', 49), ('steady', 50), ('steady', 51),
             ('erratic', 10), ('erratic', 50), ('erratic', 90)) AS t (name, n)
GROUP BY name
ORDER BY name DESC;
```

```text
  name   |       average       | standard_deviation
---------+---------------------+--------------------
 steady  | 50.0000000000000000 |               0.82
 erratic | 50.0000000000000000 |              32.66
(2 rows)
```

There are two versions:

| Function | Use when your rows are |
|---|---|
| `stddev_pop`, `var_pop` | *All* the values you are interested in |
| `stddev_samp`, `var_samp` | A *sample* from something larger. Slightly higher, to allow for the uncertainty |

Plain `stddev` means `stddev_samp`. For one row, it returns `NULL`, because a single value says nothing about spread. With hundreds of rows, the two are practically the same. *Variance* is the square of the standard deviation.

A typical use is finding unusual values: those more than three standard deviations from the average. This works for values that cluster evenly around the average, and poorly for lopsided data such as order amounts, where percentiles are a better guide.

## Relationships: correlation

`corr(y, x)` measures whether two columns rise and fall together. The result lies between -1 and 1, and 0 means no straight-line relationship. Do more expensive books sell fewer copies?

```sql
SELECT round(corr(sold, price)::numeric, 2) AS correlation,
       count(*) AS books
FROM (
    SELECT b.price, coalesce(sum(oi.quantity), 0) AS sold
    FROM books AS b
    LEFT JOIN order_items AS oi ON oi.book_id = b.book_id
    GROUP BY b.book_id
) AS t;
```

```text
 correlation | books
-------------+-------
        0.03 |    12
(1 row)
```

The value is close to zero, so the data shows no clear connection. With 12 books it could hardly prove one either way. Even a strong correlation does not show that one thing *causes* the other. For trend lines, there are `regr_slope(y, x)` and `regr_intercept(y, x)`.

## Where would this value rank?

A **hypothetical-set aggregate** tells you which position a value *would* have. If the company hired someone for 80,000, how would their salary rank?

```sql
SELECT rank(80000) WITHIN GROUP (ORDER BY salary DESC) AS position,
       count(*) AS current_employees
FROM employees;
```

```text
 position | current_employees
----------+-------------------
        5 |                10
(1 row)
```

To rank the rows that already exist, use window functions ([Module 9](../09-window-functions/02-ranking-functions.md)).

## Performance

Percentiles and `mode` have to sort all the values of each group. Unlike a sum, they cannot be updated one row at a time or split between parallel workers. On many millions of rows, consider calculating them on a sample, storing summaries, or using an extension with approximate percentiles, such as `tdigest` or the TimescaleDB toolkit.

Aggregates of this kind ignore `NULL`, like most others.

## Differences in other databases

- **Oracle** has a `MEDIAN` function in addition to `PERCENTILE_CONT`.
- **SQL Server** has `PERCENTILE_CONT` only as a window function, with an `OVER` clause.
- **MySQL** and **SQLite** (in its standard build) have no percentile functions. They are usually calculated with window functions.
- **Snowflake** and **BigQuery** also offer fast approximate versions.

## Common mistakes

- **Reporting only an average** for values that are unevenly spread.
- **Averaging percentiles.**
- **Using `percentile_cont` where a real value is required**, such as a rating of 4.5 stars that nobody gave.
- **Reading a correlation as a cause.**
- **Drawing conclusions from a handful of rows.** Show the count as well.

## Interview questions

<details>
<summary><strong>1. How do you calculate a median in PostgreSQL?</strong></summary>

`percentile_cont(0.5) WITHIN GROUP (ORDER BY x)`. For an even number of rows it takes the point halfway between the two middle values, while `percentile_disc(0.5)` returns the lower of the two. Without these functions, number the rows with a window function and average the middle one or two.

</details>

<details>
<summary><strong>2. Why is p99 latency more informative than average latency?</strong></summary>

Latency is lopsided: most requests are fast and a few are very slow. The average mixes the two and describes neither. The p99 shows the experience of the slowest 1%, and because a page or a session consists of many requests, a large share of users will meet at least one of those.

</details>

<details>
<summary><strong>3. Can you calculate a daily p95 from hourly p95 values?</strong></summary>

No. A percentile depends on the full distribution, and the hourly results no longer contain it. Neither their average nor their maximum is correct. Keep the raw data, or store mergeable summaries such as histograms or t-digests.

</details>

<details>
<summary><strong>4. What is the difference between <code>stddev_pop</code> and <code>stddev_samp</code>?</strong></summary>

`stddev_pop` divides by *n* and is right when the rows are the complete population. `stddev_samp` divides by *n* - 1, which corrects for the tendency of a sample to underestimate the spread. `stddev` is another name for the sample version.

</details>

## Exercises

**1.** Compare the average and the median order value, calculated from `order_items`. What does the difference suggest?

<details>
<summary>Show answer</summary>

```sql
SELECT round(avg(total), 2) AS average,
       round((percentile_cont(0.5) WITHIN GROUP (ORDER BY total))::numeric, 2) AS median
FROM (
    SELECT sum(quantity * unit_price) AS total
    FROM order_items
    GROUP BY order_id
) AS t;
```

```text
 average | median
---------+--------
   44.78 |  40.00
(1 row)
```

The average is higher, so a few large orders pull it up. The cast to `numeric` is needed because `percentile_cont` returns a float, and `round` with decimals does not accept one.

</details>

**2.** What is the median time between an order and its successful payment?

<details>
<summary>Show answer</summary>

```sql
SELECT percentile_cont(0.5) WITHIN GROUP (ORDER BY p.processed_at - o.ordered_at) AS median,
       avg(p.processed_at - o.ordered_at) AS average
FROM orders AS o
JOIN payments AS p ON p.order_id = o.order_id
WHERE p.status = 'paid';
```

```text
  median  |  average
----------+------------
 00:01:00 | 01:27:32.5
(1 row)
```

One bank transfer took more than 17 hours. The average says "over an hour", and the median says "about a minute", which is what a customer would normally see.

</details>

**3.** A team reports: "Average response time improved from 300 ms to 250 ms." Which two further figures would you ask for?

<details>
<summary>Show answer</summary>

The median and a high percentile, such as p95 or p99, before and after. The average could have improved because a few extreme requests disappeared while the typical one became slower, or the other way round. The number of requests in both periods is worth asking for too.

</details>

## Summary

- The median describes a typical value better than the average when values are unevenly spread.
- `percentile_cont` calculates between values, and `percentile_disc` returns an existing one.
- Report latency as p50, p95 and p99. Percentiles cannot be averaged.
- `mode()` gives the most frequent value, and `stddev` measures spread.
- Correlation is not cause, and small samples prove little.

---

Previous: [Grouping Sets, ROLLUP and CUBE](05-grouping-sets-rollup-and-cube.md) | [Module 6 contents](README.md) | Next: [Inner Joins](../07-joins/01-inner-joins.md)
