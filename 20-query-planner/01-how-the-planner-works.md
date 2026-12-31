# How the Planner Works

Previous: [Index Maintenance](../19-indexes/08-index-maintenance.md) | [Module 20 contents](README.md) | Next: [Reading EXPLAIN ANALYZE](02-reading-explain-analyze.md)

SQL describes *what* you want, and not *how* to get it. For a query across five tables, there are thousands of ways to execute it. Some take milliseconds, and others hours. The **planner** chooses between them, in a fraction of a millisecond, without looking at the data. It estimates. If you understand how it does this, you will also understand why it is sometimes wrong, and what you can do about it.

**You will learn to:**

- describe the path from the query to the plan
- calculate the cost of a simple plan yourself
- understand which settings influence the planner
- distinguish between custom and generic plans
- know what the planner simplifies by itself

The examples in this module use the [large practice tables](../19-indexes/README.md). If you have not loaded them yet:

```bash
docker compose up -d --wait
docker compose exec db psql -q -U student -d bookstore -f /performance/large-tables.sql
```

## From the query to the plan

[Module 1](../01-introduction/05-life-of-a-query.md) introduced the five stages. The planner is the fourth, and covers the boxes from "Simplify" to "Choose the cheapest":

```mermaid
flowchart LR
    A["Parse and<br/>analyse"] --> B["Rewrite<br/>(views, policies)"]
    B --> C["Simplify"]
    C --> D["Generate<br/>possible plans"]
    D --> E["Estimate rows<br/>and cost"]
    E --> F["Choose the<br/>cheapest"]
    F --> G["Execute"]
```

It has to make three kinds of decision:

1. **How is each table read?** Completely, or through an index, and which one? ([Chapter 3](03-scan-methods.md))
2. **In which order, and by which method, are the tables joined?** ([Chapter 4](04-join-algorithms.md))
3. **How is sorting and grouping done?** ([Chapter 6](06-sorting-memory-and-parallelism.md))

For each possibility, it calculates a cost. The basis for this is the estimated number of rows. This comes from statistics about the data ([Chapter 5](05-statistics-and-row-estimates.md)).

## Calculating the cost

The cost is a number without a unit. By definition, reading one page in sequence costs 1. It is only used for comparing plans, and does not say how many milliseconds a query will take.

| Setting | Default | For |
|---|---|---|
| `seq_page_cost` | 1.0 | One page, read in sequence |
| `random_page_cost` | 4.0 | One page, at any place |
| `cpu_tuple_cost` | 0.01 | Processing one row |
| `cpu_index_tuple_cost` | 0.005 | Processing one index entry |
| `cpu_operator_cost` | 0.0025 | One comparison, or one function call |

For a simple plan, you can check the calculation:

```sql
CREATE TEMP TABLE readings AS
SELECT n AS reading_id, n % 100 AS sensor_id, repeat('x', 50) AS note
FROM generate_series(1, 20000) AS n;
ANALYZE readings;

SELECT relpages, reltuples FROM pg_class WHERE oid = 'readings'::regclass;
EXPLAIN SELECT * FROM readings;
EXPLAIN SELECT * FROM readings WHERE sensor_id = 7;
```

```text
SELECT 20000
ANALYZE
 relpages | reltuples
----------+-----------
      256 |     20000
(1 row)

                          QUERY PLAN
---------------------------------------------------------------
 Seq Scan on readings  (cost=0.00..456.00 rows=20000 width=59)
(1 row)

                         QUERY PLAN
-------------------------------------------------------------
 Seq Scan on readings  (cost=0.00..506.00 rows=200 width=59)
   Filter: (sensor_id = 7)
(2 rows)
```

- Without a condition: 256 pages × 1.0 + 20,000 rows × 0.01 = **456**
- With a condition: additionally 20,000 comparisons × 0.0025 = 50, so **506**

The second query returns only 200 rows, but costs more, as all the rows still have to be read and also checked.

Two numbers are given for the cost: `0.00..456.00`. The first is the cost until the first row can be returned, and the second until the last. For a scan, the first is almost zero. For a sort, it is nearly as high as the second, as everything has to be read first. This is important with `LIMIT`: the planner then prefers plans that deliver the first rows quickly.

## The limits of the calculation

The model is good, but it does not know everything:

