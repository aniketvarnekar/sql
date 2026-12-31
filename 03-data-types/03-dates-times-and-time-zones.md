# Dates, Times and Time Zones

Previous: [Text and Collations](02-text-and-collations.md) | [Module 3 contents](README.md) | Next: [Boolean, UUID and Binary](04-boolean-uuid-and-binary.md)

An order placed at 23:30 in London on Monday was placed on Tuesday in Mumbai. Both statements are true, and a system that does not keep them apart will produce reports nobody can reconcile. Time is the area where a poor choice of type does the most lasting damage, because once the time zone is lost it usually cannot be recovered.

**You will learn to:**

- choose the right type for a moment, a date or a duration
- explain what `timestamptz` really stores
- convert between time zones in both directions
- avoid the traps of clock changes, month ends and `BETWEEN`

## The types

| Type | Holds | Example | Use for |
|---|---|---|---|
| `date` | A calendar day | `2025-07-04` | Birthdays, due dates |
| `timestamptz` | A moment in time | `2025-07-04 19:25:00+00` | When something happened |
| `timestamp` | A date and clock time, with no zone | `2025-07-04 19:25:00` | Local times whose zone is kept elsewhere |
| `time` | A time of day | `09:30:00` | Opening hours |
| `interval` | A length of time | `2 days 03:00:00` | Durations |

`timestamptz` is short for `timestamp with time zone`, and `timestamp` for `timestamp without time zone`. There is also `timetz`, which the PostgreSQL documentation itself advises against.

**The rule:** record events with `timestamptz`. The rest of this chapter explains why, and when to break it.

## What timestamptz stores

