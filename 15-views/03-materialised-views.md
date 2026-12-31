# Materialised Views

Previous: [Updatable Views](02-updatable-views.md) | [Module 15 contents](README.md) | Next: [SQL Functions](../16-functions-procedures-and-triggers/01-sql-functions.md)

The dashboard shows the revenue of each day. Each time it is opened, the database adds up two million rows, although the figures for last year will never change. A **materialised view** stores the result of a query like a table. Reading it is very fast. The price is that the result is only as current as the last refresh.

**You will learn to:**

- create, index and refresh materialised views
- refresh without blocking readers
- schedule refreshes, and show how old the data is
- choose between a view, a materialised view and a summary table

## Creating and refreshing

```sql
BEGIN;
CREATE MATERIALIZED VIEW monthly_revenue AS
SELECT date_trunc('month', o.ordered_at AT TIME ZONE 'UTC')::date AS month,
       count(DISTINCT o.order_id) AS orders,
       sum(oi.quantity * oi.unit_price) AS revenue
FROM orders AS o
JOIN order_items AS oi ON oi.order_id = o.order_id
WHERE o.status <> 'cancelled'
GROUP BY month;

SELECT * FROM monthly_revenue ORDER BY month;

UPDATE orders SET status = 'cancelled' WHERE order_id = 14;
SELECT * FROM monthly_revenue WHERE month = '2025-07-01';

REFRESH MATERIALIZED VIEW monthly_revenue;
SELECT * FROM monthly_revenue WHERE month = '2025-07-01';
ROLLBACK;
```

```text
BEGIN
SELECT 5
   month    | orders | revenue
------------+--------+---------
 2025-03-01 |      3 |  110.96
 2025-04-01 |      1 |   34.75
 2025-05-01 |      3 |  141.97
 2025-06-01 |      2 |  138.50
 2025-07-01 |      4 |  162.73
(5 rows)

UPDATE 1
   month    | orders | revenue
------------+--------+---------
 2025-07-01 |      4 |  162.73
(1 row)

REFRESH MATERIALIZED VIEW
   month    | orders | revenue
------------+--------+---------
 2025-07-01 |      3 |   80.74
(1 row)

ROLLBACK
```

After the cancellation, the materialised view still showed the old value. Only `REFRESH` ran the query again and replaced the content:

![The ordinary view follows every change, the materialised view only each refresh.](images/refresh-timeline.svg)

*Figure 1. Between two refreshes, the materialised view is out of date.*

PostgreSQL never refreshes on its own. You cannot change individual rows either. `INSERT`, `UPDATE` and `DELETE` on a materialised view are errors.

The time zone is stated explicitly for a reason. `date_trunc` on a `timestamptz` uses the time zone of the session. In a materialised view, that would be the time zone of whoever happened to run the refresh.

## What it brings

I measured this with the daily revenue from two million sales, in 700 groups:

| | View | Materialised view |
|---|---|---|
| Find the best day | 137 ms | 0.2-0.4 ms |
| Refresh | Not needed | 134 ms |
| Storage | None | 112 kB (the table has 100 MB) |
| Age of the data | Current | Since the last refresh |

One refresh costs as much as one query on the ordinary view. So a materialised view is worthwhile if the result is **read much more often than it is refreshed**. It is of little use if everyone looks at the report once a day.

A materialised view can have indexes like a table. That is a second advantage over an ordinary view, for which this is not possible:

```sql
BEGIN;
CREATE MATERIALIZED VIEW book_ratings AS
SELECT book_id, count(*) AS reviews, round(avg(rating), 2) AS average
FROM reviews
GROUP BY book_id;

CREATE UNIQUE INDEX book_ratings_book_id_key ON book_ratings (book_id);
CREATE INDEX book_ratings_average_idx ON book_ratings (average DESC);

SELECT b.title, r.average, r.reviews
FROM book_ratings AS r
JOIN books AS b ON b.book_id = r.book_id
ORDER BY r.average DESC, r.reviews DESC, b.title
LIMIT 3;
ROLLBACK;
```

