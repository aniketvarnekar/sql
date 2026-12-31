# Statistics and Row Estimates

Previous: [Join Algorithms](04-join-algorithms.md) | [Module 20 contents](README.md) | Next: [Sorting, Memory and Parallelism](06-sorting-memory-and-parallelism.md)

The planner decides on the basis of one question: how many rows will come out here? It cannot count them, as that would take as long as the query. So it estimates with stored statistics. If the estimate is right, the plan is nearly always good. If it is wrong by a factor of a thousand, no setting and no index will help. Most mysterious performance problems have their cause here.

**You will learn to:**

- read the statistics that PostgreSQL has about a column
- reproduce the estimate for a condition
- recognise the typical causes of wrong estimates
- repair them with `ANALYZE`, `CREATE STATISTICS` and other means

## What is stored?

`ANALYZE` reads a sample of the table (30,000 rows by default), and calculates characteristic values for each column. You can view them in `pg_stats`:

```sql
CREATE TEMP TABLE recent_orders AS SELECT * FROM large.orders WHERE order_id <= 20000;
ANALYZE recent_orders;
\x on
SELECT null_frac, n_distinct, most_common_vals, most_common_freqs
FROM pg_stats
WHERE tablename = 'recent_orders' AND attname = 'status';

SELECT null_frac, n_distinct, correlation, array_length(histogram_bounds, 1) AS histogram_bounds
FROM pg_stats
WHERE tablename = 'recent_orders' AND attname = 'ordered_at';
```

```text
SELECT 20000
ANALYZE
Expanded display is on.
-[ RECORD 1 ]-----+--------------------------------------
null_frac         | 0
n_distinct        | 4
most_common_vals  | {delivered,cancelled,shipped,pending}
most_common_freqs | {0.945,0.025,0.02,0.01}

-[ RECORD 1 ]----+----
null_frac        | 0
n_distinct       | -1
correlation      | 1
histogram_bounds | 101
```

| Column | Meaning |
|---|---|
| `null_frac` | Share of `NULL` |
| `n_distinct` | Number of different values. Negative values are a share of the rows: -1 means that all are different |
| `most_common_vals`, `most_common_freqs` | The most frequent values, and their share |
| `histogram_bounds` | Limits of sections with the same number of rows, for all other values |
| `correlation` | Agreement with the physical order |

![For the frequent values, the share is stored. For other columns, a histogram shows the distribution.](images/column-statistics.svg)

*Figure 1. Two types of information about the distribution, simplified.*

## How it estimates

For one condition, the calculation is simple:

```sql
CREATE TEMP TABLE recent_orders AS SELECT * FROM large.orders WHERE order_id <= 20000;
ANALYZE recent_orders;
EXPLAIN SELECT * FROM recent_orders WHERE status = 'pending';
EXPLAIN SELECT * FROM recent_orders WHERE ordered_at < '2023-01-08';
SELECT count(*) FILTER (WHERE status = 'pending') AS pending,
       count(*) FILTER (WHERE ordered_at < '2023-01-08') AS first_week
FROM recent_orders;
```

```text
SELECT 20000
ANALYZE
                            QUERY PLAN
------------------------------------------------------------------
 Seq Scan on recent_orders  (cost=0.00..442.00 rows=200 width=31)
   Filter: (status = 'pending'::text)
(2 rows)

                                 QUERY PLAN
-----------------------------------------------------------------------------
 Seq Scan on recent_orders  (cost=0.00..442.00 rows=6719 width=31)
   Filter: (ordered_at < '2023-01-08 00:00:00+00'::timestamp with time zone)
(2 rows)

 pending | first_week
---------+------------
     200 |       6719
(1 row)
```

- `status = 'pending'`: the share 0.01 is in the list of frequent values. 20,000 × 0.01 = 200.
- `ordered_at < ...`: the date lies about a third of the way through the histogram.

For several conditions, the planner **multiplies** the shares. It assumes that they are independent of each other. This is the source of the biggest errors.

## Cause 1: dependent columns

20,000 addresses, evenly distributed over five cities. Each city belongs to exactly one country:

