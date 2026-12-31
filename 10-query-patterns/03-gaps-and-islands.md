# Gaps and Islands

Previous: [Finding and Removing Duplicates](02-finding-and-removing-duplicates.md) | [Module 10 contents](README.md) | Next: [Pivoting and Unpivoting](04-pivoting-and-unpivoting.md)

Some questions are about sequences: how many days in a row did a user log in? When was the server down, and for how long? Which invoice numbers are missing? The unbroken stretches are called **islands**, and the spaces between them **gaps**. All these questions have the same solution at heart: *mark where something new begins, and count the marks*.

**You will learn to:**

- find missing values in a sequence
- group consecutive days or equal states into one row
- divide events into sessions
- merge overlapping periods

## Finding gaps

Which invoice numbers are missing? `lead` compares each number with the next one:

```sql
WITH invoices (number) AS (
    VALUES (1), (2), (3), (6), (7), (10)
),
pairs AS (
    SELECT number, lead(number) OVER (ORDER BY number) AS next_number
    FROM invoices
)
SELECT number + 1 AS gap_from, next_number - 1 AS gap_to
FROM pairs
WHERE next_number > number + 1
ORDER BY gap_from;
```

```text
 gap_from | gap_to
----------+--------
        4 |      5
        8 |      9
(2 rows)
```

For the last number, `next_number` is `NULL`, and the row is left out. This returns one row per gap, and works for any size.

If you want each missing value individually, compare with a complete series:

```sql
SELECT n AS missing
FROM generate_series(1, 10) AS n
EXCEPT
SELECT number FROM (VALUES (1), (2), (3), (6), (7), (10)) AS invoices (number)
ORDER BY missing;
```

```text
 missing
---------
       4
       5
       8
       9
(4 rows)
```

