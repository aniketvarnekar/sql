# Reading EXPLAIN ANALYZE

Previous: [How the Planner Works](01-how-the-planner-works.md) | [Module 20 contents](README.md) | Next: [Scan Methods](03-scan-methods.md)

`EXPLAIN ANALYZE` is the most important tool for slow queries. It executes the query, and then shows for each step how long it took, how many rows it delivered, and how many had been expected. At first, the output looks like a wall of numbers. With a fixed method, you will find the important place in under a minute. This chapter teaches that method with one example.

**You will learn to:**

- read a plan in the right order
- interpret each number in a line
- calculate the time of a step correctly, including `loops`
- find the place where time is lost
- choose the right options for each purpose

## EXPLAIN and EXPLAIN ANALYZE

| | `EXPLAIN` | `EXPLAIN ANALYZE` |
|---|---|---|
| Executes the query | No | **Yes** |
| Shows | Plan and estimates | Additionally measurements |
| Duration | Usually a few milliseconds at most | As long as the query itself, or longer |
| For | A query that takes hours, or changes data | Every real investigation |

> [!WARNING]
> `EXPLAIN ANALYZE DELETE ...` really deletes. Put it in a transaction and roll it back: `BEGIN; EXPLAIN ANALYZE DELETE ...; ROLLBACK;`

## The example

We are looking for the five largest orders above 150 by customers who joined on 1 March 2022. There is an index `oc` on `large.orders (customer_id)`:

```text
EXPLAIN ANALYZE
SELECT c.email, o.order_id, o.total
FROM large.customers AS c
JOIN large.orders AS o ON o.customer_id = c.customer_id
WHERE c.joined_on = '2022-03-01' AND o.total > 150
ORDER BY o.total DESC
LIMIT 5;
```

The result on my computer:

```text
 Limit  (cost=4469.70..4469.72 rows=5 width=31) (actual time=4.243..4.244 rows=5.00 loops=1)
   Buffers: shared hit=1506 read=59
   ->  Sort  (cost=4469.70..4470.04 rows=136 width=31) (actual time=4.242..4.243 rows=5.00 loops=1)
         Sort Key: o.total DESC
         Sort Method: top-N heapsort  Memory: 25kB
         Buffers: shared hit=1506 read=59
         ->  Nested Loop  (cost=0.42..4467.45 rows=136 width=31) (actual time=0.052..4.199 rows=145.00 loops=1)
               Buffers: shared hit=1503 read=59
               ->  Seq Scan on customers c  (cost=0.00..2084.00 rows=55 width=25) (actual time=0.031..3.014 rows=56.00 loops=1)
                     Filter: (joined_on = '2022-03-01'::date)
                     Rows Removed by Filter: 99944
                     Buffers: shared hit=834
               ->  Index Scan using oc on orders o  (cost=0.42..43.32 rows=2 width=14) (actual time=0.014..0.021 rows=2.59 loops=56)
                     Index Cond: (customer_id = c.customer_id)
                     Filter: (total > '150'::numeric)
                     Rows Removed by Filter: 7
                     Index Searches: 56
                     Buffers: shared hit=669 read=59
 Planning Time: 0.286 ms
 Execution Time: 4.258 ms
```

## From the inside to the outside

Every line with an arrow is a step. The most deeply indented steps are executed first, and deliver their rows to the step above:

![The indented text corresponds to a tree. Rows flow from the leaves upwards.](images/plan-tree.svg)

*Figure 1. The plan of the example as a tree.*

So, in words:

1. Read all `customers`, and keep the 56 with the right date.
2. For each one, look up the orders through the index, and keep those above 150.
3. Sort the 145 results, and keep the five largest.

## The numbers in a line

![Estimates on the left, measurements on the right. Time and rows are averages per loop.](images/explain-line.svg)

*Figure 2. The last step of the example.*

Two rules are the most frequent source of misunderstandings:

> [!IMPORTANT]
> **Time and rows are averages per loop.** Multiply by `loops`. The index scan took not 0.021 ms, but 56 × 0.021 = 1.2 ms.
>
> **The time of a step includes the steps below it.** The `Nested Loop` with 4.199 ms contains the 3.014 ms and the 1.2 ms. For itself, it needed almost nothing.