```sql
CREATE TEMP TABLE addresses AS
SELECT n AS address_id,
       (ARRAY['Mumbai', 'London', 'Paris', 'Seoul', 'Dubai'])[1 + n % 5] AS city,
       (ARRAY['India', 'United Kingdom', 'France', 'South Korea', 'UAE'])[1 + n % 5] AS country
FROM generate_series(1, 20000) AS n;
ANALYZE addresses;
EXPLAIN SELECT * FROM addresses WHERE city = 'Paris' AND country = 'France';

CREATE STATISTICS addresses_place (dependencies, ndistinct, mcv) ON city, country FROM addresses;
ANALYZE addresses;
EXPLAIN SELECT * FROM addresses WHERE city = 'Paris' AND country = 'France';
EXPLAIN SELECT * FROM addresses WHERE city = 'Paris' AND country = 'India';
```

```text
SELECT 20000
ANALYZE
                            QUERY PLAN
-------------------------------------------------------------------
 Seq Scan on addresses  (cost=0.00..428.00 rows=800 width=18)
   Filter: ((city = 'Paris'::text) AND (country = 'France'::text))
(2 rows)

CREATE STATISTICS
ANALYZE
                            QUERY PLAN
-------------------------------------------------------------------
 Seq Scan on addresses  (cost=0.00..428.00 rows=4000 width=18)
   Filter: ((city = 'Paris'::text) AND (country = 'France'::text))
(2 rows)

                            QUERY PLAN
------------------------------------------------------------------
 Seq Scan on addresses  (cost=0.00..428.00 rows=1 width=18)
   Filter: ((city = 'Paris'::text) AND (country = 'India'::text))
(2 rows)
```

Before: 20,000 × 1/5 × 1/5 = 800. In fact, there are 4,000, as everyone in Paris is also in France. With **extended statistics**, the estimate is right, and even the impossible combination is recognised.

| Type | Contains | Helps with |
|---|---|---|
| `dependencies` | How strongly one column determines another | Several conditions with `=` or `IN` |
| `ndistinct` | Number of different combinations | `GROUP BY` over several columns |
| `mcv` | The most frequent combinations | Any conditions, including ranges and impossible combinations |

PostgreSQL does not look for such dependencies by itself. You have to create the statistics, and then run `ANALYZE`. Candidates are city and postcode, make and model, type and subtype, status and completion date.

### An expensive error

With four columns that depend on each other, the error is multiplied. The next example combines two tables whose estimates are both too low:

```sql
CREATE TEMP TABLE shops AS
SELECT n AS shop_id, 'city' || n % 20 AS city, 'country' || n % 20 AS country,
       'cur' || n % 20 AS currency, 'lang' || n % 20 AS language
FROM generate_series(1, 20000) AS n;
CREATE TEMP TABLE staff AS
SELECT n AS staff_id, n AS shop_id, 'dep' || n % 20 AS department, 'role' || n % 20 AS role,
       'grade' || n % 20 AS grade, 'plan' || n % 20 AS pay_plan
FROM generate_series(1, 20000) AS n;
ANALYZE shops, staff;

EXPLAIN (ANALYZE, TIMING OFF, SUMMARY OFF, BUFFERS OFF)
SELECT count(*)
FROM shops AS s
JOIN staff AS t USING (shop_id)
WHERE s.city = 'city5' AND s.country = 'country5' AND s.currency = 'cur5' AND s.language = 'lang5'
  AND t.department = 'dep5' AND t.role = 'role5' AND t.grade = 'grade5' AND t.pay_plan = 'plan5';

CREATE STATISTICS shops_place (dependencies) ON city, country, currency, language FROM shops;
CREATE STATISTICS staff_job (dependencies) ON department, role, grade, pay_plan FROM staff;
ANALYZE shops, staff;

EXPLAIN (ANALYZE, TIMING OFF, SUMMARY OFF, BUFFERS OFF)
SELECT count(*)
FROM shops AS s
JOIN staff AS t USING (shop_id)
WHERE s.city = 'city5' AND s.country = 'country5' AND s.currency = 'cur5' AND s.language = 'lang5'
  AND t.department = 'dep5' AND t.role = 'role5' AND t.grade = 'grade5' AND t.pay_plan = 'plan5';
```