> [!NOTE]
> Gaps in the ids of a normal table are no cause for concern. A sequence never gives back a number after a failed insert ([Module 11](../11-tables-and-constraints/06-identity-sequences-and-generated-columns.md#why-there-are-gaps)). If the law requires numbers without gaps, as for invoices in many countries, they need [a different mechanism](../11-tables-and-constraints/06-identity-sequences-and-generated-columns.md#numbers-without-gaps).

## Islands of consecutive values

A user visited the site on days 1, 2, 3, 6, 7 and 10. How long was each streak?

![Subtracting the row number from the day gives the same value for all days of an island.](images/islands.svg)

*Figure 1. The difference identifies the island.*

Number the days in order. Within a streak, the day and its number both grow by one, so their *difference* stays the same. It has no meaning of its own, but it is the same for all rows of an island, and you can group by it:

```sql
WITH visits (day) AS (
    VALUES (date '2025-06-01'), ('2025-06-02'), ('2025-06-03'), ('2025-06-06'), ('2025-06-07'), ('2025-06-10')
),
numbered AS (
    SELECT day, day - row_number() OVER (ORDER BY day)::int AS island
    FROM visits
)
SELECT min(day) AS from_day, max(day) AS to_day, count(*) AS days
FROM numbered
GROUP BY island
ORDER BY from_day;
```

```text
  from_day  |   to_day   | days
------------+------------+------
 2025-06-01 | 2025-06-03 |    3
 2025-06-06 | 2025-06-07 |    2
 2025-06-10 | 2025-06-10 |    1
(3 rows)
```

For several users, add `PARTITION BY user_id` to the window, and `user_id` to the `GROUP BY`. If a user can have several visits on one day, reduce them to distinct days first. Otherwise the numbers grow faster than the days, and the streak breaks.

## The general method

The trick with the difference works only for steps of equal size. The following method solves *every* problem of this kind, in three steps:

1. **Mark** each row that starts something new, by comparing it with the previous one (`lag`).
2. **Count the marks** with a running total. Every row now has the number of its island.
3. **Group** by that number.

### Periods with the same state

A monitor records the state of a server every minute. When was it down?

```sql
WITH checks (minute, state) AS (
    VALUES (1, 'up'), (2, 'up'), (3, 'down'), (4, 'down'), (5, 'down'), (6, 'up'), (7, 'down'), (8, 'up')
),
marked AS (
    SELECT minute, state,
           CASE WHEN state IS DISTINCT FROM lag(state) OVER (ORDER BY minute) THEN 1 ELSE 0 END AS is_new
    FROM checks
),
numbered AS (
    SELECT minute, state, sum(is_new) OVER (ORDER BY minute ROWS UNBOUNDED PRECEDING) AS island
    FROM marked
)
SELECT state, min(minute) AS from_minute, max(minute) AS to_minute, count(*) AS checks
FROM numbered
GROUP BY island, state
ORDER BY from_minute;
```

```text
 state | from_minute | to_minute | checks
-------+-------------+-----------+--------
 up    |           1 |         2 |      2
 down  |           3 |         5 |      3
 up    |           6 |         6 |      1
 down  |           7 |         7 |      1
 up    |           8 |         8 |      1
(5 rows)
```

`GROUP BY state` alone would have combined all "down" rows, although there were two separate failures. `IS DISTINCT FROM` handles the first row, where `lag` returns `NULL`, and marks it as new.

While you are building such a query, look at the result of each step. The CTE `numbered` shows how the marks turn into islands:

```sql
WITH checks (minute, state) AS (
    VALUES (1, 'up'), (2, 'up'), (3, 'down'), (4, 'down'), (5, 'up')
),
marked AS (
    SELECT minute, state,
           CASE WHEN state IS DISTINCT FROM lag(state) OVER (ORDER BY minute) THEN 1 ELSE 0 END AS is_new
    FROM checks
)
SELECT minute, state, is_new, sum(is_new) OVER (ORDER BY minute ROWS UNBOUNDED PRECEDING) AS island
FROM marked
ORDER BY minute;
```

```text
 minute | state | is_new | island
--------+-------+--------+--------
      1 | up    |      1 |      1
      2 | up    |      0 |      1
      3 | down  |      1 |      2
      4 | down  |      0 |      2
      5 | up    |      1 |      3
(5 rows)
```

### Sessions

Web analytics combine page views into **sessions**. A new session starts when more than 30 minutes have passed since the user's previous view. Only the condition in step 1 changes:

```sql
WITH views (user_id, viewed_at) AS (
    VALUES (1, timestamp '2025-06-01 09:00'), (1, '2025-06-01 09:10'), (1, '2025-06-01 09:35'),
           (1, '2025-06-01 11:00'), (1, '2025-06-01 11:05'), (2, '2025-06-01 09:20')
),
marked AS (
    SELECT user_id, viewed_at,
           CASE
               WHEN viewed_at - lag(viewed_at) OVER (PARTITION BY user_id ORDER BY viewed_at)
                    <= interval '30 minutes' THEN 0
               ELSE 1
           END AS is_new
    FROM views
),
numbered AS (
    SELECT user_id, viewed_at,
           sum(is_new) OVER (PARTITION BY user_id ORDER BY viewed_at ROWS UNBOUNDED PRECEDING) AS session
    FROM marked
)
SELECT user_id, session, min(viewed_at) AS started, max(viewed_at) - min(viewed_at) AS duration, count(*) AS views
FROM numbered
GROUP BY user_id, session
ORDER BY user_id, session;
```

```text
 user_id | session |       started       | duration | views
---------+---------+---------------------+----------+-------
       1 |       1 | 2025-06-01 09:00:00 | 00:35:00 |     3
       1 |       2 | 2025-06-01 11:00:00 | 00:05:00 |     2
       2 |       1 | 2025-06-01 09:20:00 | 00:00:00 |     1
(3 rows)
```

The condition is written so that the first view of each user, for which the difference is `NULL`, falls into `ELSE` and starts a session.

## Merging overlapping periods

A room has six bookings, some of which overlap. When is it occupied?

![Meetings A to D merge into 9:00 to 11:30, and E and F into 13:00 to 15:00.](images/merging-intervals.svg)

*Figure 2. Six meetings form two blocks.*

It seems natural to compare each start with the end of the row before. That is wrong. Meeting C lies entirely within B. When D begins at 10:50, C is over, but B is still running. Compare with the **latest end of all previous rows**:

```sql
WITH meetings (name, starts, ends) AS (
    VALUES ('A', time '09:00', time '10:30'), ('B', '10:00', '11:00'), ('C', '10:15', '10:45'),
           ('D', '10:50', '11:30'), ('E', '13:00', '14:00'), ('F', '14:00', '15:00')
),
marked AS (
    SELECT name, starts, ends,
           CASE
               WHEN starts <= max(ends) OVER (
                        ORDER BY starts, ends ROWS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING
                    ) THEN 0
               ELSE 1
           END AS is_new
    FROM meetings
),
numbered AS (
    SELECT name, starts, ends, sum(is_new) OVER (ORDER BY starts, ends ROWS UNBOUNDED PRECEDING) AS block
    FROM marked
)
SELECT min(starts) AS from_time, max(ends) AS to_time, string_agg(name, ', ' ORDER BY starts) AS meetings
FROM numbered
GROUP BY block
ORDER BY from_time;
```

```text
 from_time | to_time  |  meetings
-----------+----------+------------
 09:00:00  | 11:30:00 | A, B, C, D
 13:00:00  | 15:00:00 | E, F
(2 rows)
```

Use `<=` if meetings that only touch, such as E and F, should be merged, and `<` if they should stay separate.

If the periods are stored as [ranges](../03-data-types/07-range-types.md), PostgreSQL does all of this for you:

```sql
WITH meetings (during) AS (
    VALUES (tsrange('2025-06-01 09:00', '2025-06-01 10:30')), (tsrange('2025-06-01 10:00', '2025-06-01 11:00')),
           (tsrange('2025-06-01 13:00', '2025-06-01 14:00')), (tsrange('2025-06-01 14:00', '2025-06-01 15:00'))
)
SELECT unnest(range_agg(during)) AS occupied
FROM meetings;
```

```text
                   occupied
-----------------------------------------------
 ["2025-06-01 09:00:00","2025-06-01 11:00:00")
 ["2025-06-01 13:00:00","2025-06-01 15:00:00")
(2 rows)
```

`range_agg` merges ranges that overlap or touch. It does not tell you which rows went into each block, so the longer method is still needed when you want to count them or add something up.

## Performance

These queries read the rows once, in order. As long as all windows have the same partition and order, one sort serves them all, however many steps there are. The old approach, a self join that compares each row with all others, is far slower and should be replaced where you find it.

If new events arrive constantly, do not calculate all sessions again each time. Process only the users with new events, or limit the period, and begin early enough to include sessions that were already open.

## Differences in other databases

- The general method works in all systems with window functions.
- Subtracting a number from a date is written `DATEADD(day, -n, day)` in SQL Server and `DATE_SUB(day, INTERVAL n DAY)` in MySQL.
- `range_agg` exists only in PostgreSQL, from version 14.
- **Oracle** and **Snowflake** offer `MATCH_RECOGNIZE`, a language for patterns in ordered rows, which handles islands and more complex sequences.

## Common mistakes

- **Comparing with the end of the previous row** when merging periods.
- **Grouping by the state only**, which combines separate periods.
- **Several rows per day** in the method with the difference.
- **Forgetting `PARTITION BY`** in one of the two windows.
- **Treating the first row as a continuation**, because `lag` returned `NULL`.

## Interview questions

<details>
<summary><strong>1. How do you find the longest streak of consecutive login days for each user?</strong></summary>

Take the distinct days per user, calculate `day - row_number() OVER (PARTITION BY user_id ORDER BY day)` and group by user and this difference. Count the days per group, and take the maximum per user.

</details>

<details>
<summary><strong>2. Describe the general solution for gaps and islands.</strong></summary>

Compare each row with the previous one using `lag`, and set a mark of 1 where a new island begins. A running sum of the marks numbers the islands. Then group by that number. Only the condition for a new island differs between problems.

</details>

<details>
<summary><strong>3. How do you merge overlapping intervals?</strong></summary>

Sort by the start. A new block begins if the start is later than the maximum end of *all* previous rows, calculated with a window from `UNBOUNDED PRECEDING` to `1 PRECEDING`. A running sum numbers the blocks, and `min(start)` and `max(end)` give their limits. Comparing only with the previous row fails when one interval contains another. In PostgreSQL, `range_agg` does this directly.

</details>

<details>
<summary><strong>4. How would you calculate sessions with a 30-minute timeout?</strong></summary>

Partition by user, order by time, and mark a row if it is the first one or came more than 30 minutes after the previous one. The running sum of the marks is the session number. The user and this number together identify the session.

</details>

## Exercises

**1.** Divide the bookstore's orders into busy periods. A new period begins when more than 14 days have passed since the previous order. Show the first and last day and the number of orders.

<details>
<summary>Show answer</summary>

```sql
WITH marked AS (
    SELECT order_id,
           ordered_at,
           ordered_at::date AS day,
           CASE
               WHEN ordered_at::date - lag(ordered_at::date) OVER (ORDER BY ordered_at, order_id) <= 14 THEN 0
               ELSE 1
           END AS is_new
    FROM orders
),
numbered AS (
    SELECT day, sum(is_new) OVER (ORDER BY ordered_at, order_id ROWS UNBOUNDED PRECEDING) AS period
    FROM marked
)
SELECT min(day) AS from_day, max(day) AS to_day, count(*) AS orders
FROM numbered
GROUP BY period
ORDER BY from_day;
```

```text
  from_day  |   to_day   | orders
------------+------------+--------
 2025-03-02 | 2025-03-05 |      2
 2025-03-20 | 2025-04-11 |      3
 2025-05-06 | 2025-07-22 |      9
(3 rows)
```

</details>

**2.** From the server states in this chapter, find only the failures that lasted at least two checks.

<details>
<summary>Show answer</summary>

```sql
WITH checks (minute, state) AS (
    VALUES (1, 'up'), (2, 'up'), (3, 'down'), (4, 'down'), (5, 'down'), (6, 'up'), (7, 'down'), (8, 'up')
),
marked AS (
    SELECT minute, state,
           CASE WHEN state IS DISTINCT FROM lag(state) OVER (ORDER BY minute) THEN 1 ELSE 0 END AS is_new
    FROM checks
),
numbered AS (
    SELECT minute, state, sum(is_new) OVER (ORDER BY minute ROWS UNBOUNDED PRECEDING) AS island
    FROM marked
)
SELECT min(minute) AS from_minute, max(minute) AS to_minute
FROM numbered
WHERE state = 'down'
GROUP BY island
HAVING count(*) >= 2;
```

```text
 from_minute | to_minute
-------------+-----------
           3 |         5
(1 row)
```

The condition on the state must come *after* the islands have been numbered. If you removed the "up" rows first, the two failures would become neighbours.

</details>

**3.** Using the merged blocks 9:00 to 11:30 and 13:00 to 15:00, find all free time on a day that runs from 8:00 to 18:00. Which function puts the start of the next block next to the end of the current one?

<details>
<summary>Show answer</summary>

```sql
WITH blocks (from_time, to_time) AS (
    VALUES (time '08:00', time '08:00'), ('09:00', '11:30'), ('13:00', '15:00'), ('18:00', '18:00')
),
pairs AS (
    SELECT to_time AS free_from, lead(from_time) OVER (ORDER BY from_time) AS free_to
    FROM blocks
)
SELECT free_from, free_to
FROM pairs
WHERE free_to > free_from
ORDER BY free_from;
```

```text
 free_from | free_to
-----------+----------
 08:00:00  | 09:00:00
 11:30:00  | 13:00:00
 15:00:00  | 18:00:00
(3 rows)
```

`lead` gives the start of the next block. Empty blocks at the beginning and end of the day make sure that the time before the first and after the last meeting is included.

</details>

## Summary

- For gaps, compare each value with the next one.
- For consecutive days, the day minus the row number identifies the streak.
- In general: mark each new beginning, count the marks, and group.
- When merging periods, compare with the latest end so far.

---

Previous: [Finding and Removing Duplicates](02-finding-and-removing-duplicates.md) | [Module 10 contents](README.md) | Next: [Pivoting and Unpivoting](04-pivoting-and-unpivoting.md)
