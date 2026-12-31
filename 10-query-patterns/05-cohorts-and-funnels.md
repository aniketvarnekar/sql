# Cohorts and Funnels

Previous: [Pivoting and Unpivoting](04-pivoting-and-unpivoting.md) | [Module 10 contents](README.md) | Next: [Traversing Hierarchies and Graphs](06-traversing-hierarchies-and-graphs.md)

Two questions are asked in every company with an online product. Do customers come back? And where do we lose them on the way to a purchase? The first is answered by a **cohort analysis**, the second by a **funnel**. Neither needs new syntax. What they need is precise definitions, because a small change in the query can change the answer completely.

**You will learn to:**

- group customers by when they started, and follow each group over time
- distinguish "nobody came back" from "we cannot know yet"
- count how many users reach each step, in the right order
- calculate conversion rates that mean what they say

## Cohorts

A **cohort** is a group of people who started in the same period, for example everyone who first ordered in March. For each cohort, you count how many are still active one month later, two months later, and so on. This share is called **retention**.

Looking at all customers together can mislead. If many new customers arrive each month, the number of active customers grows even if hardly anyone returns. Cohorts reveal that.

### Step 1: when did each customer start?

```sql
SELECT customer_id,
       date_trunc('month', min(ordered_at) AT TIME ZONE 'UTC')::date AS cohort
FROM orders
WHERE customer_id IS NOT NULL
  AND status <> 'cancelled'
GROUP BY customer_id
ORDER BY cohort, customer_id;
```

```text
 customer_id |   cohort
-------------+------------
           1 | 2025-03-01
           2 | 2025-03-01
           3 | 2025-04-01
           5 | 2025-05-01
           6 | 2025-06-01
           7 | 2025-06-01
           4 | 2025-07-01
           8 | 2025-07-01
(8 rows)
```

Customer 4 belongs to July, because the order of April was cancelled. Whether a cancelled order counts as a start is a decision to agree on, and to write down.

### Step 2: when were they active?

For each order, calculate how many months have passed since the customer's first month. The month of the first order is number 0:

```sql
WITH active_months AS (
    SELECT DISTINCT customer_id,
           date_trunc('month', ordered_at AT TIME ZONE 'UTC')::date AS month
    FROM orders
    WHERE customer_id IS NOT NULL AND status <> 'cancelled'
),
with_cohort AS (
    SELECT customer_id, month, min(month) OVER (PARTITION BY customer_id) AS cohort
    FROM active_months
)
SELECT customer_id, cohort, month,
       12 * (extract(year FROM month) - extract(year FROM cohort))
           + extract(month FROM month) - extract(month FROM cohort) AS month_number
FROM with_cohort
WHERE customer_id <= 3
ORDER BY customer_id, month;
```

```text
 customer_id |   cohort   |   month    | month_number
-------------+------------+------------+--------------
           1 | 2025-03-01 | 2025-03-01 |            0
           1 | 2025-03-01 | 2025-07-01 |            4
           2 | 2025-03-01 | 2025-03-01 |            0
           2 | 2025-03-01 | 2025-05-01 |            2
           3 | 2025-04-01 | 2025-04-01 |            0
(5 rows)
```

`DISTINCT` is essential. A customer with five orders in a month is *one* active customer. The formula with years makes sure that December to January counts as one month.

### Step 3: the table

```sql
\pset null '-'
WITH active_months AS (
    SELECT DISTINCT customer_id,
           date_trunc('month', ordered_at AT TIME ZONE 'UTC')::date AS month
    FROM orders
    WHERE customer_id IS NOT NULL AND status <> 'cancelled'
),
numbered AS (
    SELECT customer_id,
           min(month) OVER w AS cohort,
           (12 * (extract(year FROM month) - extract(year FROM min(month) OVER w))
               + extract(month FROM month) - extract(month FROM min(month) OVER w))::int AS month_number
    FROM active_months
    WINDOW w AS (PARTITION BY customer_id)
),
sizes AS (
    SELECT cohort,
           (12 * (2025 - extract(year FROM cohort)) + 7 - extract(month FROM cohort))::int AS months_observed,
           count(*) FILTER (WHERE month_number = 0) AS customers,
           count(*) FILTER (WHERE month_number = 1) AS m1,
           count(*) FILTER (WHERE month_number = 2) AS m2,
           count(*) FILTER (WHERE month_number = 3) AS m3,
           count(*) FILTER (WHERE month_number = 4) AS m4
    FROM numbered
    GROUP BY cohort
)
SELECT to_char(cohort, 'YYYY-MM') AS cohort,
       customers,
       CASE WHEN months_observed >= 1 THEN 100 * m1 / customers END AS "month 1 %",
       CASE WHEN months_observed >= 2 THEN 100 * m2 / customers END AS "month 2 %",
       CASE WHEN months_observed >= 3 THEN 100 * m3 / customers END AS "month 3 %",
       CASE WHEN months_observed >= 4 THEN 100 * m4 / customers END AS "month 4 %"
FROM sizes
ORDER BY cohort;
```