```text
SELECT 20000
SELECT 20000
ANALYZE
                                                                  QUERY PLAN
----------------------------------------------------------------------------------------------------------------------------------------------
 Aggregate  (cost=1184.02..1184.03 rows=1 width=8) (actual rows=1.00 loops=1)
   ->  Nested Loop  (cost=0.00..1184.01 rows=1 width=0) (actual rows=1000.00 loops=1)
         Join Filter: (s.shop_id = t.shop_id)
         Rows Removed by Join Filter: 999000
         ->  Seq Scan on shops s  (cost=0.00..592.00 rows=1 width=4) (actual rows=1000.00 loops=1)
               Filter: ((city = 'city5'::text) AND (country = 'country5'::text) AND (currency = 'cur5'::text) AND (language = 'lang5'::text))
               Rows Removed by Filter: 19000
         ->  Seq Scan on staff t  (cost=0.00..592.00 rows=1 width=4) (actual rows=1000.00 loops=1000)
               Filter: ((department = 'dep5'::text) AND (role = 'role5'::text) AND (grade = 'grade5'::text) AND (pay_plan = 'plan5'::text))
               Rows Removed by Filter: 19000
(10 rows)

CREATE STATISTICS
CREATE STATISTICS
ANALYZE
                                                                    QUERY PLAN
--------------------------------------------------------------------------------------------------------------------------------------------------
 Aggregate  (cost=1200.88..1200.88 rows=1 width=8) (actual rows=1.00 loops=1)
   ->  Hash Join  (cost=604.50..1200.75 rows=50 width=0) (actual rows=1000.00 loops=1)
         Hash Cond: (s.shop_id = t.shop_id)
         ->  Seq Scan on shops s  (cost=0.00..592.00 rows=1000 width=4) (actual rows=1000.00 loops=1)
               Filter: ((city = 'city5'::text) AND (country = 'country5'::text) AND (currency = 'cur5'::text) AND (language = 'lang5'::text))
               Rows Removed by Filter: 19000
         ->  Hash  (cost=592.00..592.00 rows=1000 width=4) (actual rows=1000.00 loops=1)
               Buckets: 1024  Batches: 1  Memory Usage: 44kB
               ->  Seq Scan on staff t  (cost=0.00..592.00 rows=1000 width=4) (actual rows=1000.00 loops=1)
                     Filter: ((department = 'dep5'::text) AND (role = 'role5'::text) AND (grade = 'grade5'::text) AND (pay_plan = 'plan5'::text))
                     Rows Removed by Filter: 19000
(11 rows)
```

The first plan expects one row on each side, and chooses a nested loop. In reality, there are 1,000 rows, and the inner table is read 1,000 times. I measured 982 ms for the first plan, and 2 ms for the second. Nothing was changed in the query or the indexes. Only the knowledge about the data was improved. The result of the join is still estimated too low, at 50 rows in place of 1,000, because the planner does not know that the selected shops and employees belong together. Here, this does no harm.

## Cause 2: expressions

For the result of a function, there are no statistics. The planner then uses fixed assumptions:

```sql
CREATE TEMP TABLE events AS
SELECT n AS event_id,
       jsonb_build_object('type', CASE WHEN n % 4 = 0 THEN 'click' ELSE 'view' END) AS doc
FROM generate_series(1, 20000) AS n;
ANALYZE events;
EXPLAIN SELECT * FROM events WHERE doc ->> 'type' = 'view';

CREATE STATISTICS events_type ON (doc ->> 'type') FROM events;
ANALYZE events;
EXPLAIN SELECT * FROM events WHERE doc ->> 'type' = 'view';
```

```text
SELECT 20000
ANALYZE
                        QUERY PLAN
-----------------------------------------------------------
 Seq Scan on events  (cost=0.00..492.00 rows=100 width=25)
   Filter: ((doc ->> 'type'::text) = 'view'::text)
(2 rows)

CREATE STATISTICS
ANALYZE
                         QUERY PLAN
-------------------------------------------------------------
 Seq Scan on events  (cost=0.00..492.00 rows=15000 width=25)
   Filter: ((doc ->> 'type'::text) = 'view'::text)
(2 rows)
```

