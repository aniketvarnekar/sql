# Module 20: Query Planner

You write what you want, and the planner decides how it is done. This module teaches you to read and understand these decisions. After it, you will be able to look at an execution plan and say where the time goes, why the planner chose this way, and what could help. The next module applies this to slow queries.

**Before you start:** complete [Module 19](../19-indexes/README.md) on indexes. The examples use the same large tables. If necessary, load them again:

```bash
docker compose up -d --wait
docker compose exec db psql -q -U student -d bookstore -f /performance/large-tables.sql
```

## Topics

| # | Topic | What it covers |
|---|---|---|
| 1 | [How the Planner Works](01-how-the-planner-works.md) | Cost, simplification, custom and generic plans |
| 2 | [Reading EXPLAIN ANALYZE](02-reading-explain-analyze.md) | Every number in a plan, and a method for reading |
| 3 | [Scan Methods](03-scan-methods.md) | Sequential, index, bitmap and index-only scans |
| 4 | [Join Algorithms](04-join-algorithms.md) | Nested loop, hash join, merge join |
| 5 | [Statistics and Row Estimates](05-statistics-and-row-estimates.md) | Why estimates are wrong, and how to correct them |
| 6 | [Sorting, Memory and Parallelism](06-sorting-memory-and-parallelism.md) | `work_mem`, grouping, parallel plans |

## Reading a plan in five steps

1. **Total time**: planning or execution?
2. **Where?** From the inside to the outside, find the step with the largest time of its own. Multiply by `loops`.
3. **Estimate**: do the estimated and the actual `rows` agree, at least roughly?
4. **Waste**: many `Rows Removed`, or many pages for few rows?
5. **Memory**: `Disk`, `temp`, `Batches`, `lossy`?

## What does this line in the plan mean?

| You see | Possible cause | Chapter |
|---|---|---|
| `Seq Scan` with many `Rows Removed by Filter` | An index is missing | 3 |
| `Index Scan` with many `Rows Removed by Filter` | The index does not fit exactly | 3 |
| `rows=1` estimated, thousands found | Statistics are missing or dependent columns | 5 |
| `Nested Loop` with thousands of `loops` | Wrong estimate, or an index is missing inside | 4 |
| `Join Filter` with many removed rows | No equality in the condition | 4 |
| `external merge  Disk` | Too little `work_mem`, or too many rows | 6 |
| `Heap Fetches` high | Vacuum is too rare | [Module 19](../19-indexes/03-covering-indexes-and-index-only-scans.md) |
| Fast in `psql`, slow in the application | Generic plan | 1 |

## Terms that are easy to confuse

| Terms | The difference |
|---|---|
| Cost and time | A relative estimate, and measured milliseconds |
| `rows` on the left and on the right | Estimated, and measured per loop |
| `Index Cond` and `Filter` | Narrows the search, and checks afterwards |
| Index scan and bitmap scan | Row by row in index order, and page by page in table order |
| Outer and inner side of a nested loop | Read once, and searched for each outer row |
| Custom and generic plan | For these values, and for any values |
| `ANALYZE` and `EXPLAIN ANALYZE` | Collects statistics, and executes and measures a query |

## Check yourself

1. What does a cost of 456 tell you, and what does it not?
2. A step has `actual time=0.0..0.3` and `loops=5000`. How long did it take in total?
3. When is a `Seq Scan` the best choice?
4. Which join algorithm can process `a.x < b.y`?
5. Why does the planner estimate `city = 'Paris' AND country = 'France'` too low?
6. Why is `work_mem = 1 GB` dangerous as a global setting?

[Back to course contents](../README.md) | Previous: [Module 19, Indexes](../19-indexes/README.md) | Next: [Module 21, Query Tuning](../21-query-tuning/README.md)