The name misleads almost everyone. `timestamptz` does **not** store a time zone. It stores a single instant, internally in UTC (Coordinated Universal Time, the world's reference clock). The zone matters only on the way in and on the way out.

![Three inputs with different offsets are the same instant. PostgreSQL stores one UTC value and shows it in each session's time zone.](images/timestamptz-storage.svg)

*Figure 1. One instant, many clocks.*

Here is one order seen by three sessions with different settings:

```sql
SET timezone TO 'UTC';
SELECT ordered_at FROM orders WHERE order_id = 11;
SET timezone TO 'Asia/Tokyo';
SELECT ordered_at FROM orders WHERE order_id = 11;
SET timezone TO 'America/New_York';
SELECT ordered_at FROM orders WHERE order_id = 11;
```

```text
SET
       ordered_at
------------------------
 2025-07-04 19:25:00+00
(1 row)

SET
       ordered_at
------------------------
 2025-07-05 04:25:00+09
(1 row)

SET
       ordered_at
------------------------
 2025-07-04 15:25:00-04
(1 row)
```

Nothing in the table changed. `+00`, `+09` and `-04` are offsets from UTC, and all three lines describe the same moment.

`SET` lasts until you disconnect. Run `SET timezone TO 'UTC';` now, and again after each later example that changes the zone, because the other results in this course are shown in UTC.

`timestamp`, without a zone, stores only what the clock showed. It is not a moment, because the clock showed that time somewhere, but the value does not say where. It even throws away an offset if you provide one:

```sql
SELECT '2025-07-05 00:55+05:30'::timestamptz AS moment,
       '2025-07-05 00:55+05:30'::timestamp AS offset_ignored;
```

```text
         moment         |   offset_ignored
------------------------+---------------------
 2025-07-04 19:25:00+00 | 2025-07-05 00:55:00
(1 row)
```

The second value has silently lost five and a half hours. Both types take 8 bytes, so `timestamp` does not even save space.

> [!TIP]
> Always include an offset or a zone when you write a `timestamptz` literal. Without one, PostgreSQL assumes the session's time zone, so the same statement can store different moments on different machines.

## Converting with AT TIME ZONE

`AT TIME ZONE` does two opposite things, depending on the type of its input:

| Input | Means | Result |
|---|---|---|
| `timestamptz AT TIME ZONE 'X'` | "What did clocks in X show at this moment?" | `timestamp` |
| `timestamp AT TIME ZONE 'X'` | "Clocks in X showed this. What moment was it?" | `timestamptz` |

```sql
SELECT ordered_at,
       ordered_at AT TIME ZONE 'Asia/Kolkata' AS clock_in_india,
       (timestamp '2025-07-05 00:55' AT TIME ZONE 'Asia/Kolkata') AS moment
FROM orders
WHERE order_id = 11;
```

```text
       ordered_at       |   clock_in_india    |         moment
------------------------+---------------------+------------------------
 2025-07-04 19:25:00+00 | 2025-07-05 00:55:00 | 2025-07-04 19:25:00+00
(1 row)
```

Use full names such as `Asia/Kolkata` or `Europe/London`, not abbreviations or fixed offsets. A name includes the history of the zone's clock changes. An abbreviation such as `IST` is ambiguous, since it is used for India, Ireland and Israel, and PostgreSQL reads it as Israel by default. The view `pg_timezone_names` lists the valid names.

### Which day was it?

Grouping by day only makes sense once you say *whose* day. Order 13 was placed late in the evening, UTC:

```sql
SELECT order_id,
       (ordered_at AT TIME ZONE 'UTC')::date AS day_in_utc,
       (ordered_at AT TIME ZONE 'Asia/Kolkata')::date AS day_in_india
FROM orders
WHERE order_id IN (13, 14)
ORDER BY order_id;
```

```text
 order_id | day_in_utc | day_in_india
----------+------------+--------------
       13 | 2025-07-19 | 2025-07-20
       14 | 2025-07-22 | 2025-07-22
(2 rows)
```

Writing `ordered_at::date` uses the session's time zone, so a daily report can change when it is run from a different computer. Name the zone in every report.

## Clock changes

Many countries move their clocks twice a year. Some local times then never happen, and others happen twice:

![In London, 01:00 to 02:00 does not exist on 30 March 2025, and happens twice on 26 October 2025.](images/clock-changes.svg)

*Figure 2. A missing hour and a repeated hour.*

An instant stored as `timestamptz` is never ambiguous, because UTC has no such changes. The trouble arises when you calculate with local time. "One day later" and "24 hours later" are different things:

```sql
SET timezone TO 'Europe/London';
SELECT timestamptz '2025-03-29 12:00' + interval '1 day'    AS one_day_later,
       timestamptz '2025-03-29 12:00' + interval '24 hours' AS after_24_hours;
```

```text
SET
     one_day_later      |     after_24_hours
------------------------+------------------------
 2025-03-30 12:00:00+01 | 2025-03-30 13:00:00+01
(1 row)
```

The clocks went forward that night. One day later it is noon again, although only 23 hours have passed. Say `1 day` for "same time tomorrow", and `24 hours` for elapsed time.

### When timestamptz is the wrong choice

For something that has *happened*, a UTC instant is a complete record. A *future* appointment is different. "The meeting is at 09:00 in Paris next June" is an agreement about a clock on a wall. Governments change time zone rules, sometimes at a few weeks' notice, and if they do, the stored UTC instant would be wrong.

For future local events, store what was agreed: a `timestamp` for the local time, plus the zone's name in a `text` column. Calculate the instant when you need it. Other uses for zoneless types are birthdays (`date`) and opening hours (`time`), since a shop that opens at nine opens at nine all year.

## Calculating with dates

| Expression | Result |
|---|---|
| `date - date` | `integer`, a number of days |
| `date + integer` | `date` |
| `timestamptz - timestamptz` | `interval` |
| `timestamptz + interval` | `timestamptz` |
| `date + interval` | `timestamp`, not `date` |

```sql
SELECT order_id,
       processed_at - ordered_at AS time_to_pay,
       processed_at::date - ordered_at::date AS days
FROM orders
JOIN payments USING (order_id)
WHERE order_id IN (7, 8)
ORDER BY order_id;
```

```text
 order_id | time_to_pay | days
----------+-------------+------
        7 | 00:01:00    |    0
        8 | 17:15:00    |    1
(2 rows)
```

### Months have different lengths

Adding a month moves to the same day of the next month, or to its last day if there is no such day:

```sql
SELECT date '2025-01-31' + interval '1 month' AS one_step,
       date '2025-01-31' + interval '2 months' AS two_months,
       date '2025-01-31' + interval '1 month' + interval '1 month' AS two_steps;
```

```text
      one_step       |     two_months      |      two_steps
---------------------+---------------------+---------------------
 2025-02-28 00:00:00 | 2025-03-31 00:00:00 | 2025-03-28 00:00:00
(1 row)
```

The last two are different. For a subscription billed on the 31st, always calculate from the *original* date, `start + n * interval '1 month'`. Adding a month to the previous bill moves every later bill to the 28th.

PostgreSQL keeps months, days and smaller units separately inside an `interval`, because a month is not a fixed number of days, and a day not always 24 hours.

## Filtering by time

To find everything in a period, use a **half-open** range: include the start and exclude the end. `BETWEEN` includes both ends and causes a classic bug:

```sql
SELECT count(*) FILTER (WHERE ordered_at BETWEEN '2025-07-01' AND '2025-07-22') AS with_between,
       count(*) FILTER (WHERE ordered_at >= '2025-07-01'
                          AND ordered_at <  '2025-07-23') AS half_open
FROM orders;
```

```text
 with_between | half_open
--------------+-----------
            3 |         4
(1 row)
```

These literals have no offset, so they mean midnight in the session's time zone, which is UTC here. The date `'2025-07-22'` becomes midnight at the *start* of the 22nd, so `BETWEEN` misses order 14, placed at 12:40 that day. Do not try to fix it with `'2025-07-22 23:59:59'`, which misses the last second. With half-open ranges, consecutive periods meet exactly, with no gap and no overlap.

Compare the column itself, as here, and avoid wrapping it as in `ordered_at::date = '2025-07-22'`. The wrapped form prevents the use of an ordinary index on `ordered_at`.

`BETWEEN` is safe for plain `date` columns, because there is no time of day to lose.

## Writing dates down

Use the ISO 8601 form, `YYYY-MM-DD`. Every other form is open to misunderstanding: `03/04/2025` is 4 March to an American and 3 April to nearly everyone else. PostgreSQL decides by a setting called `DateStyle`:

```sql
SET datestyle TO 'ISO, MDY';
SELECT '03/04/2025'::date AS month_first;
SET datestyle TO 'ISO, DMY';
SELECT '03/04/2025'::date AS day_first;
```

```text
SET
 month_first
-------------
 2025-03-04
(1 row)

SET
 day_first
------------
 2025-04-03
(1 row)
```

Impossible dates are refused, which is one more reason not to store dates as text:

```sql
SELECT '2025-02-30'::date;
```

```text
ERROR:  date/time field value out of range: "2025-02-30"
LINE 1: SELECT '2025-02-30'::date;
               ^
```

## What time is it now?

| Function | Returns |
|---|---|
| `now()`, `current_timestamp` | The start of the current *transaction* |
| `statement_timestamp()` | The start of the current statement |
| `clock_timestamp()` | The actual time, at each call |
| `current_date` | Today, in the session's time zone |

`now()` does not move during a transaction. That is useful, since all rows inserted together get the same time, but it makes `now()` useless for measuring how long something takes:

```sql
BEGIN;
SELECT now() = transaction_timestamp() AS now_is_transaction_start;
SELECT pg_sleep(0.05) IS NOT NULL AS waited;
SELECT now() = transaction_timestamp() AS now_has_not_moved,
       clock_timestamp() > now() AS real_time_has_moved;
COMMIT;
```

```text
BEGIN
 now_is_transaction_start
--------------------------
 t
(1 row)

 waited
--------
 t
(1 row)

 now_has_not_moved | real_time_has_moved
-------------------+---------------------
 t                 | t
(1 row)

COMMIT
```

## Common mistakes

- **Using `timestamp` for events.** It works until a second time zone, a server move or a clock change.
- **Storing dates as text.** Sorting, checking and arithmetic all stop working.
- **Storing the UTC offset and believing you stored the zone.** `+01:00` could be London in summer or Paris in winter.
- **Using `BETWEEN` with timestamps.**
- **Grouping by `ordered_at::date` without naming a zone.**
- **Adding a month repeatedly instead of calculating from the start.**

## Interview questions

<details>
<summary><strong>1. What is the difference between <code>timestamp</code> and <code>timestamptz</code>?</strong></summary>

`timestamptz` represents an instant. Input is converted to UTC using its offset or the session's zone, and output is converted to the session's zone. `timestamp` stores a date and clock time with no reference to any zone, and ignores an offset in its input. Both take 8 bytes, and neither stores a time zone. Use `timestamptz` for events.

</details>

<details>
<summary><strong>2. How would you count orders per day for a business in India when times are stored as <code>timestamptz</code>?</strong></summary>

Convert to local time before taking the date: `GROUP BY (ordered_at AT TIME ZONE 'Asia/Kolkata')::date`. Using `ordered_at::date` would depend on the session's time zone. To filter, convert the boundaries instead of the column, so that an index can still be used: `ordered_at >= timestamp '2025-07-01' AT TIME ZONE 'Asia/Kolkata'`.

</details>

<details>
<summary><strong>3. Why is a half-open range better than <code>BETWEEN</code> for timestamps?</strong></summary>

`BETWEEN` includes its upper bound, and a bare date means midnight at the start of that day, so almost the whole last day is lost. A half-open range, `>= start AND < next_start`, covers the period exactly, whatever the precision, and adjacent periods neither overlap nor leave gaps.

</details>

<details>
<summary><strong>4. How would you store an appointment at 10:00 in New York next year?</strong></summary>

As a local `timestamp` together with the zone name `America/New_York`. The agreement is about local time, and the offset could change if the rules change. You can also keep a calculated `timestamptz` for sorting and reminders, and recalculate it when time zone data is updated.

</details>

<details>
<summary><strong>5. What does <code>now()</code> return if you call it twice in one transaction?</strong></summary>

The same value both times: the start time of the transaction. For the actual time at the moment of the call, use `clock_timestamp()`.

</details>

## Exercises

**1.** Order 1 was placed at `2025-03-02 10:15:00+00` by Asha, who lives in Mumbai. What time was it on the clock there?

<details>
<summary>Show answer</summary>

```sql
SELECT ordered_at AT TIME ZONE 'Asia/Kolkata' AS local_time
FROM orders
WHERE order_id = 1;
```

```text
     local_time
---------------------
 2025-03-02 15:45:00
(1 row)
```

India is five and a half hours ahead of UTC. The zone is named after Kolkata and covers the whole country.

</details>

**2.** Write a query for orders placed in May 2025, UTC, that would still be right if an order had been placed at 23:59:59.7 on 31 May.

<details>
<summary>Show answer</summary>

```sql
SELECT order_id, ordered_at
FROM orders
WHERE ordered_at >= '2025-05-01 00:00+00'
  AND ordered_at <  '2025-06-01 00:00+00'
ORDER BY ordered_at;
```

```text
 order_id |       ordered_at
----------+------------------------
        6 | 2025-05-06 20:10:00+00
        7 | 2025-05-14 11:55:00+00
        8 | 2025-05-28 16:45:00+00
(3 rows)
```

</details>

**3.** How many days had each of the first three customers been registered when they placed their first order?

<details>
<summary>Show answer</summary>

```sql
SELECT c.first_name,
       min((o.ordered_at AT TIME ZONE 'UTC')::date) - c.joined_on AS days_until_first_order
FROM customers AS c
JOIN orders AS o ON o.customer_id = c.customer_id
WHERE c.customer_id <= 3
GROUP BY c.customer_id, c.first_name, c.joined_on
ORDER BY c.customer_id;
```

```text
 first_name | days_until_first_order
------------+------------------------
 Asha       |                     51
 Ben        |                     49
 Chloe      |                     60
(3 rows)
```

Subtracting two dates gives a whole number of days.

</details>

**4.** A company in London pays its night staff by `shift_end - shift_start`, with both columns of type `timestamp`. On which nights is someone paid the wrong amount?

<details>
<summary>Show answer</summary>

On the two nights when the clocks change. In spring, a shift from 22:00 to 06:00 lasts seven hours but is calculated as eight. In autumn, it lasts nine hours and is also calculated as eight. With `timestamptz`, the subtraction gives the time that really passed.

</details>

## Summary

- Use `timestamptz` for events, `date` for days, and `interval` for durations.
- `timestamptz` stores an instant, not a zone. Zones apply on input and output.
- `AT TIME ZONE` converts in both directions, depending on the input type. Use full zone names.
- Say whose day you mean when grouping by date.
- Filter with `>= start AND < end`.
- For future local events, store the local time and the zone's name.

---

Previous: [Text and Collations](02-text-and-collations.md) | [Module 3 contents](README.md) | Next: [Boolean, UUID and Binary](04-boolean-uuid-and-binary.md)