```text
BEGIN
SELECT 8
CREATE INDEX
CREATE INDEX
          title          | average | reviews
-------------------------+---------+---------
 Bread and Salt          |    5.00 |       1
 Designing Small Systems |    5.00 |       1
 Queries in Practice     |    4.33 |       3
(3 rows)

ROLLBACK
```

> [!TIP]
> Run `ANALYZE` on a large materialised view after creating it and after a refresh that changes much. The planner needs statistics on it, as on any table. Autovacuum does this too, but with a delay.

## Refreshing without blocking

An ordinary `REFRESH` takes an `ACCESS EXCLUSIVE` lock. For as long as it runs, nobody can read the materialised view. If the query takes two minutes, the dashboard stands still for two minutes.

`REFRESH MATERIALIZED VIEW CONCURRENTLY` calculates the new result next to the old one, compares them, and changes only the rows that differ. Reading remains possible throughout:

```sql
BEGIN;
CREATE MATERIALIZED VIEW book_ratings AS
SELECT book_id, round(avg(rating), 2) AS average FROM reviews GROUP BY book_id;
SAVEPOINT s;
REFRESH MATERIALIZED VIEW CONCURRENTLY book_ratings;
ROLLBACK TO s;

CREATE UNIQUE INDEX ON book_ratings (book_id);
REFRESH MATERIALIZED VIEW CONCURRENTLY book_ratings;
ROLLBACK;
```

```text
BEGIN
SELECT 8
SAVEPOINT
ERROR:  cannot refresh materialized view "public.book_ratings" concurrently
HINT:  Create a unique index with no WHERE clause on one or more columns of the materialized view.
ROLLBACK
CREATE INDEX
REFRESH MATERIALIZED VIEW
ROLLBACK
```

I tested this with a refresh that takes 1.5 seconds. A read that began shortly after it had to wait 1.1 seconds with the ordinary variant. With `CONCURRENTLY`, it took 40 ms, including the time to connect.

It needs a unique index without a `WHERE` condition, on columns rather than expressions, to match old and new rows. The materialised view must also already have content.

| | `REFRESH` | `REFRESH ... CONCURRENTLY` |
|---|---|---|
| Others can read | No | Yes |
| Requires a unique index | No | Yes |
| Writes | Everything again | Only the differences |
| Suitable | At night, or if nearly all rows change | During operation, if few rows change |
| Leaves behind dead rows | No | Yes, for `VACUUM` |

Two refreshes of the same materialised view never run at the same time. The second one waits.

## Who starts the refresh?

| Method | Suitable for |
|---|---|
| A scheduler: cron, or that of your platform | Most cases |
| The extension `pg_cron` | If the schedule should live in the database |
| At the end of an import | Data that arrives in one go, such as once a night |
| A trigger on the table | Practically never |

The trigger looks tempting, but would run the complete query for *every* change to the table, and make each order wait for it.

The interval should be clearly longer than the refresh. If one takes four minutes and is started every five, the database is busy with little else.

### How old is the data?

Users should be able to see this. Otherwise, they will look for errors in figures that are simply an hour old. PostgreSQL does not record the time of the last refresh, so do it yourself, in the same transaction:

```sql
BEGIN;
CREATE TABLE refresh_log (view_name text PRIMARY KEY, refreshed_at timestamptz NOT NULL);
CREATE MATERIALIZED VIEW order_counts AS SELECT status, count(*) AS orders FROM orders GROUP BY status;

REFRESH MATERIALIZED VIEW order_counts;
INSERT INTO refresh_log VALUES ('order_counts', now())
ON CONFLICT (view_name) DO UPDATE SET refreshed_at = excluded.refreshed_at;

SELECT view_name, now() - refreshed_at < interval '1 hour' AS is_fresh FROM refresh_log;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
SELECT 4
REFRESH MATERIALIZED VIEW
INSERT 0 1
  view_name   | is_fresh
--------------+----------
 order_counts | t
(1 row)

ROLLBACK
```

