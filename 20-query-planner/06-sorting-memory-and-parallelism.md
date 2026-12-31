# Sorting, Memory and Parallelism

Previous: [Statistics and Row Estimates](05-statistics-and-row-estimates.md) | [Module 20 contents](README.md) | Next: [Finding Slow Queries](../21-query-tuning/01-finding-slow-queries.md)

Sorting, grouping and hash joins need memory. If the permitted amount is not enough, PostgreSQL writes intermediate results to the disk. For large evaluations, several processes can also share the work. This chapter covers the settings for both, and explains why "more" is not always better.

**You will learn to:**

- recognise in a plan whether the memory was sufficient
- set `work_mem` sensibly, without endangering the server
- distinguish between the methods for grouping
- understand parallel plans, and know their limits

## Sorting

The line `Sort Method` shows how sorting was done:

```sql
CREATE TEMP TABLE codes AS SELECT n, md5(n::text) AS code FROM generate_series(1, 30000) AS n;
ANALYZE codes;

SET work_mem = '256kB';
EXPLAIN (ANALYZE, COSTS OFF, TIMING OFF, SUMMARY OFF, BUFFERS OFF) SELECT * FROM codes ORDER BY code;
SET work_mem = '16MB';
EXPLAIN (ANALYZE, COSTS OFF, TIMING OFF, SUMMARY OFF, BUFFERS OFF) SELECT * FROM codes ORDER BY code;
EXPLAIN (ANALYZE, COSTS OFF, TIMING OFF, SUMMARY OFF, BUFFERS OFF) SELECT * FROM codes ORDER BY code LIMIT 5;
```

```text
SELECT 30000
ANALYZE
SET
                       QUERY PLAN
--------------------------------------------------------
 Sort (actual rows=30000.00 loops=1)
   Sort Key: code
   Sort Method: external merge  Disk: 1400kB
   ->  Seq Scan on codes (actual rows=30000.00 loops=1)
(4 rows)

SET
                       QUERY PLAN
--------------------------------------------------------
 Sort (actual rows=30000.00 loops=1)
   Sort Key: code
   Sort Method: quicksort  Memory: 2409kB
   ->  Seq Scan on codes (actual rows=30000.00 loops=1)
(4 rows)

                          QUERY PLAN
--------------------------------------------------------------
 Limit (actual rows=5.00 loops=1)
   ->  Sort (actual rows=5.00 loops=1)
         Sort Key: code
         Sort Method: top-N heapsort  Memory: 25kB
         ->  Seq Scan on codes (actual rows=30000.00 loops=1)
(5 rows)
```

| Method | Meaning |
|---|---|
| `quicksort  Memory` | Everything fitted into memory |
| `top-N heapsort  Memory` | Only the first N rows in the sort order are kept. Needs hardly any memory |
| `external merge  Disk` | Sorted in parts, and written to temporary files |
| `Incremental Sort` | The input is already partly sorted. Only small groups are sorted |

