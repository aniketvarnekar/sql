# Date and Time Functions

Previous: [Numeric Functions](02-numeric-functions.md) | [Module 5 contents](README.md) | Next: [CASE Expressions](04-case-expressions.md)

"Orders per week", "customers who joined last month", "days since the last purchase": nearly every business question contains a date. This chapter covers the functions that take dates apart, group them into periods, and print them. [Dates, Times and Time Zones](../03-data-types/03-dates-times-and-time-zones.md) explained the types. Read it first, because no function can repair a value stored in the wrong type.

**You will learn to:**

- extract parts of a date, and group by period
- calculate ages, deadlines and month ends
- show periods in which nothing happened
- convert between dates and text without the classic mistakes

## Taking a date apart

`extract` returns one part of a date or time as a number:

```sql
SELECT extract(year FROM ordered_at) AS year,
       extract(month FROM ordered_at) AS month,
       extract(isodow FROM ordered_at) AS weekday,
       extract(hour FROM ordered_at) AS hour
FROM orders
WHERE order_id = 11;
```

```text
 year | month | weekday | hour
------+-------+---------+------
 2025 |     7 |       5 |   19
(1 row)
```

| Part | Meaning |
|---|---|
| `year`, `quarter`, `month`, `day` | As expected |
| `hour`, `minute`, `second` | `second` includes fractions |
| `isodow` | Day of the week, Monday 1 to Sunday 7 |
| `dow` | Day of the week, **Sunday 0** to Saturday 6 |
| `week` | ISO week number, 1 to 53 |
| `doy` | Day of the year |
| `epoch` | Seconds since 1 January 1970 UTC |

Prefer `isodow`, which makes "weekend" simply `isodow >= 6`.

For `timestamptz`, the parts depend on the session's time zone. State the zone when it matters: `extract(hour FROM ordered_at AT TIME ZONE 'Asia/Kolkata')`.

## Grouping by period: date_trunc

`date_trunc` moves a value back to the **start** of its period:

![For Friday 4 July 2025 at 19:25, the month starts on 1 July, the week on Monday 30 June, and the day at midnight.](images/date-trunc.svg)

*Figure 1. The result is the start of the period.*

This is the usual way to group by time:

```sql
SELECT date_trunc('month', ordered_at, 'UTC')::date AS month,
       count(*) AS orders
FROM orders
GROUP BY month
ORDER BY month;
```

```text
   month    | orders
------------+--------
 2025-03-01 |      3
 2025-04-01 |      2
 2025-05-01 |      3
 2025-06-01 |      2
 2025-07-01 |      4
(5 rows)
```

The third argument names the time zone in which months begin. Without it, the session's zone is used, and an order placed around midnight on the last day could fall in either month.

### Why not extract(month)?

`extract(month FROM ordered_at)` gives 7 for July of *every* year, so grouping by it mixes July 2024 with July 2025. That is right for a question such as "which month is busiest in general?" and wrong for a time line. `date_trunc` keeps the year.

### Other intervals: date_bin

`date_trunc` knows only fixed units. For groups of 15 minutes, 6 hours or 10 days, use `date_bin(width, value, origin)`:

```sql
SELECT ordered_at,
       date_bin('6 hours', ordered_at, '2025-01-01 00:00+00') AS six_hour_block
FROM orders
WHERE order_id IN (9, 10, 11)
ORDER BY order_id;
```

```text
       ordered_at       |     six_hour_block
------------------------+------------------------
 2025-06-09 07:35:00+00 | 2025-06-09 06:00:00+00
 2025-06-21 13:00:00+00 | 2025-06-21 12:00:00+00
 2025-07-04 19:25:00+00 | 2025-07-04 18:00:00+00
(3 rows)
```

The blocks are counted from the origin you give. The width cannot contain months or years, since these have no fixed length.

## Showing empty periods

`GROUP BY` can only produce groups that have rows. A week without orders is simply absent, and a chart of the result would hide it. Generate the complete list of weeks and join the orders to it:

```sql
SELECT w.week::date AS week,
       count(o.order_id) AS orders
FROM generate_series(timestamp '2025-06-02', '2025-06-30', '1 week') AS w (week)
LEFT JOIN orders AS o
       ON o.ordered_at >= w.week AT TIME ZONE 'UTC'
      AND o.ordered_at <  (w.week + interval '1 week') AT TIME ZONE 'UTC'
GROUP BY w.week
ORDER BY w.week;
```

