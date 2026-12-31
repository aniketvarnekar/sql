# Counting and Reporting Queries

Previous: [Common Anti-Patterns](03-common-anti-patterns.md) | [Module 21 contents](README.md) | Next: [Table Partitioning](05-table-partitioning.md)

"1 to 20 of 1,000,000 results." The first number costs a fraction of a millisecond, and the last one more than the rest of the page. Counting and summarising have to touch many rows, and an index helps only to a limited extent. The solution is usually to ask a different question, or to answer it in advance.

**You will learn to:**

- choose the cheapest form of counting that is still good enough
- calculate several key figures in one pass
- prepare reports with summary tables
- estimate from a sample

## Why count(\*) is not free

PostgreSQL has no stored number of rows. [Each transaction can see a different number](../18-storage-internals/02-mvcc-and-row-visibility.md), so it has to be counted each time. The time grows with the table: 24 ms for a million rows from memory, and thus about 2.4 seconds for 100 million.

`count(*)`, `count(1)` and `count(primary_key)` return the same number. `count(*)` is the fastest, as no value has to be looked at.

## What do you really need?

| Question | Solution | Time |
|---|---|---|
| Exactly how many? | `count(*)` | 24 ms |
| Is there at least one? | `EXISTS` | 0.02 ms |
| Are there more than 1,000? | Count with a limit | 3 ms |
| About how many are in the table? | Statistics | 0.02 ms |
| About how many match the filter? | The planner's estimate | below 1 ms |
| Is there a next page? | Fetch one row more than you show | no extra effort |

### Counting with a limit

Search engines show "more than 1,000 results". Counting stops as soon as this is certain:

```sql
SELECT count(*) AS found, count(*) > 1000 AS more
FROM (SELECT 1 FROM large.orders WHERE status = 'pending' LIMIT 1001) AS x;
```

```text
 found | more
-------+------
  1001 | t
(1 row)
```

### The table's size from the statistics

```sql
SELECT reltuples::bigint AS estimated FROM pg_class WHERE oid = 'large.orders'::regclass;
```

```text
 estimated
-----------
   1000000
(1 row)
```

`VACUUM` and `ANALYZE` update this value. In between, it is slightly out of date, and it is -1 for a table that has never been analysed. For a dashboard, it is ideal.

### The planner's estimate

With a filter, the planner itself can be asked. This function returns its estimate:

```sql
BEGIN;
CREATE FUNCTION estimated_rows(p_query text) RETURNS bigint
LANGUAGE plpgsql AS $$
DECLARE
    v_plan json;
BEGIN
    EXECUTE 'EXPLAIN (FORMAT JSON) ' || p_query INTO v_plan;
    RETURN (v_plan -> 0 -> 'Plan' ->> 'Plan Rows')::bigint;
END $$;

CREATE TEMP TABLE recent_orders AS SELECT * FROM large.orders WHERE order_id <= 20000;
ANALYZE recent_orders;
SELECT estimated_rows($$SELECT * FROM recent_orders WHERE status = 'shipped'$$) AS estimated,
       (SELECT count(*) FROM recent_orders WHERE status = 'shipped') AS exact;
ROLLBACK;
```

```text
BEGIN
CREATE FUNCTION
SELECT 20000
ANALYZE
 estimated | exact
-----------+-------
       400 |   400
(1 row)

ROLLBACK
```

A practical combination: if the estimate is small, count exactly, otherwise show "about 48,000". The estimate is only as good as the [statistics](../20-query-planner/05-statistics-and-row-estimates.md).

> [!CAUTION]
> The function executes the text that it is given. Never pass on user input to it.

### A counter of your own