This gives the actual distribution of the 4.26 ms:

| Step | Own time |
|---|---|
| `Seq Scan` on `customers` | 3.0 ms |
| `Index Scan` on `orders`, 56 times | 1.2 ms |
| Everything else | about 0.07 ms |

More than two thirds of the time go into reading `customers` completely, in order to keep 56 of 100,000 rows. An index on `joined_on` would be the right improvement.

## The additional lines

| Line | Meaning | Warning sign |
|---|---|---|
| `Index Cond` | Condition used for searching in the index | |
| `Filter` | Condition checked afterwards | |
| `Rows Removed by Filter` | Rows read in vain, per loop | Much larger than `rows` |
| `Rows Removed by Join Filter` | Combinations discarded | In the millions |
| `Heap Fetches` | Visits to the table with an `Index Only Scan` | High |
| `Sort Method: external merge  Disk` | Sorting did not fit into memory | Any occurrence in a frequent query |
| `Batches` greater than 1 | A hash table did not fit into memory | |
| `Heap Blocks: lossy` | A bitmap did not fit into memory | |
| `Workers Launched` less than `Planned` | Not enough parallel processes were available | |
| `(never executed)` | The step was not needed | |

### Buffers

Since version 18, `EXPLAIN ANALYZE` shows the pages read without a further option. Before that, you had to write `EXPLAIN (ANALYZE, BUFFERS)`.

- `shared hit`: found in PostgreSQL's cache
- `shared read`: had to be fetched from the operating system or the disk
- `dirtied`, `written`: changed or written by this query
- `temp read`, `temp written`: temporary files, as memory was not sufficient

One page is 8 kB. The 1,565 pages of the example are about 12 MB. As with the time, a step contains the pages of the steps below it. But unlike time and rows, the pages are already totals over all loops, so do not multiply them.

Pages are a more reliable measure than milliseconds. They hardly depend on how busy the computer is, or on whether the data happens to be in memory. **If you improve a query, compare the pages.**

## The method

```mermaid
flowchart TD
    A["Look at the total time:<br/>planning or execution?"] --> B["Find the step with the<br/>largest own time"]
    B --> C{"Estimated and actual rows<br/>differ by more than 10 times?"}
    C -->|yes| D["Correct the statistics first<br/>(Chapter 5)"]
    C -->|no| E{"Many rows removed<br/>by a filter?"}
    E -->|yes| F["Index for this condition<br/>(Module 19)"]
    E -->|no| G{"Disk or temp<br/>in the plan?"}
    G -->|yes| H["More work_mem, or fewer<br/>rows and columns (Chapter 6)"]
    G -->|no| I["Is the query asking for<br/>too much? (Module 21)"]
```

When comparing the estimated and actual rows, begin at the *lowest* step with a deviation. Errors multiply on the way up.

In the example, 55 were estimated and 56 found, and 136 and 145. These are excellent estimates.

## Trying it out

The figures for time vary on each computer. If you switch them off, the actual numbers of rows remain. The course uses this form for outputs that you can compare:

```sql
BEGIN;
CREATE INDEX oc ON large.orders (customer_id);
CREATE INDEX cj ON large.customers (joined_on);
EXPLAIN (ANALYZE, COSTS OFF, TIMING OFF, SUMMARY OFF, BUFFERS OFF)
SELECT c.email, o.order_id, o.total
FROM large.customers AS c
JOIN large.orders AS o ON o.customer_id = c.customer_id
WHERE c.joined_on = '2022-03-01' AND o.total > 150
ORDER BY o.total DESC
LIMIT 5;
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
CREATE INDEX
                                  QUERY PLAN
-------------------------------------------------------------------------------
 Limit (actual rows=5.00 loops=1)
   ->  Sort (actual rows=5.00 loops=1)
         Sort Key: o.total DESC
         Sort Method: top-N heapsort  Memory: 25kB
         ->  Nested Loop (actual rows=145.00 loops=1)
               ->  Bitmap Heap Scan on customers c (actual rows=56.00 loops=1)
                     Recheck Cond: (joined_on = '2022-03-01'::date)
                     Heap Blocks: exact=56
                     ->  Bitmap Index Scan on cj (actual rows=56.00 loops=1)
                           Index Cond: (joined_on = '2022-03-01'::date)
                           Index Searches: 1
               ->  Index Scan using oc on orders o (actual rows=2.59 loops=56)
                     Index Cond: (customer_id = c.customer_id)
                     Filter: (total > '150'::numeric)
                     Rows Removed by Filter: 7
                     Index Searches: 56
(16 rows)

ROLLBACK
```