A column `now() AS refreshed_at` in the materialised view itself would be simpler. But with `CONCURRENTLY`, every row would then be different at every refresh, and all of them would be rewritten.

Monitor this table as well. A refresh that has been failing for three weeks causes no error on the dashboard. It simply shows old figures.

## Changing a materialised view

There is no `CREATE OR REPLACE MATERIALIZED VIEW`. Create the new one alongside, and then swap the two:

```sql
BEGIN;
CREATE MATERIALIZED VIEW stock_value AS
SELECT category_id, sum(stock * price) AS value FROM books GROUP BY category_id;

CREATE MATERIALIZED VIEW stock_value_new AS
SELECT category_id, sum(stock) AS copies, sum(stock * price) AS value FROM books GROUP BY category_id;
CREATE UNIQUE INDEX ON stock_value_new (category_id);

DROP MATERIALIZED VIEW stock_value;
ALTER MATERIALIZED VIEW stock_value_new RENAME TO stock_value;
SELECT * FROM stock_value ORDER BY value DESC LIMIT 2;
ROLLBACK;
```

```text
BEGIN
SELECT 10
SELECT 10
CREATE INDEX
DROP MATERIALIZED VIEW
ALTER MATERIALIZED VIEW
 category_id | copies |  value
-------------+--------+---------
           5 |     50 | 1450.00
           9 |     25 |  862.50
(2 rows)

ROLLBACK
```

In production, the slow creation comes first, on its own. Only the `DROP` and the renaming belong together in one short transaction. Grant the rights again as well.

`WITH NO DATA` creates a materialised view without running the query, which keeps migrations short. Until the first refresh, reading it is an error:

```sql
BEGIN;
CREATE MATERIALIZED VIEW later AS SELECT count(*) AS orders FROM orders WITH NO DATA;
SELECT matviewname, ispopulated FROM pg_matviews WHERE matviewname = 'later';
SELECT * FROM later;
ROLLBACK;
```

```text
BEGIN
CREATE MATERIALIZED VIEW
 matviewname | ispopulated
-------------+-------------
 later       | f
(1 row)

ERROR:  materialized view "later" has not been populated
HINT:  Use the REFRESH MATERIALIZED VIEW command.
ROLLBACK
```

## The alternative: a summary table

A refresh always calculates **everything** again, even if only today's figures have changed. With two billion rows, this is no longer reasonable. Then use an ordinary table, and recalculate only the part that has changed:

```sql
BEGIN;
CREATE TEMP TABLE daily_revenue (day date PRIMARY KEY, revenue numeric NOT NULL);

PREPARE refresh_days (date, date) AS
INSERT INTO daily_revenue (day, revenue)
SELECT (o.ordered_at AT TIME ZONE 'UTC')::date, sum(oi.quantity * oi.unit_price)
FROM orders AS o
JOIN order_items AS oi ON oi.order_id = o.order_id
WHERE o.status <> 'cancelled'
  AND o.ordered_at >= $1::timestamp AT TIME ZONE 'UTC'
  AND o.ordered_at < $2::timestamp AT TIME ZONE 'UTC'
GROUP BY 1
ON CONFLICT (day) DO UPDATE SET revenue = excluded.revenue;

EXECUTE refresh_days ('2025-01-01', '2025-08-01');
UPDATE order_items SET quantity = 3 WHERE order_id = 13;
EXECUTE refresh_days ('2025-07-15', '2025-08-01');
SELECT * FROM daily_revenue WHERE day >= '2025-07-15' ORDER BY day;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
PREPARE
INSERT 0 13
UPDATE 1
INSERT 0 3
    day     | revenue
------------+---------
 2025-07-15 |   52.75
 2025-07-19 |   29.97
 2025-07-22 |   81.99
(3 rows)

ROLLBACK
```