100 rows are exactly 0.5%, the assumption for "an expression equals something". The truth is 15,000. `CREATE STATISTICS` on the expression corrects this. So does an [expression index](../19-indexes/04-partial-and-expression-indexes.md#expression-indexes), as `ANALYZE` collects statistics for it too. Better still, avoid the expression: a range on the date column in place of `extract(year FROM ...)`, or a real column for a frequently used JSON key.

## Cause 3: outdated statistics

```sql
CREATE TEMP TABLE jobs (job_id int, status text);
INSERT INTO jobs SELECT n, 'done' FROM generate_series(1, 10000) AS n;
ANALYZE jobs;
INSERT INTO jobs SELECT n, 'open' FROM generate_series(10001, 20000) AS n;
EXPLAIN SELECT * FROM jobs WHERE status = 'open';
ANALYZE jobs;
EXPLAIN SELECT * FROM jobs WHERE status = 'open';
```

```text
CREATE TABLE
INSERT 0 10000
ANALYZE
INSERT 0 10000
                      QUERY PLAN
------------------------------------------------------
 Seq Scan on jobs  (cost=0.00..356.73 rows=1 width=9)
   Filter: (status = 'open'::text)
(2 rows)

ANALYZE
                        QUERY PLAN
----------------------------------------------------------
 Seq Scan on jobs  (cost=0.00..359.00 rows=10000 width=9)
   Filter: (status = 'open'::text)
(2 rows)
```

At the time of the first `ANALYZE`, there was no `open`, so the planner expects one row. Normally, autovacuum takes care of this. It runs `ANALYZE` after 10% of the rows have changed. There are gaps:

- **Directly after an import**, before autovacuum gets round to it. Run `ANALYZE` yourself at the end of the import.
- **Temporary tables** are never analysed automatically.
- **Partitioned tables**: autovacuum analyses the partitions, but not the parent table.
- **The newest values** in a growing table. For "orders of today", the histogram ends yesterday. PostgreSQL corrects this partly by looking up the largest value in an index.

## Cause 4: too small a sample

For very large tables with uneven distribution, 100 frequent values and 100 histogram sections may not be enough. A customer who is in 101st place is then estimated with the average of all others. Increase the precision for the column:

```text
ALTER TABLE orders ALTER COLUMN customer_id SET STATISTICS 1000;
ANALYZE orders;
```

This makes `ANALYZE` and planning somewhat slower. So do it selectively, for columns that appear in problematic conditions.

The number of different values (`n_distinct`) is often estimated too low for large tables. You can set it by hand: `ALTER TABLE ... ALTER COLUMN ... SET (n_distinct = -0.1)`. This takes effect with the next `ANALYZE`.

## Cause 5: unknown values

If the value is not known when planning, the average is used. This is so with [generic plans](01-how-the-planner-works.md#custom-and-generic-plans), and with conditions that contain a subquery: `WHERE customer_id = (SELECT ...)`.

Functions that return rows are also estimated blindly. For a PL/pgSQL function, the planner assumes 1,000 rows. If you know better, tell it: `CREATE FUNCTION ... ROWS 10`.

## Diagnosis

```mermaid
flowchart TD
    A["Lowest step with estimated<br/>and actual rows far apart"] --> B{"ANALYZE recent?"}
    B -->|no| C["Run ANALYZE"]
    B -->|yes| D{"Several conditions<br/>on one table?"}
    D -->|yes| E["CREATE STATISTICS<br/>on these columns"]
    D -->|no| F{"Function or<br/>expression?"}
    F -->|yes| G["Rewrite, or statistics<br/>on the expression"]
    F -->|no| H{"Parameter?"}
    H -->|yes| I["Check for a<br/>generic plan"]
    H -->|no| J["Higher statistics<br/>target"]
```

How large may the deviation be? A factor of 2 or 3 hardly ever matters. From a factor of 10, look more closely. Pay special attention to `rows=1`. The planner never estimates less than one row, so this value often means "I do not expect anything here".

If nothing helps, divide the query. Store the intermediate result in a temporary table, run `ANALYZE` on it, and continue with that. The planner then has real numbers.

Statistics are not a one-off task. Check with this query when tables were last analysed:

```text
SELECT relname, n_live_tup, n_mod_since_analyze, last_analyze, last_autoanalyze
FROM pg_stat_user_tables
ORDER BY n_mod_since_analyze DESC;
```

## Differences in other databases

- **SQL Server** creates and updates statistics on columns automatically, including during a query. There are also statistics on several columns.
- **Oracle** has histograms, *extended statistics* for groups of columns and expressions, and can correct plans after execution.
- **MySQL** uses mainly samples from the indexes, and has had histograms since version 8.0, which you have to create yourself.
- In all systems, dependent columns and expressions are the most frequent cause of errors.

## Common mistakes

- **No `ANALYZE` after an import** or in temporary tables.
- **`CREATE STATISTICS` without a following `ANALYZE`.** The object is then empty.
- **Trying other indexes and settings, when the estimate is wrong.**
- **Setting `default_statistics_target` to 10,000 for the whole database.**
- **Looking only at the top step.** The error arises below.

## Interview questions

<details>
<summary><strong>1. Which statistics does PostgreSQL collect?</strong></summary>

For each column: the share of `NULL`, the number of different values, the most frequent values with their share, a histogram of the others, the average width, and the correlation with the physical order. For each table: the number of rows and pages. Extended statistics on several columns or expressions have to be created with `CREATE STATISTICS`.

</details>

<details>
<summary><strong>2. The planner estimates 5 rows, but there are 50,000. What could be the reason?</strong></summary>

Outdated statistics, conditions that depend on each other, a function on the column, an unknown parameter value, or an uneven distribution that the sample does not show. I look at the lowest step with the deviation, and test the causes in this order.

</details>

<details>
<summary><strong>3. Why do dependent columns lead to wrong estimates?</strong></summary>

The planner multiplies the shares of the individual conditions, as if they were independent. For city and country, this gives a value that is much too low. `CREATE STATISTICS` with `dependencies` or `mcv` stores the relationship.

</details>

<details>
<summary><strong>4. What are the consequences of an estimate that is too low? And of one that is too high?</strong></summary>

Too low: nested loops with too many repetitions, and hash tables or sorts that do not fit into memory. Too high: full scans and hash joins in place of a quick index access, and unnecessary parallel processes. Too low is usually far worse, because the time then grows with the product of the rows.

</details>

## Exercises

**1.** A column has the value `NULL` in 20% of cases, and the rest is evenly distributed over 50 values. The table has 1,000,000 rows. How many rows does the planner estimate for `x = 7`, and for `x = 7 AND y = 3`, if `y` has 10 evenly distributed values?

<details>
<summary>Show answer</summary>

`x = 7`: 1,000,000 × 0.8 / 50 = 16,000. With `y = 3`: 16,000 / 10 = 1,600, on the assumption that they are independent.

</details>

**2.** How many groups does the planner expect for `GROUP BY city, country`, without and with `ndistinct` statistics, if 20,000 addresses are spread over 50 cities, each in a country of its own?

<details>
<summary>Show answer</summary>

```sql
CREATE TEMP TABLE addresses AS
SELECT n AS address_id, 'city' || n % 50 AS city, 'country' || n % 50 AS country
FROM generate_series(1, 20000) AS n;
ANALYZE addresses;
EXPLAIN SELECT city, country FROM addresses GROUP BY city, country;
CREATE STATISTICS addresses_groups (ndistinct) ON city, country FROM addresses;
ANALYZE addresses;
EXPLAIN SELECT city, country FROM addresses GROUP BY city, country;
```

```text
SELECT 20000
ANALYZE
                              QUERY PLAN
----------------------------------------------------------------------
 HashAggregate  (cost=428.00..448.00 rows=2000 width=15)
   Group Key: city, country
   ->  Seq Scan on addresses  (cost=0.00..328.00 rows=20000 width=15)
(3 rows)

CREATE STATISTICS
ANALYZE
                              QUERY PLAN
----------------------------------------------------------------------
 HashAggregate  (cost=428.00..428.50 rows=50 width=15)
   Group Key: city, country
   ->  Seq Scan on addresses  (cost=0.00..328.00 rows=20000 width=15)
(3 rows)
```

With 50 cities and 50 countries, it expects up to 50 × 50 = 2,500 combinations, but caps the value at a tenth of the rows. With the statistics, it knows that there are only 50.

</details>

**3.** `WHERE created_at::date = current_date` is estimated completely wrongly. Name two solutions.

<details>
<summary>Show answer</summary>

Write a range: `created_at >= current_date AND created_at < current_date + 1`. The histogram of the column can then be used, and an ordinary index too. Or, if the query cannot be changed: `CREATE STATISTICS` on the expression, or an expression index. For a `timestamptz`, the index additionally needs a fixed time zone.

</details>

## Summary

- `ANALYZE` stores frequent values, histograms and the number of different values for each column.
- The planner multiplies the shares of several conditions, as if they were independent.
- Dependent columns, expressions and outdated statistics cause most of the errors.
- `CREATE STATISTICS` followed by `ANALYZE` corrects the first two.
- Always look for the lowest step at which the estimate and reality differ.

---

Previous: [Join Algorithms](04-join-algorithms.md) | [Module 20 contents](README.md) | Next: [Sorting, Memory and Parallelism](06-sorting-memory-and-parallelism.md)