If the exact number is needed constantly, store it: in a column, maintained by a trigger, or by the application in the same transaction. This makes every write more expensive, and [a counter that everyone updates becomes a bottleneck](../13-data-modelling/05-denormalisation.md#counters-under-heavy-load).

## Several figures in one pass

Dashboards often send one query per tile. Four counts read the table four times. With `FILTER`, once is enough:

```sql
SELECT count(*) FILTER (WHERE status = 'pending') AS pending,
       count(*) FILTER (WHERE status = 'shipped') AS shipped,
       count(*) FILTER (WHERE status = 'cancelled') AS cancelled,
       count(*) FILTER (WHERE status = 'delivered') AS delivered
FROM large.orders;
```

```text
 pending | shipped | cancelled | delivered
---------+---------+-----------+-----------
   10000 |   20000 |     25000 |    945000
(1 row)
```

150 ms for the four queries, and 67 ms for this one. If the individual conditions are rare and have an index of their own, separate queries can be faster.

## count(DISTINCT ...)

Counting different values is more expensive, as the database has to recognise duplicates. It sorts the values, and does not run in parallel. If an index on the column exists, it delivers the order: 36 ms for 100,000 different customers in a million orders. For other cases, try the alternative:

```text
SELECT count(*) FROM (SELECT DISTINCT customer_id FROM large.orders) AS x;
```

It can use a hash table and several processes. With the index, however, it was slower here (104 ms). So measure it for your case.

Numbers of different values cannot be added up. "Different visitors per day" does not give the visitors per week. If you need this for huge amounts, the extension `hll` offers estimates that can be combined.

## Preparing reports

A report over all orders reads all orders, and an index does not change this:

| Turnover per month, over almost 3 years | Rows read | Time |
|---|---|---|
| Directly from `orders` | 1,000,000 | 459 ms |
| From a summary per day | 1,042 | 0.4 ms |

The summary contains one row per day. Everything that consists of whole days can be calculated from it: weeks, months, years.

```sql
BEGIN;
CREATE MATERIALIZED VIEW daily_sales AS
SELECT date_trunc('day', ordered_at, 'UTC') AS day, count(*) AS orders, sum(total) AS turnover
FROM large.orders
GROUP BY 1;

SELECT count(*) AS days FROM daily_sales;

SELECT date_trunc('month', day, 'UTC') AS month,
       sum(orders) AS orders,
       round(sum(turnover) / sum(orders), 2) AS average_total
FROM daily_sales
WHERE day >= '2025-01-01' AND day < '2025-04-01'
GROUP BY 1
ORDER BY 1;
ROLLBACK;
```

```text
BEGIN
SELECT 1042
 days
------
 1042
(1 row)

         month          | orders | average_total
------------------------+--------+---------------
 2025-01-01 00:00:00+00 |  29760 |        102.49
 2025-02-01 00:00:00+00 |  26880 |        102.49
 2025-03-01 00:00:00+00 |  29760 |        102.50
(3 rows)

ROLLBACK
```

Store **sums and counts, and not averages**. An average of averages is wrong if the days have different numbers of orders. With the sum and the count, you can calculate every average correctly.

### How is the summary kept up to date?

| Method | Up to date | Effort |
|---|---|---|
| [Materialised view](../15-views/03-materialised-views.md), refreshed regularly | Minutes to hours old | Small, but everything is recalculated |
| [Summary table](../15-views/03-materialised-views.md#the-alternative-a-summary-table), only the last days recalculated | Minutes old | Medium, and fast even with large tables |
| Trigger on every write | Immediately | Slows down writing |
| Summary for past days, plus today live | Immediately | Medium |

The last method is often the best compromise, as past days hardly change any more. The query returns two partial sums, which the application or an outer query adds up:

```sql
BEGIN;
CREATE INDEX od ON large.orders (ordered_at);
CREATE TEMP TABLE daily_sales AS
SELECT date_trunc('day', ordered_at, 'UTC') AS day, sum(total) AS turnover
FROM large.orders
WHERE ordered_at < '2025-11-07'
GROUP BY 1;

EXPLAIN (COSTS OFF)
SELECT sum(turnover) FROM daily_sales WHERE day >= '2025-11-01'
UNION ALL
SELECT sum(total) FROM large.orders WHERE ordered_at >= '2025-11-07';
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
SELECT 1041
                                          QUERY PLAN
----------------------------------------------------------------------------------------------
 Append
   ->  Aggregate
         ->  Seq Scan on daily_sales
               Filter: (day >= '2025-11-01 00:00:00+00'::timestamp with time zone)
   ->  Aggregate
         ->  Index Scan using od on orders
               Index Cond: (ordered_at >= '2025-11-07 00:00:00+00'::timestamp with time zone)
(7 rows)

ROLLBACK
```

## Estimating from a sample

For averages and shares, a sample is often enough:

```sql
SELECT round(avg(total), 2) AS from_sample
FROM large.orders TABLESAMPLE SYSTEM (1) REPEATABLE (1);
SELECT round(avg(total), 2) AS exact FROM large.orders;
```

```text
 from_sample
-------------
      102.49
(1 row)

 exact
--------
 102.50
(1 row)
```

1% of the pages, 0.9 ms in place of 54 ms, and a deviation in the second decimal place of the average. `REPEATABLE` makes the selection reproducible.

Caution: `SYSTEM` picks whole pages. If neighbouring rows are similar, for example because they come from the same day, the sample is less accurate. Rare values can be missing completely.

## Reports and daily operation

Long evaluations compete with the short queries of the application for memory and processors. They also hold an old snapshot, which [hinders vacuum](../18-storage-internals/03-vacuum-bloat-and-wraparound.md).

```mermaid
flowchart TD
    A["Report is slow"] --> B{"Does it need<br/>all rows?"}
    B -->|no| C["Index, narrower<br/>range"]
    B -->|yes| D{"Same question<br/>repeatedly?"}
    D -->|yes| E["Summary table or<br/>materialised view"]
    D -->|no| F{"Is an estimate<br/>enough?"}
    F -->|yes| G["Sample"]
    F -->|no| H{"Disturbs daily<br/>operation?"}
    H -->|yes| I["Read replica or<br/>data warehouse"]
    H -->|no| J["More work_mem and<br/>parallel workers"]
```

Replicas are covered in [Module 25](../25-operations/04-replication.md), and the structure of a data warehouse in [Module 13](../13-data-modelling/08-star-schemas-and-analytics.md).

## Differences in other databases

- **MySQL** (InnoDB) also has to count. The older engine MyISAM stored the number, which is why some still believe that `COUNT(*)` is free.
- **SQL Server** can use columnstore indexes, which speed up evaluations over many rows considerably, and *indexed views*, which are always up to date.
- **Oracle** can use materialised views automatically for suitable queries (*query rewrite*).
- Estimated numbers of different values are built in elsewhere: `APPROX_COUNT_DISTINCT` in SQL Server, Oracle and BigQuery.

## Common mistakes

- **Showing the exact total on every page of a list.**
- **Storing averages in a summary.**
- **Adding up numbers of different values.**
- **One query per tile on the dashboard.**
- **Calculating daily values without a fixed time zone.**

## Interview questions

<details>
<summary><strong>1. Why is <code>count(*)</code> slow in PostgreSQL, and what are the alternatives?</strong></summary>

Because of multi-version concurrency control, there is no single valid number, so the rows or index entries have to be gone through. Alternatives: `EXISTS`, counting with a limit, `reltuples`, the planner's estimate, a maintained counter, or leaving out the number.

</details>

<details>
<summary><strong>2. A report over 500 million rows takes three minutes, and is opened every hour. What do you do?</strong></summary>

I calculate a summary per day or hour in advance, with sums and counts, and update only the latest sections. The report then reads a few thousand rows. If today's values are needed immediately, I add them live. If the evaluations are varied, a replica or a data warehouse is suitable.

</details>

<details>
<summary><strong>3. Why should a summary table not contain averages?</strong></summary>

Averages cannot be combined: the mean of two daily averages is wrong if the days have different numbers of rows. With sum and count, the average can be calculated correctly for any period.

</details>

<details>
<summary><strong>4. How do you show "next page" without knowing the total number?</strong></summary>

I fetch one row more than are displayed, for example 21 for 20. If the 21st exists, there is a next page. This costs practically nothing.

</details>

## Exercises

**1.** With one query, calculate for the bookstore: the number of books, how many are out of stock, how many cost more than 20, and the average price.

<details>
<summary>Show answer</summary>

```sql
SELECT count(*) AS books,
       count(*) FILTER (WHERE stock = 0) AS out_of_stock,
       count(*) FILTER (WHERE price > 20) AS over_20,
       round(avg(price), 2) AS average_price
FROM books;
```

```text
 books | out_of_stock | over_20 | average_price
-------+--------------+---------+---------------
    12 |            1 |       5 |         22.39
(1 row)
```

</details>

**2.** On Monday, there were 10 orders with an average of 50, and on Tuesday 90 orders with an average of 100. What is the average of both days?

<details>
<summary>Show answer</summary>

(10 × 50 + 90 × 100) / 100 = 95, and not 75. For this, you need the sums, 500 and 9,000, and the counts.

</details>

**3.** The admin page shows "Customers: 1,204,331" at the top of every page, and the query takes 200 ms. Suggest two solutions.

<details>
<summary>Show answer</summary>

Show `reltuples` rounded, such as "about 1.2 million", or store the exact value for a few minutes in the application's cache. Nobody makes a decision that depends on the last digit.

</details>

## Summary

- First clarify how exact the number has to be. "At least one", "more than 1,000" and "about" are much cheaper.
- `FILTER` calculates several figures in one pass.
- For repeated reports, prepare a summary per day, with sums and counts.
- Combine the summary of past days with today's live data.
- Samples are enough for averages, and not for rare values.

---

Previous: [Common Anti-Patterns](03-common-anti-patterns.md) | [Module 21 contents](README.md) | Next: [Table Partitioning](05-table-partitioning.md)