The second call read only the second half of July. It can be repeated any number of times without counting anything twice, because it replaces values and does not add to them.

It has a gap. If *all* orders of a day are cancelled, the query returns no row for that day, and the old value remains. Therefore delete the period first, in the same transaction, and then insert it again. You also have to decide how far back changes can occur. The materialised view does not have these problems. It is slower but always complete.

Which one, and when?

```mermaid
flowchart TD
    A["Query is too slow"] --> B{"Do an index or a<br/>better query help?"}
    B -->|yes| V["Ordinary view or query"]
    B -->|no| C{"May the result<br/>be out of date?"}
    C -->|"no"| T["Column or table maintained<br/>with each change"]
    C -->|yes| D{"Is recalculating everything<br/>fast enough?"}
    D -->|yes| M["Materialised view"]
    D -->|no| S["Summary table,<br/>recalculated in parts"]
```

| | Always current | Fast to read | Effort |
|---|---|---|---|
| View | Yes | No | Minimal |
| Materialised view | No | Yes | Low: schedule and monitor |
| Summary table | No | Yes | Medium: your own logic |
| [Maintained with each change](../13-data-modelling/05-denormalisation.md) | Yes | Yes | High: triggers, locks, checks |

For dashboards, it is often enough to refresh the past at night, and to calculate today's figures live from the table. A `UNION ALL` of the two gives a complete and current picture.

## Further points

- **Rights:** a refresh may be run by the owner or, from version 17, by a role with the `MAINTAIN` privilege. The query runs with the rights of the owner.
- **Standby servers** receive the content automatically, but cannot refresh it themselves, as they are read-only.
- **Dependencies** work as with ordinary views. A table cannot be dropped as long as a materialised view uses it.
- **Chains** are possible, but must be refreshed in the right order. PostgreSQL does not do this for you.
- **Personal data:** if you delete a customer, they remain in the materialised view until the next refresh.

## Differences in other databases

- **Oracle** can refresh materialised views incrementally or at every commit, and can use them automatically for suitable queries (*query rewrite*).
- **SQL Server** has indexed views, which are always current, but slow down writes and have many restrictions.
- **MySQL** and **SQLite** have no materialised views. A table and a scheduled job are used instead.
- **PostgreSQL extensions**: `pg_ivm` updates incrementally, and TimescaleDB has *continuous aggregates* for time series.

## Common mistakes

- **Not refreshing**, because one expects it to happen automatically.
- **`REFRESH` without `CONCURRENTLY`** during the day.
- **A refresh in a trigger.**
- **No indication of how old the data is**, and no monitoring.
- **A materialised view in place of a missing index.**
- **Using it for data that must be current**, such as stock at checkout.

## Interview questions

<details>
<summary><strong>1. What is the difference between a view and a materialised view?</strong></summary>

A view stores only a query, which is executed on each access, so the data is current. A materialised view stores the result, can be indexed and is fast to read, but is out of date until it is refreshed. It needs storage and a schedule.

</details>

<details>
<summary><strong>2. What does <code>REFRESH MATERIALIZED VIEW CONCURRENTLY</code> do, and what does it require?</strong></summary>

It calculates the new result separately and applies only the differences, so that others can continue to read. It requires a unique index on columns that covers all rows, and existing content. It causes dead rows, and can be slower if much has changed.

</details>

<details>
<summary><strong>3. When would you choose a summary table over a materialised view?</strong></summary>

If the complete recalculation takes too long or is needed too often, and only a small, recent part changes. The table is updated only for this part. In return, I have to handle late changes, deletions and repetitions myself.

</details>

<details>
<summary><strong>4. A dashboard shows wrong figures, but the query is correct. It reads a materialised view. What do you check?</strong></summary>