```text
Null display is "-".
 cohort  | customers | month 1 % | month 2 % | month 3 % | month 4 %
---------+-----------+-----------+-----------+-----------+-----------
 2025-03 |         2 |         0 |        50 |         0 |        50
 2025-04 |         1 |         0 |         0 |         0 |         -
 2025-05 |         1 |         0 |         0 |         - |         -
 2025-06 |         2 |         0 |         - |         - |         -
 2025-07 |         2 |         - |         - |         - |         -
(5 rows)
```

Read a row from left to right to follow one group. In March, two customers started. One of them ordered again in month 2 (May), and one in month 4 (July). With so few customers the percentages mean nothing, but the query is the same for a million.

### Zero or unknown?

The data ends in July 2025, and `months_observed` counts the months from the cohort's start until then. For the cohort of June, month 2 would be August, which has not happened yet. A query that shows 0% there suggests that all customers were lost. The `CASE` with `months_observed` leaves these cells empty.

The last month needs caution as well. If July is not over yet, its figures are too low. Show only complete periods.

### Definitions to settle

| Question | Possible answers |
|---|---|
| What is a start? | Registration, first visit, first purchase |
| What is "active"? | Any visit, a purchase, a certain action |
| Returned *in* month 3, or *in or after* month 3? | The first can rise and fall. The second can only fall |
| Calendar months or 30-day periods? | A customer who starts on 31 March has a very short "month 0" |

## Funnels

A **funnel** shows how many users reach each step on the way to a goal:

```mermaid
flowchart LR
    A["Visit"] --> B["Add to cart"] --> C["Check out"] --> D["Pay"]
    A -.->|lost| X["Leave"]
    B -.->|lost| X
    C -.->|lost| X
```

The examples use these events of six users:

```sql
WITH events (user_id, step, at) AS (
    VALUES (1, 'visit', time '10:00'), (1, 'cart', '10:05'), (1, 'checkout', '10:08'), (1, 'pay', '10:10'),
           (2, 'visit', '10:00'), (2, 'cart', '10:20'),
           (3, 'visit', '11:00'),
           (4, 'visit', '11:00'), (4, 'cart', '11:02'), (4, 'checkout', '11:05'),
           (5, 'cart', '12:00'), (5, 'visit', '12:10'),
           (6, 'visit', '13:00'), (6, 'cart', '13:01'), (6, 'checkout', '13:04'), (6, 'pay', '13:30')
)
SELECT count(DISTINCT user_id) FILTER (WHERE step = 'visit') AS visit,
       count(DISTINCT user_id) FILTER (WHERE step = 'cart') AS cart,
       count(DISTINCT user_id) FILTER (WHERE step = 'checkout') AS checkout,
       count(DISTINCT user_id) FILTER (WHERE step = 'pay') AS pay
FROM events;
```

```text
 visit | cart | checkout | pay
-------+------+----------+-----
     6 |    5 |        3 |   2
(1 row)
```

`count(DISTINCT user_id)` counts people, not clicks. This simple version ignores the order of the steps, however. User 5 has a cart event *before* the visit, perhaps from an earlier session, and is counted as someone who went from visit to cart.

### Steps in the right order

For each user, find the first visit, then the first cart event *after* it, and so on. A chain of lateral joins expresses exactly that:

