# SQL: From First Query to Production

A structured SQL course for people who can already program. Where application code is needed, it is in Java. The course starts with no database knowledge and works towards the skills of a backend developer who can design schemas, tune slow queries and handle concurrent changes safely.

- **One realistic database.** Every module uses the same online bookstore, with the gaps and exceptions that real data has.
- **Real output.** The query results shown come from running the queries on PostgreSQL 18.
- **Reasons, not only syntax.** Each topic explains the problem being solved, how PostgreSQL handles it, and what goes wrong in practice.
- **Practice built in.** Every topic ends with interview questions and exercises, with answers you can open when you are ready.

## Quick start

You need [Docker](https://docs.docker.com/get-started/get-docker/). From the root folder of this repository:

```bash
docker compose up -d --wait
docker compose exec db psql -U student -d bookstore
```

Then try a query:

```sql
SELECT title, price
FROM books
ORDER BY price DESC
LIMIT 3;
```

```text
            title            | price
-----------------------------+-------
 Designing Small Systems     | 42.00
 Data Structures Illustrated | 38.00
 Queries in Practice         | 34.50
(3 rows)
```

Type `\q` to leave. For an explanation of each step, an installation without Docker, and help with problems, see [Environment Setup](01-introduction/03-environment-setup.md).

## Learning path

```mermaid
flowchart LR
    A["<b>A. Foundations</b><br/>Modules 1-3"] --> B["<b>B. Querying</b><br/>Modules 4-10"]
    B --> C["<b>C. Design</b><br/>Modules 11-14"]
    C --> D["<b>D. Programming</b><br/>Modules 15-17"]
    C --> E["<b>E. Performance</b><br/>Modules 18-22"]
    D --> F["<b>F. Production</b><br/>Modules 23-26"]
    E --> F
```

Stages A to C are best read in order. After that, D and E can be read in either order. Stage F assumes both.

## Contents

### A. Foundations

| # | Module | What it covers |
|---|---|---|
| 1 | [Introduction](01-introduction/README.md) | Databases, SQL, setup, `psql`, how a query runs |
| 2 | [Relational model](02-relational-model/README.md) | Relations, keys, schemas, `NULL`, relational algebra |
| 3 | [Data types](03-data-types/README.md) | Numbers, text, dates and time zones, enums, arrays, ranges |

### B. Querying

| # | Module | What it covers |
|---|---|---|
| 4 | [Query fundamentals](04-query-fundamentals/README.md) | Selecting, filtering, sorting, pagination, execution order |
| 5 | [Functions and expressions](05-functions-and-expressions/README.md) | Text, number and date functions, `CASE`, casting |
| 6 | [Aggregation](06-aggregation/README.md) | `GROUP BY`, `HAVING`, `FILTER`, grouping sets, percentiles |
| 7 | [Joins](07-joins/README.md) | Inner, outer, self, semi, anti and lateral joins, common pitfalls |
| 8 | [Subqueries, CTEs and set operations](08-subqueries-ctes-and-set-operations/README.md) | Correlated subqueries, `EXISTS`, `UNION`, recursion |
| 9 | [Window functions](09-window-functions/README.md) | Ranking, offsets, frames, running totals |
| 10 | [Query patterns](10-query-patterns/README.md) | Top N per group, duplicates, gaps and islands, pivoting, cohorts |

### C. Design

| # | Module | What it covers |
|---|---|---|
| 11 | [Tables and constraints](11-tables-and-constraints/README.md) | Keys, foreign keys, checks, exclusion constraints, identity columns |
| 12 | [Modifying data](12-modifying-data/README.md) | `INSERT`, `UPDATE`, `DELETE`, upsert, `MERGE`, bulk loading |
| 13 | [Data modelling](13-data-modelling/README.md) | Normal forms, denormalisation, hierarchies, history, star schemas |
| 14 | [Schema migrations](14-schema-migrations/README.md) | Safe changes, expand and contract, backfilling large tables |

### D. Database programming

| # | Module | What it covers |
|---|---|---|
| 15 | [Views](15-views/README.md) | Ordinary, updatable and materialised views |
| 16 | [Functions, procedures and triggers](16-functions-procedures-and-triggers/README.md) | SQL and PL/pgSQL, and where business logic belongs |
| 17 | [JSON and text search](17-json-and-text-search/README.md) | JSONB, JSON path, full-text search, fuzzy matching |

### E. Internals and performance

| # | Module | What it covers |
|---|---|---|
| 18 | [Storage internals](18-storage-internals/README.md) | Pages, MVCC, vacuum, HOT updates, TOAST, the write-ahead log |
| 19 | [Indexes](19-indexes/README.md) | B-tree, composite, covering, partial, GIN, GiST, BRIN, maintenance |
| 20 | [Query planner](20-query-planner/README.md) | Reading plans, scan and join methods, statistics |
| 21 | [Query tuning](21-query-tuning/README.md) | Finding slow queries, rewriting, anti-patterns, partitioning |
| 22 | [Transactions and concurrency](22-transactions-and-concurrency/README.md) | ACID, isolation levels, locks, deadlocks, job queues |

### F. Production

| # | Module | What it covers |
|---|---|---|
| 23 | [Application integration](23-application-integration/README.md) | SQL injection, connection pooling, ORMs, retries |
| 24 | [Security](24-security/README.md) | Roles, privileges, row-level security, encryption |
| 25 | [Operations](25-operations/README.md) | Configuration, monitoring, backup, replication, upgrades |
| 26 | [Scaling and ecosystem](26-scaling-and-ecosystem/README.md) | Read scaling, sharding, extensions, other databases |

## How to use the course

1. **Run the examples.** Type them, change them, and predict the result before you press Enter.
2. **Break things.** Resetting the database takes a few seconds, so there is nothing to protect.
3. **Try each exercise before opening its answer.** Being wrong first is what makes the answer stick.

The [database reference](database/README.md) describes every table and is worth keeping open as you read.