When it was last refreshed successfully, whether the scheduled job is running or failing, whether materialised views it depends on were refreshed first, and whether the time zone of the calculation is right. Then I compare the content with the result of the query itself.

</details>

## Exercises

**1.** Create a materialised view `customer_spending` with the customer number and the total amount spent, without cancelled orders. Prepare it for `CONCURRENTLY`, and show the three best customers.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE MATERIALIZED VIEW customer_spending AS
SELECT o.customer_id, sum(oi.quantity * oi.unit_price) AS spent
FROM orders AS o
JOIN order_items AS oi ON oi.order_id = o.order_id
WHERE o.status <> 'cancelled' AND o.customer_id IS NOT NULL
GROUP BY o.customer_id;
CREATE UNIQUE INDEX ON customer_spending (customer_id);
REFRESH MATERIALIZED VIEW CONCURRENTLY customer_spending;
SELECT * FROM customer_spending ORDER BY spent DESC LIMIT 3;
ROLLBACK;
```

```text
BEGIN
SELECT 8
CREATE INDEX
REFRESH MATERIALIZED VIEW
 customer_id | spent
-------------+--------
           2 | 134.48
           1 |  86.96
           4 |  81.99
(3 rows)

ROLLBACK
```

Guest orders without a customer are excluded.

</details>

**2.** Choose a solution for each case: (a) the number of unread messages in the header of each page, (b) annual report by region, opened a few times a month, (c) the list of the most popular articles on the front page, (d) sensor readings per hour, with 100 million new rows per day.

<details>
<summary>Show answer</summary>

- (a) It must be current. A query with a suitable index, or a counter that is maintained with each change.
- (b) An ordinary view. If it takes one minute, that hardly matters. If it disturbs others, run it on a standby server.
- (c) A materialised view, refreshed every few minutes with `CONCURRENTLY`.
- (d) A summary table per hour. A complete recalculation would soon be impossible.

</details>

**3.** Find out which locks an ordinary and a `CONCURRENTLY` refresh take on the materialised view.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE MATERIALIZED VIEW lock_test AS SELECT 1 AS id;
CREATE UNIQUE INDEX ON lock_test (id);
COMMIT;

BEGIN;
REFRESH MATERIALIZED VIEW CONCURRENTLY lock_test;
SELECT mode FROM pg_locks
WHERE relation = 'lock_test'::regclass AND pid = pg_backend_pid() ORDER BY mode;
ROLLBACK;

BEGIN;
REFRESH MATERIALIZED VIEW lock_test;
SELECT mode FROM pg_locks
WHERE relation = 'lock_test'::regclass AND pid = pg_backend_pid() ORDER BY mode;
ROLLBACK;
DROP MATERIALIZED VIEW lock_test;
```

```text
BEGIN
SELECT 1
CREATE INDEX
COMMIT
BEGIN
REFRESH MATERIALIZED VIEW
       mode
------------------
 AccessShareLock
 ExclusiveLock
 RowExclusiveLock
(3 rows)

ROLLBACK
BEGIN
REFRESH MATERIALIZED VIEW
        mode
---------------------
 AccessExclusiveLock
 ExclusiveLock
 ShareLock
(3 rows)

ROLLBACK
DROP MATERIALIZED VIEW
```

The strongest lock matters. `ExclusiveLock` allows others to read. `AccessExclusiveLock` does not.

</details>

## Summary

- A materialised view stores a result. It is fast to read, and out of date until the next `REFRESH`.
- `CONCURRENTLY` keeps it readable, and needs a unique index.
- Schedule the refresh, monitor it, and show how old the data is.
- If the complete recalculation becomes too expensive, use a summary table.
- First check whether an index is enough.

---

Previous: [Updatable Views](02-updatable-views.md) | [Module 15 contents](README.md) | Next: [SQL Functions](../16-functions-procedures-and-triggers/01-sql-functions.md)