With the additional index, the scan of all 100,000 customers has disappeared.

## Useful options

| Option | Effect |
|---|---|
| `ANALYZE` | Execute and measure |
| `VERBOSE` | Output columns of each step, and full names |
| `SETTINGS` | Settings that differ from the default |
| `WAL` | Amount of write-ahead log for changes |
| `TIMING OFF` | No time per step, but less overhead |
| `SERIALIZE` | Includes the conversion of the result into text |
| `GENERIC_PLAN` | Plan for a query with `$1`, without values |
| `FORMAT JSON` | For programs and visualisation tools |

For questions to others, use `EXPLAIN (ANALYZE, BUFFERS, SETTINGS)`. Websites such as explain.depesz.com and explain.dalibo.com display plans clearly. Note that the query, including names and values, is uploaded there.

## What the measurement does not show

- **The transfer.** `EXPLAIN ANALYZE` discards the result. With `SERIALIZE`, reading `large.customers` took 30 ms, of which 18 ms were for converting the 5.8 MB result into text. The network is added to that.
- **Its own overhead.** Reading the clock for each row costs time. For a join of a million rows, I measured 130 ms without `EXPLAIN`, 181 ms with `TIMING OFF`, and 324 ms with full measurement. Steps with very many rows therefore appear more expensive than they are.
- **Waiting for locks** is included in the time, but is not shown separately.
- **Triggers and foreign keys** are shown only at the end, as `Trigger for constraint ...`.
- **The normal state.** The first execution fills the cache. Execute it several times.

## Plans from production

Some queries are only slow at certain times or with certain values. The module `auto_explain` writes the plans of all slow queries to the server's log:

```text
session_preload_libraries = 'auto_explain'
auto_explain.log_min_duration = '500ms'
auto_explain.log_analyze = on
auto_explain.log_timing = off
auto_explain.log_buffers = on
```

