# Module 21: Query Tuning

You know how data is stored, how indexes work, and how to read a plan. This module turns this into a craft: finding the right query, understanding the cause, and removing unnecessary work. Every recommendation was measured with a million rows, including those that did not help.

**Before you start:** complete [Module 20](../20-query-planner/README.md). The examples use the large tables, and Chapter 1 needs the library `pg_stat_statements`. If your container is older than this module, both commands are necessary:

```bash
docker compose up -d --wait
docker compose exec db psql -q -U student -d bookstore -f /performance/large-tables.sql
```

## Topics

| # | Topic | What it covers |
|---|---|---|
| 1 | [Finding Slow Queries](01-finding-slow-queries.md) | `pg_stat_statements`, logs, a method |
| 2 | [Query Rewriting](02-query-rewriting.md) | Sargable conditions, `OR`, the `LIMIT` trap, checking equivalence |
| 3 | [Common Anti-Patterns](03-common-anti-patterns.md) | What to look for in a code review |
| 4 | [Counting and Reporting Queries](04-counting-and-reporting-queries.md) | Cheaper counting, summaries, samples |
| 5 | [Table Partitioning](05-table-partitioning.md) | When it helps, when it does harm, maintenance |
| 6 | [Tuning Case Studies](06-tuning-case-studies.md) | Six cases from symptom to solution |

## Symptom and first suspicion

| Symptom | First suspicion | Chapter |
|---|---|---|
| Slow for everyone, always | A missing index | 6 |
| Slow since a particular day | Data has grown, or outdated statistics | [Module 20](../20-query-planner/05-statistics-and-row-estimates.md) |
| Slow after some time, fast after a restart of the application | A generic plan | 6 |
| Slower with `LIMIT` than without | An index in the sort order | 2 |
| Every query is fast, the page is slow | Too many queries | 3 |
| Slow only at certain times | Locks, competing reports | 1 |
| First pages fast, later ones slow | `OFFSET` | 3 |
| Deleting old data takes hours | Partition the table | 5 |

## The order of measures

1. Is the query necessary at all, and so often?
2. Are the statistics up to date?
3. Is a suitable index missing?
4. Can the query be written in a better way?
5. Can the result be prepared?
6. Only then: schema, partitions, larger hardware.

## Terms that are easy to confuse

| Terms | The difference |
|---|---|
| Average time and total time | What one user feels, and what burdens the server |
| `UNION` and `UNION ALL` | Removes duplicates, and does not |
| Partitioning and sharding | Several tables in one database, and several servers |
| Partition pruning and index search | Leaves out whole tables, and finds individual rows |
| Materialised view and summary table | Recalculated completely, and updated in sections |
| `TABLESAMPLE SYSTEM` and `BERNOULLI` | Random pages, and random rows |

## Check yourself

1. Which column of `pg_stat_statements` do you sort by, and why?
2. What makes a condition sargable?
3. Why can `LIMIT 10` make a query slower?
4. What do you store in a daily summary in place of the average?
5. What is the greatest advantage of partitions?
6. How do you prove that a rewritten query returns the same result?

[Back to course contents](../README.md) | Previous: [Module 20, Query Planner](../20-query-planner/README.md) | Next: [Module 22, Transactions and Concurrency](../22-transactions-and-concurrency/README.md)