```sql
WITH events (user_id, step, at) AS (
    VALUES (1, 'visit', time '10:00'), (1, 'cart', '10:05'), (1, 'checkout', '10:08'), (1, 'pay', '10:10'),
           (2, 'visit', '10:00'), (2, 'cart', '10:20'),
           (3, 'visit', '11:00'),
           (4, 'visit', '11:00'), (4, 'cart', '11:02'), (4, 'checkout', '11:05'),
           (5, 'cart', '12:00'), (5, 'visit', '12:10'),
           (6, 'visit', '13:00'), (6, 'cart', '13:01'), (6, 'checkout', '13:04'), (6, 'pay', '13:30')
),
steps AS (
    SELECT v.user_id, v.visit_at, c.cart_at, k.checkout_at, p.pay_at
    FROM (SELECT user_id, min(at) AS visit_at FROM events WHERE step = 'visit' GROUP BY user_id) AS v
    CROSS JOIN LATERAL (SELECT min(at) AS cart_at FROM events AS e
                        WHERE e.user_id = v.user_id AND step = 'cart' AND at > v.visit_at) AS c
    CROSS JOIN LATERAL (SELECT min(at) AS checkout_at FROM events AS e
                        WHERE e.user_id = v.user_id AND step = 'checkout' AND at > c.cart_at) AS k
    CROSS JOIN LATERAL (SELECT min(at) AS pay_at FROM events AS e
                        WHERE e.user_id = v.user_id AND step = 'pay' AND at > k.checkout_at) AS p
),
totals AS (
    SELECT s.position, s.step, s.users
    FROM (SELECT count(visit_at) AS visit, count(cart_at) AS cart,
                 count(checkout_at) AS checkout, count(pay_at) AS pay FROM steps) AS t
    CROSS JOIN LATERAL (VALUES (1, 'visit', t.visit), (2, 'cart', t.cart),
                               (3, 'checkout', t.checkout), (4, 'pay', t.pay)) AS s (position, step, users)
)
SELECT step,
       users,
       round(100.0 * users / lag(users) OVER (ORDER BY position), 1) AS percent_of_previous,
       round(100.0 * users / first_value(users) OVER (ORDER BY position), 1) AS percent_of_first
FROM totals
ORDER BY position;
```

```text
   step   | users | percent_of_previous | percent_of_first
----------+-------+---------------------+------------------
 visit    |     6 |                     |            100.0
 cart     |     4 |                66.7 |             66.7
 checkout |     3 |                75.0 |             50.0
 pay      |     2 |                66.7 |             33.3
(4 rows)
```

The query combines several patterns from this course:

1. `steps` has one row per user, with the time of each step. A missing step gives `NULL`. Since a comparison with `NULL` is never true, all later steps are `NULL` as well. Nobody can skip a step.
2. `totals` counts the users for each step, and unpivots the columns into rows.
3. The main query calculates the rates with window functions.

`percent_of_previous` shows where the largest loss occurs. `percent_of_first` shows the overall conversion.

### A time limit

Is a purchase three weeks after the visit still part of the same funnel? Usually a limit is set, such as 24 hours. Add it to the conditions: `AND at <= v.visit_at + interval '1 day'`. State the limit in the report, because the rate depends on it directly.

### How long does a step take?

With one row per user, the durations are easy to obtain. Use the median, since a single user who comes back the next day distorts an average:

`percentile_cont(0.5) WITHIN GROUP (ORDER BY pay_at - checkout_at)`

## Comparing rates

If 40% of the users in one group convert and 45% in another, is that a real difference? With 20 users per group, that is 8 users against 9, which can easily be chance. Always show the number of users with each percentage, and leave the decision to a proper statistical test.

## Differences in other databases

The methods are portable. Month arithmetic differs: SQL Server has `DATEDIFF(month, a, b)`, MySQL `PERIOD_DIFF` and `TIMESTAMPDIFF`. Analytical systems such as ClickHouse have special functions for funnels and retention (`windowFunnel`, `retention`), and BigQuery and Snowflake users often work with `QUALIFY` and `IGNORE NULLS`.

## Common mistakes

- **Counting events and not people.**
- **Showing 0% for periods that have not happened yet.**
- **Including the current, incomplete month.**
- **Ignoring the order of the steps** in a funnel.
- **Comparing funnels with different time limits.**
- **Leaving definitions unwritten**, so that two reports show different numbers for "retention".

## Interview questions

<details>
<summary><strong>1. How do you calculate monthly retention?</strong></summary>

Determine each user's first active month (the cohort) and all distinct active months. Calculate the number of months between the two, group by cohort and month number, and divide the number of users by the size of the cohort. Leave cells empty if the period is not complete.

</details>

<details>
<summary><strong>2. Why look at cohorts and not at total active users?</strong></summary>

The total mixes new and old users. Strong growth can hide the fact that few return. Cohorts compare groups at the same age, and show whether newer groups behave better or worse than older ones.

</details>

<details>
<summary><strong>3. How do you build a funnel in which the steps must happen in order?</strong></summary>

For each user, find the time of the first step, then the first occurrence of the second step after that time, and so on, with lateral subqueries or successive joins. Count the users with a value for each step. If a time limit applies, add it to each condition.

