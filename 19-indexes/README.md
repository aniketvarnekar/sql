# Module 19: Indexes

An index is the most effective means of making a slow query fast. It is also the most common reason why writing becomes slow. This module covers all the types of index in PostgreSQL. Above all, it teaches you to design the *right* index for a query, and to do without the unnecessary ones.

**Before you start:** complete [Module 18](../18-storage-internals/README.md), especially the chapters on pages and row versions. The examples use three larger tables. Load them once from the root folder of the repository:

```bash
docker compose up -d --wait
docker compose exec db psql -q -U student -d bookstore -f /performance/large-tables.sql
```

## Topics

| # | Topic | What it covers |
|---|---|---|
| 1 | [B-tree Structure](01-b-tree-structure.md) | How a search works, selectivity, the price of an index |
| 2 | [Composite Indexes and Skip Scan](02-composite-indexes-and-skip-scan.md) | The order of the columns, sorting |
| 3 | [Covering Indexes and Index-Only Scans](03-covering-indexes-and-index-only-scans.md) | `INCLUDE`, visibility map |
| 4 | [Partial and Expression Indexes](04-partial-and-expression-indexes.md) | A part of the rows, calculated values, `LIKE` |
| 5 | [GIN Indexes](05-gin-indexes.md) | Arrays, `jsonb`, text |
| 6 | [GiST and SP-GiST Indexes](06-gist-and-sp-gist-indexes.md) | Time periods, distances |
| 7 | [BRIN and Hash Indexes](07-brin-and-hash-indexes.md) | Very large tables, long values |
| 8 | [Index Maintenance](08-index-maintenance.md) | Creating, checking, rebuilding, dropping |

## Which index for which query?

| Query | Index |
|---|---|
| `WHERE a = 1` | `(a)` |
| `WHERE a = 1 AND b > 5` | `(a, b)` |
| `WHERE a = 1 ORDER BY b DESC LIMIT 10` | `(a, b)` |
| `SELECT c ... WHERE a = 1`, very often | `(a) INCLUDE (c)` |
| `WHERE status = 'pending'`, rare value | `(created_at) WHERE status = 'pending'` |
| `WHERE lower(email) = '...'` | `(lower(email))` |
| `WHERE name LIKE 'abc%'` | `(name text_pattern_ops)` |
| `WHERE name LIKE '%abc%'` | GIN with `gin_trgm_ops` |
| `WHERE tags @> ARRAY['x']` | GIN on `tags` |
| `WHERE during && ...` | GiST on `during` |
| `ORDER BY position <-> ... LIMIT 5` | GiST on `position` |
| Days in a log table with a billion rows | BRIN on the time stamp |

## Checklist for a new index

1. Which frequent or slow query is it for?
2. Does it select only a small part of the rows?
3. Are the columns with `=` first, and the one for sorting or the range after them?
4. Can an existing index be extended instead?
5. Is a part of the rows enough?
6. Is one of its columns changed often?
7. Does `EXPLAIN` use it, with realistic data?
8. Will it be created with `CONCURRENTLY`?

## Terms that are easy to confuse

| Terms | The difference |
|---|---|
| Composite and covering index | Several columns, and *all* columns of a query |
| Key column and `INCLUDE` column | For searching and sorting, and only for returning |
| Partial and expression index | A part of the rows, and a calculated value |
| `Index Cond` and `Filter` | Narrows the search, and checks afterwards |
| Index scan and bitmap scan | Row by row, and first all addresses and then the pages |
| GIN and GiST | Elements in a value, and overlap or distance |
| Unused and invalid index | Nobody needs it, and it was never completed |

## Check yourself

1. Why does a search in a million rows need only about four pages?
2. Why does PostgreSQL sometimes ignore an index, although it matches the condition?
3. Which order of columns suits `WHERE a > 5 AND b = 1`?
4. What does a high value for `Heap Fetches` mean?
5. Why can a partial index not be used with `WHERE status = $1` in a generic plan?
6. Which index finds overlapping bookings?

[Back to course contents](../README.md) | Previous: [Module 18, Storage Internals](../18-storage-internals/README.md) | Next: [Module 20, Query Planner](../20-query-planner/README.md)