`log_analyze` measures *every* query, because it is not known in advance which one will be slow. Without `log_timing`, the overhead is usually acceptable. [Module 21](../21-query-tuning/01-finding-slow-queries.md#pg_stat_statements) introduces `pg_stat_statements`, with which you find the queries that are worth investigating.

## Differences in other databases

- **MySQL**: `EXPLAIN ANALYZE` from version 8.0.18, also in the form of a tree.
- **SQL Server**: *estimated* and *actual execution plan*, usually displayed graphically, and `SET STATISTICS IO ON` for the pages.
- **Oracle**: `EXPLAIN PLAN`, and `DBMS_XPLAN.DISPLAY_CURSOR` with measured values.
- **SQLite**: `EXPLAIN QUERY PLAN`, without measured values.

## Common mistakes

- **Forgetting `loops`.**
- **Reading the plan from top to bottom**, and considering the top step the most expensive.
- **Looking only at the cost**, and not at the measured values.
- **Regarding every `Seq Scan` as an error.** For small tables or large shares, it is right.
- **Testing with a small amount of data.** The planner then chooses different plans from those in production.
- **`EXPLAIN ANALYZE` with `UPDATE` or `DELETE` without a transaction.**

## Interview questions

<details>
<summary><strong>1. What is the difference between <code>EXPLAIN</code> and <code>EXPLAIN ANALYZE</code>?</strong></summary>

`EXPLAIN` only shows the planned steps with their estimates. `EXPLAIN ANALYZE` executes the query, and adds the measured times, rows, loops and pages. With statements that change data, the changes are really made, so a transaction with `ROLLBACK` is needed.

</details>

<details>
<summary><strong>2. A step shows <code>actual time=0.02..0.05 rows=3 loops=40000</code>. How long did it take?</strong></summary>

40,000 × 0.05 ms = 2 seconds in total, and it delivered 120,000 rows. The values are averages per loop. This is typical of the inner side of a nested loop with too many outer rows.

</details>

<details>
<summary><strong>3. How do you proceed with an unfamiliar plan?</strong></summary>

First the total time. Then find the step with the greatest time of its own, from the inside to the outside, taking `loops` into account. At this step, compare the estimated with the actual rows, and look at removed rows, temporary files and pages read. This leads to the cause: statistics, index, memory or the query itself.

</details>

<details>
<summary><strong>4. Why should you look at the buffers?</strong></summary>

They show how much data was touched, regardless of the load on the computer and the state of the cache. If a query reads 200,000 pages for ten rows, something is wrong, even if it happens to be fast at the moment. In addition, `read` and `temp` show where disk accesses occur.

</details>

## Exercises

**1.** In this extract, which step needs the most time of its own?

```text
 Hash Join  (actual time=20.1..310.4 rows=50000 loops=1)
   ->  Seq Scan on orders  (actual time=0.0..95.2 rows=1000000 loops=1)
   ->  Hash  (actual time=19.8..19.8 rows=5000 loops=1)
         ->  Seq Scan on customers  (actual time=0.0..18.9 rows=5000 loops=1)
               Rows Removed by Filter: 95000
```

<details>
<summary>Show answer</summary>

The `Hash Join`: 310.4 − 95.2 − 19.8 = 195.4 ms. It has to look up a million rows in the hash table, of which only 50,000 match. It would help to read fewer rows from `orders`, for example through an index on `customer_id`, if this is worthwhile with 5,000 customers.

</details>

**2.** Execute the example with `EXPLAIN (ANALYZE, COSTS OFF, TIMING OFF, SUMMARY OFF, BUFFERS OFF)`, but for a customer id that does not exist: `SELECT ... FROM large.customers AS c JOIN large.orders AS o USING (customer_id) WHERE c.customer_id = -1`. What does the plan show for `orders`?

<details>
<summary>Show answer</summary>

```sql
EXPLAIN (ANALYZE, COSTS OFF, TIMING OFF, SUMMARY OFF, BUFFERS OFF)
SELECT c.email, o.total
FROM large.customers AS c
JOIN large.orders AS o USING (customer_id)
WHERE c.customer_id = -1;
```

```text
                                   QUERY PLAN
---------------------------------------------------------------------------------
 Nested Loop (actual rows=0.00 loops=1)
   ->  Index Scan using customers_pkey on customers c (actual rows=0.00 loops=1)
         Index Cond: (customer_id = '-1'::integer)
         Index Searches: 1
   ->  Seq Scan on orders o (never executed)
         Filter: (customer_id = '-1'::integer)
(6 rows)
```

`(never executed)`. As the first step delivered no row, the expensive one was not even started.

</details>

**3.** Measure in a transaction what `DELETE FROM reviews WHERE rating <= 2` would do, without changing anything.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
EXPLAIN (ANALYZE, COSTS OFF, TIMING OFF, SUMMARY OFF, BUFFERS OFF)
DELETE FROM reviews WHERE rating <= 2;
ROLLBACK;
SELECT count(*) AS still_there FROM reviews;
```

```text
BEGIN
                      QUERY PLAN
------------------------------------------------------
 Delete on reviews (actual rows=0.00 loops=1)
   ->  Seq Scan on reviews (actual rows=1.00 loops=1)
         Filter: (rating <= 2)
         Rows Removed by Filter: 11
(4 rows)

ROLLBACK
 still_there
-------------
          12
(1 row)
```

</details>

## Summary

- Read plans from the inside to the outside. Each step delivers its rows to the one above.
- Time and rows are averages per loop. A step contains the time of the steps below it.
- Look for the step with the largest time of its own, and compare estimated with actual rows there.
- Pages (`Buffers`) are more reliable than milliseconds.
- `EXPLAIN ANALYZE` executes the statement. Use a transaction for changes.

---

Previous: [How the Planner Works](01-how-the-planner-works.md) | [Module 20 contents](README.md) | Next: [Scan Methods](03-scan-methods.md)