```text
    week    | orders
------------+--------
 2025-06-02 |      0
 2025-06-09 |      1
 2025-06-16 |      1
 2025-06-23 |      0
 2025-06-30 |      1
(5 rows)
```

Three details matter:

- `LEFT JOIN` keeps weeks without a match ([Module 7](../07-joins/02-outer-joins.md)).
- `count(o.order_id)` counts matched orders. `count(*)` would count 1 for an empty week, because the row for the week itself exists.
- The join uses a half-open range on the bare column, so an index on `ordered_at` can be used.

## Calculating with dates

Adding and subtracting were covered in [Module 3](../03-data-types/03-dates-times-and-time-zones.md#calculating-with-dates). Here are the recipes people look up most often:

```sql
SELECT d AS day,
       date_trunc('month', d)::date AS month_start,
       (date_trunc('month', d) + interval '1 month - 1 day')::date AS month_end,
       (date_trunc('month', d) + interval '1 month')::date AS next_month,
       d + (8 - extract(isodow FROM d)::integer) AS next_monday
FROM (VALUES (date '2025-02-10'), (date '2024-02-10')) AS t (d);
```

```text
    day     | month_start | month_end  | next_month | next_monday
------------+-------------+------------+------------+-------------
 2025-02-10 | 2025-02-01  | 2025-02-28 | 2025-03-01 | 2025-02-17
 2024-02-10 | 2024-02-01  | 2024-02-29 | 2024-03-01 | 2024-02-12
(2 rows)
```

The month end is found by going to the first of the *next* month and back one day. It handles leap years with no extra effort.

### Ages and durations

Subtraction and `age` answer different questions:

```sql
SELECT date '2025-07-22' - date '2019-06-17' AS days,
       age('2025-07-22', '2019-06-17') AS age,
       extract(year FROM age('2025-07-22', '2019-06-17')) AS full_years;
```

```text
 days |         age          | full_years
------+----------------------+------------
 2227 | 6 years 1 mon 5 days |          6
(1 row)
```

Subtraction gives an exact number of days. `age` gives years, months and days as a person would count them. For "how old is this customer?", use the full years of `age`. Dividing the days by 365 is wrong around birthdays, because of leap years.

For a duration as a single number, use `epoch`, which gives the total in seconds:

```sql
SELECT order_id,
       processed_at - ordered_at AS duration,
       extract(minute FROM processed_at - ordered_at) AS minute_part,
       extract(epoch FROM processed_at - ordered_at) / 60 AS total_minutes
FROM orders
JOIN payments USING (order_id)
WHERE order_id = 8;
```

```text
 order_id | duration | minute_part |     total_minutes
----------+----------+-------------+-----------------------
        8 | 17:15:00 |          15 | 1035.0000000000000000
(1 row)
```

`extract(minute ...)` returns only the minutes *part* of 17 hours and 15 minutes. This mistake makes long durations look short.

## From dates to text

`to_char` formats a date according to a pattern:

| Pattern | Gives | Pattern | Gives |
|---|---|---|---|
| `YYYY` | 2025 | `HH24` | 19 |
| `MM` | 07 | `HH12`, `HH` | 07 |
| `Mon`, `FMMonth` | Jul, July | `MI` | 25 |
| `DD`, `FMDD` | 04, 4 | `SS` | 00 |
| `Dy`, `FMDay` | Fri, Friday | `AM` | PM |

```sql
SELECT to_char(ordered_at, 'YYYY-MM-DD HH24:MI') AS iso_style,
       to_char(ordered_at, 'FMDay, FMDD FMMonth YYYY') AS long_form,
       to_char(ordered_at, 'HH24:MM') AS wrong_minutes
FROM orders
WHERE order_id = 11;
```

```text
    iso_style     |      long_form      | wrong_minutes
------------------+---------------------+---------------
 2025-07-04 19:25 | Friday, 4 July 2025 | 19:07
(1 row)
```

The last column shows a real classic. **`MM` is the month, and `MI` is the minutes.** The time was 19:25, not 19:07. It is easy to miss, because the result looks like a time.

Without `FM`, names are padded with spaces to a fixed width. To add plain words to a pattern, put them in double quotes: `'"Week" IW'`.

### Week numbers and years

By the ISO rules, week 1 is the week that contains the first Thursday of the year. The last days of December can therefore belong to week 1 of the *next* year:

```sql
SELECT d AS day,
       to_char(d, 'YYYY-IW') AS wrong,
       to_char(d, 'IYYY-IW') AS right
FROM (VALUES (date '2024-12-27'), (date '2024-12-30')) AS t (d);
```

```text
    day     |  wrong  |  right
------------+---------+---------
 2024-12-27 | 2024-52 | 2024-52
 2024-12-30 | 2024-01 | 2025-01
(2 rows)
```

With `YYYY`, 30 December 2024 is reported as the first week of 2024, almost a year away. `IW` always goes with `IYYY`. This error appears once a year, usually in a report that nobody is watching over the holidays.

## From text to dates

If the text is in ISO form, a cast is enough: `'2025-07-04'::date`. For anything else, say how to read it:

```sql
SELECT to_date('04/07/2025', 'DD/MM/YYYY') AS uk_date,
       to_date('4 Jul 2025', 'DD Mon YYYY') AS with_name,
       to_timestamp('04.07.2025 19:25', 'DD.MM.YYYY HH24:MI') AS moment;
```

```text
  uk_date   | with_name  |         moment
------------+------------+------------------------
 2025-07-04 | 2025-07-04 | 2025-07-04 19:25:00+00
(1 row)
```

`to_timestamp` returns a `timestamptz` and assumes the session's time zone. With a single number, `to_timestamp(1751657100)`, it converts a Unix time instead.

You can also build a date from numbers with `make_date(2025, 7, 4)`.

## Common filters

Keep the column alone, as [Filtering with WHERE](../04-query-fundamentals/02-filtering-with-where.md#filters-that-can-use-an-index) explained, and calculate the boundaries:

| Period | Condition |
|---|---|
| Today | `ordered_at >= current_date AND ordered_at < current_date + 1` |
| The last 7 days | `ordered_at >= now() - interval '7 days'` |
| This month | `ordered_at >= date_trunc('month', now())` |
| Last month | `ordered_at >= date_trunc('month', now()) - interval '1 month' AND ordered_at < date_trunc('month', now())` |

These use the session's time zone. "Last month" and "the last 30 days" are different periods. Agree on which one the report means.

## Differences in other databases

| Task | PostgreSQL | MySQL | SQL Server |
|---|---|---|---|
| Start of the month | `date_trunc('month', d)` | `DATE_FORMAT(d, '%Y-%m-01')` | `DATETRUNC(month, d)`, since 2022 |
| Add a month | `d + interval '1 month'` | `d + INTERVAL 1 MONTH` | `DATEADD(month, 1, d)` |
| Days between | `d2 - d1` | `DATEDIFF(d2, d1)` | `DATEDIFF(day, d1, d2)` |
| Format | `to_char` | `DATE_FORMAT` | `FORMAT` |

SQL Server's `DATEDIFF` counts *boundaries crossed*, not full units. `DATEDIFF(year, '2024-12-31', '2025-01-01')` is 1.

## Common mistakes

- **Writing `MM` for minutes.**
- **Combining `IW` with `YYYY`.**
- **Grouping by `extract(month ...)` for a time line**, mixing years.
- **Extracting `minute` or `hour` from an interval** to get the total.
- **Leaving empty periods out of a report.**
- **Calculating an age as days divided by 365.**
- **Forgetting the time zone in `date_trunc`.**

## Interview questions

<details>
<summary><strong>1. What is the difference between <code>extract</code> and <code>date_trunc</code>?</strong></summary>

`extract` returns one component as a number, such as 7 for July. `date_trunc` returns a timestamp at the start of the period, such as 2025-07-01 00:00. Use `date_trunc` for time lines, because it keeps the larger units, and `extract` to compare the same component across periods, such as sales by weekday.

</details>

<details>
<summary><strong>2. How do you include days with no sales in a daily report?</strong></summary>

Produce every day with `generate_series`, or use a calendar table, and `LEFT JOIN` the sales to it. Count a column of the sales table, not `count(*)`, and wrap sums in `coalesce(..., 0)`. Filters on the sales table must go in the join condition, since in `WHERE` they would remove the empty days again.

</details>

<details>
<summary><strong>3. How do you find the last day of a month?</strong></summary>

Truncate to the month, add one month and subtract one day: `(date_trunc('month', d) + interval '1 month - 1 day')::date`. For filtering you rarely need it. Use `< start of next month` instead.

</details>

<details>
<summary><strong>4. A weekly report shows a strange spike for week 1 every December. What is wrong?</strong></summary>

The week number is probably combined with the calendar year instead of the ISO year. The last days of December can belong to ISO week 1 of the following year, so with `YYYY-IW` they are added to week 1 of the old year. Use `IYYY-IW`, or group by `date_trunc('week', ...)`, which avoids week numbers.

</details>

## Exercises

**1.** On which weekdays are orders placed? Show the name of each day and the number of orders, from Monday to Sunday, in UTC.

<details>
<summary>Show answer</summary>

```sql
SELECT to_char(ordered_at AT TIME ZONE 'UTC', 'FMDay') AS weekday,
       count(*) AS orders
FROM orders
GROUP BY weekday, extract(isodow FROM ordered_at AT TIME ZONE 'UTC')
ORDER BY extract(isodow FROM ordered_at AT TIME ZONE 'UTC');
```

```text
  weekday  | orders
-----------+--------
 Monday    |      1
 Tuesday   |      3
 Wednesday |      3
 Thursday  |      2
 Friday    |      2
 Saturday  |      2
 Sunday    |      1
(7 rows)
```

Sorting by the name would be alphabetical, starting with Friday. Any day without orders would be missing. To show it, join to `generate_series(1, 7)`.

</details>

**2.** How many full years had each member of the Engineering department worked for the company on 1 July 2025?

<details>
<summary>Show answer</summary>

```sql
SELECT first_name, hired_on,
       extract(year FROM age('2025-07-01', hired_on)) AS full_years
FROM employees
WHERE department = 'Engineering'
ORDER BY hired_on;
```

```text
 first_name |  hired_on  | full_years
------------+------------+------------
 Marcus     | 2019-06-17 |          6
 Tomas      | 2020-09-01 |          4
 Yuki       | 2022-03-14 |          3
 Amara      | 2023-05-08 |          2
(4 rows)
```

</details>

**3.** A supplier's file contains the dates `'07/04/25'` and `'12/31/24'`. Which format is it? Convert both.

<details>
<summary>Show answer</summary>

The first is ambiguous, but the second can only be month, day, year. Assuming the whole file uses one format:

```sql
SELECT to_date('07/04/25', 'MM/DD/YY') AS first,
       to_date('12/31/24', 'MM/DD/YY') AS second;
```

```text
   first    |   second
------------+------------
 2025-07-04 | 2024-12-31
(1 row)
```

Look for a value above 12 to settle the order of day and month. If the file has none, ask the supplier. Do not guess.

</details>

**4.** Produce the last day of each month in the first half of 2024.

<details>
<summary>Show answer</summary>

```sql
SELECT (m + interval '1 month - 1 day')::date AS month_end
FROM generate_series(timestamp '2024-01-01', '2024-06-01', '1 month') AS m;
```

```text
 month_end
------------
 2024-01-31
 2024-02-29
 2024-03-31
 2024-04-30
 2024-05-31
 2024-06-30
(6 rows)
```

Generate the *first* days and calculate the ends from them. A series that starts on 31 January moves to 29 February and then stays on the 29th.

</details>

## Summary

- `date_trunc` gives the start of a period and is the tool for grouping by time. Name the time zone.
- `extract` gives one component. For total durations, use `epoch`.
- Use `generate_series` and `LEFT JOIN` to show periods without data.
- In patterns, `MI` is minutes and `MM` is months, and `IW` belongs with `IYYY`.
- Give `to_date` an explicit pattern for anything that is not in ISO form.

---

Previous: [Numeric Functions](02-numeric-functions.md) | [Module 5 contents](README.md) | Next: [CASE Expressions](04-case-expressions.md)