- **Is the page in memory?** The planner does not know, and assumes average conditions. `effective_cache_size` tells it roughly how much memory is available for caching. It does not reserve any.
- **How fast is the disk?** `random_page_cost = 4` comes from the time of rotating disks. For SSDs, values between 1.1 and 2 are often recommended. [Chapter 3](03-scan-methods.md#the-setting-random_page_cost) shows why you should test this.
- **How many rows will there be?** This is the most frequent source of error, by far. An incorrect cost factor makes a plan slightly worse. An estimate that is wrong by a factor of 1,000 can make it disastrous.

## What the planner simplifies

Before comparing plans, the planner rewrites the query. You do not need to do this work yourself:

```sql
EXPLAIN (COSTS OFF) SELECT title FROM books WHERE price > 10 + 5;
EXPLAIN (COSTS OFF) SELECT title FROM books WHERE false;
EXPLAIN (COSTS OFF) SELECT b.title FROM books AS b LEFT JOIN categories AS c USING (category_id);
EXPLAIN (COSTS OFF) SELECT a.title FROM books AS a JOIN books AS b ON b.book_id = a.book_id;
```

```text
            QUERY PLAN
-----------------------------------
 Seq Scan on books
   Filter: (price > '15'::numeric)
(2 rows)

        QUERY PLAN
--------------------------
 Result
   One-Time Filter: false
(2 rows)

     QUERY PLAN
---------------------
 Seq Scan on books b
(1 row)

     QUERY PLAN
---------------------
 Seq Scan on books b
(1 row)
```

| Query | Simplification |
|---|---|
| `10 + 5` | Calculated once |
| `WHERE false` | The table is not read at all |
| `LEFT JOIN` without using a column of the right table | The join is removed, as the primary key guarantees at most one match |
| Joining a table to itself through its primary key | One of the two is removed (from version 18) |

In the same way, simple subqueries in `FROM`, views and [CTEs](../08-subqueries-ctes-and-set-operations/05-common-table-expressions.md) become part of the main query, and conditions are moved as close as possible to the tables. The order in which you write the tables and conditions therefore normally does not matter.

## The order of the joins

With *n* tables, the number of possible orders grows extremely fast: 2 with two tables, 120 with five, and over 3.6 million with ten. PostgreSQL limits the effort in two ways:

- `join_collapse_limit` and `from_collapse_limit` (8): if more tables are joined with `JOIN`, the planner no longer compares all orders across the entire query, but only within groups of eight. Then the order in which you write them does matter.
- `geqo_threshold` (12): from twelve tables, it uses a *genetic algorithm* that tries only some of the possibilities. With the default values, this mainly concerns tables listed with commas in `FROM`, because explicit joins are already divided into groups of eight.

I measured the planning time for a chain of joins: 0.1 ms with four tables, 0.6 ms with six, and 5.8 ms with eight. From then on it hardly rose, because the limit takes effect. For a report, this does not matter. For a query that itself takes 0.2 ms, planning costs more than executing.

## Custom and generic plans

A **prepared statement** is parsed once, and executed many times with different values. Many drivers use them automatically. Does it have to be planned anew each time?

- A **custom plan** is made for the specific values. It is precise, but costs planning time each time.
- A **generic plan** is made once, without knowing the values. It saves time, but has to work with averages.

For the first five executions, PostgreSQL makes custom plans. After that, it compares the average cost, and switches to the generic plan if this is not noticeably more expensive. The difference is visible in the estimate:

```sql
CREATE TEMP TABLE recent_orders AS SELECT * FROM large.orders WHERE order_id <= 20000;
ANALYZE recent_orders;
PREPARE by_status (text) AS SELECT * FROM recent_orders WHERE status = $1;

SET plan_cache_mode = force_custom_plan;
EXPLAIN EXECUTE by_status('pending');
SET plan_cache_mode = force_generic_plan;
EXPLAIN EXECUTE by_status('pending');
```

```text
SELECT 20000
ANALYZE
PREPARE
SET
                            QUERY PLAN
------------------------------------------------------------------
 Seq Scan on recent_orders  (cost=0.00..442.00 rows=200 width=31)
   Filter: (status = 'pending'::text)
(2 rows)

SET
                            QUERY PLAN
-------------------------------------------------------------------
 Seq Scan on recent_orders  (cost=0.00..442.00 rows=5000 width=31)
   Filter: (status = $1)
(2 rows)
```

With the value, the planner knows that `pending` is rare (200 rows). Without it, it divides the rows by the number of different values: 20,000 / 4 = 5,000.

> [!TIP]
> A typical riddle: a query is fast in `psql`, but slow in the application, or slow only from the sixth execution. Then the application is probably using a generic plan. You can see it with `EXPLAIN (GENERIC_PLAN) SELECT ... WHERE status = $1`, and prevent it with `SET plan_cache_mode = force_custom_plan`.

## Influencing the planner

PostgreSQL has no hints in the query, by intention. The planner can adapt to changed data, but a fixed hint cannot. This is the right order of measures:

1. **Correct the statistics**: `ANALYZE`, a higher statistics target, `CREATE STATISTICS`.
2. **Offer a better way**: a suitable index.
3. **Rewrite the query** ([Module 21](../21-query-tuning/02-query-rewriting.md)).
4. **Adjust the settings** to the hardware: `random_page_cost`, `effective_cache_size`, `work_mem`.

For investigations, you can make individual methods unattractive with switches such as `enable_seqscan`, `enable_nestloop` or `enable_hashjoin`:

```sql
BEGIN;
SET LOCAL enable_seqscan = off;
EXPLAIN SELECT * FROM books;
ROLLBACK;
```

```text
BEGIN
SET
                      QUERY PLAN
-------------------------------------------------------
 Seq Scan on books  (cost=0.00..1.12 rows=12 width=42)
   Disabled: true
(2 rows)

ROLLBACK
```

`Disabled: true` shows that the planner used the method nevertheless, as there was no other way. In this way you can find out what an alternative plan would cost, and how fast it would really be. The switches are not suitable for production.

If hints are unavoidable, there is the extension `pg_hint_plan`.

## Differences in other databases

- All major systems have a cost-based planner, usually called the *optimizer*.
- **MySQL**, **Oracle** and **SQL Server** support hints in the query.
- **Oracle** and **SQL Server** keep plans for all sessions in a common cache. A plan made for an unusual value is then used for everyone. This is called *parameter sniffing*, and is a frequent problem in SQL Server. PostgreSQL plans separately in each session.
- **SQL Server** and **Oracle** can correct estimates partly during or after execution.

## Common mistakes

- **Interpreting the cost as time.**
- **Comparing the cost of different queries**, or from different servers.
- **`enable_seqscan = off` in production.**
- **Rearranging joins and conditions** in the hope of a better plan.
- **Testing with fixed values, when the application uses parameters.**

## Interview questions

<details>
<summary><strong>1. How does the planner choose a plan?</strong></summary>

It generates possible plans, and estimates the cost of each from the expected number of rows and pages, using fixed cost factors. The numbers of rows come from the statistics that `ANALYZE` collects. It chooses the plan with the lowest total cost, or with `LIMIT`, the one that delivers the required rows most cheaply.

</details>

<details>
<summary><strong>2. What does the cost in <code>EXPLAIN</code> mean?</strong></summary>

A relative measure without a unit, in which reading one page in sequence has the value 1. The first number is the cost until the first row, and the second until the last. It is used to compare plans for the same query, and is not a duration.

</details>

<details>
<summary><strong>3. What is the difference between a generic and a custom plan?</strong></summary>

A custom plan takes the parameter values into account, and is created for each execution. A generic plan is created once and reused, and estimates with averages. PostgreSQL decides after five executions. With unevenly distributed values, the generic plan can be much worse.

</details>

<details>
<summary><strong>4. Does the order of tables in <code>FROM</code> matter?</strong></summary>

Normally not. The planner looks for the best order itself. Only with more than eight tables (`join_collapse_limit`) does the written order limit the choice. Outer joins also restrict the possible orders, because the result must remain the same.

</details>

## Exercises

**1.** A table has 5,000 pages and 400,000 rows. What does a `Seq Scan` with one simple condition cost?

<details>
<summary>Show answer</summary>

5,000 × 1.0 + 400,000 × 0.01 + 400,000 × 0.0025 = 5,000 + 4,000 + 1,000 = 10,000.

</details>

**2.** Check the calculation for `large.orders`, using `pg_class`, and the condition `status = 'pending'`.

<details>
<summary>Show answer</summary>

```sql
SELECT relpages, reltuples, relpages * 1.0 + reltuples * 0.01 + reltuples * 0.0025 AS calculated
FROM pg_class
WHERE oid = 'large.orders'::regclass;
```

```text
 relpages | reltuples | calculated
----------+-----------+------------
     8334 |     1e+06 |      20834
(1 row)
```

`EXPLAIN SELECT * FROM large.orders WHERE status = 'pending'` shows the same total cost.

</details>

**3.** Does `EXPLAIN SELECT * FROM large.orders ORDER BY total LIMIT 1` have a high or a low cost for the first row, and why? And with `ORDER BY order_id LIMIT 1`?

<details>
<summary>Show answer</summary>

High for `total`. All rows have to be read before the smallest is known. Low for `order_id`, because the index of the primary key delivers the rows in this order, and the first entry is enough.

```sql
EXPLAIN (COSTS OFF) SELECT * FROM large.orders ORDER BY total LIMIT 1;
EXPLAIN (COSTS OFF) SELECT * FROM large.orders ORDER BY order_id LIMIT 1;
```

```text
           QUERY PLAN
--------------------------------
 Limit
   ->  Sort
         Sort Key: total
         ->  Seq Scan on orders
(4 rows)

                  QUERY PLAN
----------------------------------------------
 Limit
   ->  Index Scan using orders_pkey on orders
(2 rows)
```

</details>

## Summary

- The planner compares possible plans by their estimated cost, without executing them.
- The cost is relative. One page read in sequence costs 1.
- The estimated number of rows is the most important and most uncertain input.
- Prepared statements can use a generic plan that does not know the values.
- Improve the statistics, indexes and queries, instead of forcing the planner.

---

Previous: [Index Maintenance](../19-indexes/08-index-maintenance.md) | [Module 20 contents](README.md) | Next: [Reading EXPLAIN ANALYZE](02-reading-explain-analyze.md)