</details>

<details>
<summary><strong>4. A funnel shows more users at step 3 than at step 2. How is that possible?</strong></summary>

The steps were counted independently, and some users reached step 3 without the event for step 2: through a direct link, because tracking failed, or because step 2 happened before the period began. Require the steps in order, or treat it as a sign of missing events.

</details>

## Exercises

**1.** How many customers of the bookstore were active, with an order that was not cancelled, in each month, and how many of them were new in that month?

<details>
<summary>Show answer</summary>

```sql
WITH active_months AS (
    SELECT DISTINCT customer_id, to_char(ordered_at AT TIME ZONE 'UTC', 'YYYY-MM') AS month
    FROM orders
    WHERE customer_id IS NOT NULL AND status <> 'cancelled'
),
with_first AS (
    SELECT customer_id, month, min(month) OVER (PARTITION BY customer_id) AS first_month
    FROM active_months
)
SELECT month,
       count(*) AS active,
       count(*) FILTER (WHERE month = first_month) AS new,
       count(*) FILTER (WHERE month <> first_month) AS returning
FROM with_first
GROUP BY month
ORDER BY month;
```

```text
  month  | active | new | returning
---------+--------+-----+-----------
 2025-03 |      2 |   2 |         0
 2025-04 |      1 |   1 |         0
 2025-05 |      2 |   1 |         1
 2025-06 |      2 |   2 |         0
 2025-07 |      3 |   2 |         1
(5 rows)
```

The text form `YYYY-MM` sorts correctly, so `min` gives the first month.

</details>

**2.** Build a funnel for the bookstore's customers: registered, ordered, received a delivery, wrote a review. First count each step independently. What do you notice?

<details>
<summary>Show answer</summary>

```sql
SELECT count(*) AS registered,
       count(*) FILTER (WHERE EXISTS (
           SELECT 1 FROM orders AS o WHERE o.customer_id = c.customer_id)) AS ordered,
       count(*) FILTER (WHERE EXISTS (
           SELECT 1 FROM orders AS o WHERE o.customer_id = c.customer_id AND o.status = 'delivered')) AS delivered,
       count(*) FILTER (WHERE EXISTS (
           SELECT 1 FROM reviews AS r WHERE r.customer_id = c.customer_id)) AS reviewed
FROM customers AS c;
```

```text
 registered | ordered | delivered | reviewed
------------+---------+-----------+----------
         10 |       8 |         5 |        7
(1 row)
```

More customers wrote a review than received a delivery. The steps do not depend on one another in the data: some customers reviewed a book from an order that is still marked as shipped. Either the status is out of date, or "delivered" is not a required step.

</details>

**3.** Change the cohort analysis so that it answers "what share of the customers ordered again *at any time* after their first month?" for each cohort.

<details>
<summary>Show answer</summary>

```sql
WITH active_months AS (
    SELECT DISTINCT customer_id, to_char(ordered_at AT TIME ZONE 'UTC', 'YYYY-MM') AS month
    FROM orders
    WHERE customer_id IS NOT NULL AND status <> 'cancelled'
),
per_customer AS (
    SELECT customer_id, min(month) AS cohort, count(*) > 1 AS returned
    FROM active_months
    GROUP BY customer_id
)
SELECT cohort,
       count(*) AS customers,
       count(*) FILTER (WHERE returned) AS returned,
       round(100.0 * count(*) FILTER (WHERE returned) / count(*), 1) AS percent
FROM per_customer
GROUP BY cohort
ORDER BY cohort;
```

```text
 cohort  | customers | returned | percent
---------+-----------+----------+---------
 2025-03 |         2 |        2 |   100.0
 2025-04 |         1 |        0 |     0.0
 2025-05 |         1 |        0 |     0.0
 2025-06 |         2 |        0 |     0.0
 2025-07 |         2 |        0 |     0.0
(5 rows)
```

Newer cohorts have had less time to return, so their values cannot be compared directly with those of older ones.

</details>

## Summary

- A cohort is a group with the same start. Count distinct people per period since then.
- Leave cells empty when the period has not happened yet.
- In a funnel, search for each step after the previous one, and count people.
- Definitions, time limits and group sizes belong in every report.

---

Previous: [Pivoting and Unpivoting](04-pivoting-and-unpivoting.md) | [Module 10 contents](README.md) | Next: [Traversing Hierarchies and Graphs](06-traversing-hierarchies-and-graphs.md)