The best sort is the one that does not take place. An [index in the right order](../19-indexes/02-composite-indexes-and-skip-scan.md#avoiding-a-sort) makes it unnecessary.

How bad is the disk? For sorting a million orders by `total`, I measured:

| `work_mem` | Method | Time |
|---|---|---|
| 4 MB (default) | `external merge`, 48 MB on disk | 596 ms |
| 256 MB | `quicksort`, 79 MB in memory | 533 ms |
| 4 MB, with `LIMIT 10` | `top-N heapsort`, 26 kB | 141 ms |

The difference between the first two is only 11%. The temporary files went to a fast SSD, and the operating system's cache absorbed most of it. On a busy server with slow storage, it can be a multiple. The large gain is in the last row: asking for fewer rows.

Note also: in memory, the data needs more space than on the disk, here 79 MB in place of 48 MB.

## work_mem

`work_mem` is the memory that **a single step** in a plan may use before it switches to the disk. The default is 4 MB. For hash tables, it is multiplied by `hash_mem_multiplier` (2), so 8 MB.

> [!WARNING]
> `work_mem` is not a limit per connection or per server. A query with three sorts and two hash joins can use it five times or more, and with parallel processes, several times over again. 100 connections × 5 steps × 64 MB are already 32 GB. If the server runs out of memory, the operating system may kill PostgreSQL.

Therefore:

- Leave the global value moderate: 4 to 32 MB for applications with many connections, and more for a few large evaluations.
- Increase it selectively where it is needed:

```sql
BEGIN;
SET LOCAL work_mem = '128MB';
SHOW work_mem;
COMMIT;
SHOW work_mem;
```

```text
BEGIN
SET
 work_mem
----------
 128MB
(1 row)

COMMIT
 work_mem
----------
 4MB
(1 row)
```

It can also be set for a role that creates reports: `ALTER ROLE reporting SET work_mem = '128MB'`.

You find out whether it is too low with `log_temp_files = 0`, which records each temporary file in the log, and with the columns `temp_files` and `temp_bytes` in `pg_stat_database`.

## Grouping

For `GROUP BY` and `DISTINCT`, there are two methods:

| In the plan | Procedure | Good for |
|---|---|---|
| `HashAggregate` | A hash table with one entry per group | Few groups, unsorted input |
| `GroupAggregate` | The input is sorted, and each group is completed before the next | Sorted input, a great number of groups |

```sql
EXPLAIN (COSTS OFF) SELECT status, sum(total) FROM large.orders GROUP BY status;

BEGIN;
CREATE INDEX oc ON large.orders (customer_id) INCLUDE (total);
EXPLAIN (COSTS OFF) SELECT customer_id, sum(total) FROM large.orders GROUP BY customer_id;
ROLLBACK;
```

```text
        QUERY PLAN
--------------------------
 HashAggregate
   Group Key: status
   ->  Seq Scan on orders
(3 rows)

BEGIN
CREATE INDEX
                QUERY PLAN
------------------------------------------
 GroupAggregate
   Group Key: customer_id
   ->  Index Only Scan using oc on orders
(3 rows)

ROLLBACK
```

In the second case, a covering index delivers the rows in the right order. Neither sorting nor a hash table is needed.

If a hash table becomes too large, it is processed in parts:

| `work_mem` | `HashAggregate` with 100,000 groups | Time |
|---|---|---|
| 4 MB | `Batches: 5`, 24 MB on disk | 356 ms |
| 256 kB | `Batches: 161`, 32 MB on disk | 545 ms |

With hash joins, the same information is in the `Hash` node: `Buckets: 16384  Batches: 16  Memory Usage: 346kB`. `Batches: 1` means that everything fitted.

## Parallel execution

For large tables, PostgreSQL can start additional processes (*workers*):

![Three processes read the table together. Each forms partial sums, and Gather collects them.](images/parallel-plan.svg)

*Figure 1. The leader takes part, and combines the partial results at the end.*

For `large.orders`, this was switched off until now, with `parallel_workers = 0`, to keep the plans simple. In a transaction, you can allow it:

```sql
BEGIN;
ALTER TABLE large.orders RESET (parallel_workers);
EXPLAIN (COSTS OFF) SELECT status, sum(total) FROM large.orders GROUP BY status;
ROLLBACK;
```

```text
BEGIN
ALTER TABLE
                     QUERY PLAN
-----------------------------------------------------
 Finalize GroupAggregate
   Group Key: status
   ->  Gather Merge
         Workers Planned: 2
         ->  Sort
               Sort Key: status
               ->  Partial HashAggregate
                     Group Key: status
                     ->  Parallel Seq Scan on orders
(9 rows)

ROLLBACK
```

| Step | Task |
|---|---|
| `Parallel Seq Scan` | Each process takes the next free block of pages |
| `Partial HashAggregate` | Each process adds up its own rows |
| `Gather` / `Gather Merge` | The leader collects the results, with `Merge` in sorted order |
| `Finalize GroupAggregate` | The partial results become the final ones |

With `EXPLAIN ANALYZE`, `loops=3` appears for the parallel part. The rows shown are again an average per process: 333,333 × 3.

### How much does it bring?

| Processes | Time |
|---|---|
| 1 | 177 ms |
| 3 (leader and 2 workers) | 107 ms |

Not three times, but 1.7 times as fast. My container has only two processor cores, and starting the processes and collecting the results costs time too. In a second test with seven processes, the time for a simple sum hardly fell: from 116 to 95 ms. More processes than cores bring nothing.

### When is it not parallel?

| Reason | Details |
|---|---|
| The table is too small | At least 8 MB (`min_parallel_table_scan_size`) |
| The result has many rows | Passing them to the leader costs too much (`parallel_tuple_cost`) |
| A function is not `PARALLEL SAFE` | Your own functions are considered unsafe by default |
| The query changes data | `UPDATE` and `DELETE` do not run in parallel |
| No process is free | `max_parallel_workers` is the limit for the whole server |

```sql
BEGIN;
ALTER TABLE large.orders RESET (parallel_workers);
CREATE FUNCTION with_tax(p_amount numeric) RETURNS numeric
LANGUAGE plpgsql IMMUTABLE AS $$ BEGIN RETURN p_amount * 1.2; END $$;
EXPLAIN (COSTS OFF) SELECT sum(with_tax(total)) FROM large.orders;
ALTER FUNCTION with_tax PARALLEL SAFE;
EXPLAIN (COSTS OFF) SELECT sum(with_tax(total)) FROM large.orders;
ROLLBACK;
```

```text
BEGIN
ALTER TABLE
CREATE FUNCTION
        QUERY PLAN
--------------------------
 Aggregate
   ->  Seq Scan on orders
(2 rows)

ALTER FUNCTION
                  QUERY PLAN
-----------------------------------------------
 Finalize Aggregate
   ->  Gather
         Workers Planned: 2
         ->  Partial Aggregate
               ->  Parallel Seq Scan on orders
(5 rows)

ROLLBACK
```

### Settings

| Setting | Default | Meaning |
|---|---|---|
| `max_parallel_workers_per_gather` | 2 | Workers per `Gather` step |
| `max_parallel_workers` | 8 | Workers for the whole server |
| `max_worker_processes` | 8 | All background processes, only changeable with a restart |

In a web application with many simultaneous short queries, all cores are already busy. Parallel plans hardly help there, and can even do harm. For evaluations by a few users, 4 or more workers per query are sensible.

## Just-in-time compilation

For expensive queries (cost above 100,000), PostgreSQL can translate expressions into machine code. In the output of `EXPLAIN ANALYZE`, a section `JIT` then appears, with its times (but not with `COSTS OFF`). For long evaluations, this saves time. For medium-length queries, the translation sometimes takes longer than the query itself. If you see a high value under `JIT: ... Total` in relation to the total time, switch it off for this query (`SET jit = off`), or increase `jit_above_cost`.

## What to do about lack of memory

```mermaid
flowchart TD
    A["external merge or<br/>Batches above 1"] --> B{"Are all rows and<br/>columns needed?"}
    B -->|no| C["Filter earlier,<br/>fewer columns, LIMIT"]
    B -->|yes| D{"Can an index<br/>deliver the order?"}
    D -->|yes| E["Create the index"]
    D -->|no| F{"Frequent query?"}
    F -->|yes| G["Prepare the result:<br/>materialised view"]
    F -->|no| H["Raise work_mem for<br/>this query only"]
```

## Differences in other databases

- **MySQL**: `sort_buffer_size` and `join_buffer_size`. Queries are executed by a single thread, with few exceptions.
- **SQL Server**: a query reserves its memory before it starts (*memory grant*), and parallelism is controlled with `MAXDOP`.
- **Oracle**: a common limit for all sessions (`PGA_AGGREGATE_TARGET`), distributed automatically.
- PostgreSQL has no common upper limit for `work_mem`. This makes caution particularly important.

## Common mistakes

- **Setting `work_mem = '1GB'` globally.**
- **Increasing `work_mem` when the query asks for too many rows.**
- **Expecting a parallel query to be as many times faster as it has processes.**
- **Forgetting `PARALLEL SAFE`** on your own simple functions.
- **`SELECT *` with `ORDER BY`.** All columns are sorted along with it, and need memory.

## Interview questions

<details>
<summary><strong>1. What is <code>work_mem</code>, and why is a high global value dangerous?</strong></summary>

The memory that each sorting or hashing step may use before it switches to temporary files. It applies per step and per process, and not per query or connection. With many simultaneous queries, a high value multiplies, and the server can run out of memory. It is better to increase it for individual queries or roles.

</details>

<details>
<summary><strong>2. What does <code>Sort Method: external merge Disk: 48MB</code> tell you?</strong></summary>

The data did not fit into `work_mem`, and was sorted in parts using temporary files. Possible remedies are fewer rows or columns, an index in the right order, or more `work_mem` for this query. In memory, more than 48 MB would be needed.

</details>

<details>
<summary><strong>3. When does PostgreSQL not use a parallel plan, although the table is large?</strong></summary>

If the result has many rows, a function is not `PARALLEL SAFE`, the statement changes data, all workers are busy, or an index scan with few rows is cheaper. Settings can also forbid it.

</details>

<details>
<summary><strong>4. What is the difference between <code>HashAggregate</code> and <code>GroupAggregate</code>?</strong></summary>

`HashAggregate` keeps one entry per group in a hash table, and can process unsorted input. `GroupAggregate` needs sorted input, but only has to remember one group at a time. If an index delivers the order, it is very economical, and can stop early with `LIMIT`.

</details>

## Exercises

**1.** A server has 32 GB of memory, of which 8 GB are for `shared_buffers`, and up to 200 connections. Estimate a safe global `work_mem`, if each query has on average two steps that need memory.

<details>
<summary>Show answer</summary>

About 20 GB remain, if you leave some for the operating system. 20 GB / (200 × 2) = 50 MB is the arithmetical limit if everything happens at the same time. Parallel processes and hash tables with a double limit reduce this. 8 to 16 MB is a cautious value. Fewer connections, through a connection pool, are the better solution ([Module 23](../23-application-integration/02-connection-pooling.md#how-large-should-the-pool-be)).

</details>

**2.** Compare the sort methods for `SELECT customer_id FROM large.customers ORDER BY email` with `LIMIT 20` and without. What do you expect?

<details>
<summary>Show answer</summary>

```sql
EXPLAIN (ANALYZE, COSTS OFF, TIMING OFF, SUMMARY OFF, BUFFERS OFF)
SELECT customer_id FROM large.customers ORDER BY email LIMIT 20;
```

```text
                            QUERY PLAN
-------------------------------------------------------------------
 Limit (actual rows=20.00 loops=1)
   ->  Sort (actual rows=20.00 loops=1)
         Sort Key: email
         Sort Method: top-N heapsort  Memory: 26kB
         ->  Seq Scan on customers (actual rows=100000.00 loops=1)
(5 rows)
```

With `LIMIT`, a small heap of 20 rows is enough. Without it, 100,000 rows have to be sorted, which needs more than 4 MB and goes to the disk.

</details>

**3.** In a plan you find `Workers Planned: 4` and `Workers Launched: 1`. What does this mean?

<details>
<summary>Show answer</summary>

The planner had expected four workers, but only one was available. The others were busy with other queries, and `max_parallel_workers` or `max_worker_processes` was reached. The query is then slower than planned. If this happens often, allow fewer workers per query, or increase the limits if there are enough cores.

</details>

## Summary

- `external merge` and `Batches` greater than 1 show that memory was insufficient.
- `work_mem` applies per step. Raise it selectively, and not globally.
- An index in the right order, or fewer rows, is better than more memory.
- Parallel plans help with large evaluations, if there are enough processor cores.
- Mark your own harmless functions as `PARALLEL SAFE`.

---

Previous: [Statistics and Row Estimates](05-statistics-and-row-estimates.md) | [Module 20 contents](README.md) | Next: [Finding Slow Queries](../21-query-tuning/01-finding-slow-queries.md)
