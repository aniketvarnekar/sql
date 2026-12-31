# Module 14: Schema Migrations

A schema is never finished. This module is about changing one that is in use: in a traceable way, without locking out the users, and with a way back. With it, the part of the course on design is complete.

**Before you start:** complete [Module 11](../11-tables-and-constraints/README.md) on constraints and [Module 12](../12-modifying-data/README.md) on updates. Locks are explained here as far as necessary. [Module 22](../22-transactions-and-concurrency/06-table-level-locks.md) covers them in full.

## Topics

| # | Topic | What it covers |
|---|---|---|
| 1 | [Versioned Migrations](01-versioned-migrations.md) | Changes as files, a small tool, rules for teams |
| 2 | [DDL Locks and Safe Changes](02-ddl-locks-and-safe-changes.md) | The lock queue, the cost of each change, gentle alternatives |
| 3 | [Expand and Contract](03-expand-and-contract.md) | Renaming and converting while old code is running |
| 4 | [Backfilling Large Tables](04-backfilling-large-tables.md) | Changing millions of rows in batches |

## Checklist for a migration

1. Is it a new file, and does it contain only one subject?
2. Does the version of the application that is running now still work afterwards?
3. Does it read or rewrite all rows? How many are there in production?
4. Is `lock_timeout` set, and is the migration repeated if it fails?
5. Are constraints added with `NOT VALID`, and indexes with `CONCURRENTLY`?
6. Is mass data changed separately, in batches?
7. Has it been tested with realistic data?
8. What do you do if it fails half way?

## Quick or slow?

| Usually immediate | Reads all rows | Rewrites all rows |
|---|---|---|
| Add a column with a constant default | `SET NOT NULL` | `integer` to `bigint` |
| Drop or rename a column | `ADD CHECK` | Stored generated column |
| Longer `varchar`, or to `text` | `ADD FOREIGN KEY` | Default with `random()` or similar |
| `ADD CONSTRAINT ... NOT VALID` | `CREATE INDEX` | `numeric` with a different number of decimals |

Even the immediate ones wait for a lock, and need a timeout.

## Terms that are easy to confuse

| Terms | The difference |
|---|---|
| Migration and backfill | Changes the structure, and fills in data |
| `lock_timeout` and `statement_timeout` | Limits waiting for a lock, and the entire duration |
| `NOT VALID` and `NOT ENFORCED` | Applies to new rows, and to none |
| Expand and contract | Add the new, and remove the old |
| Down migration and rollback of code | Changes the schema back, and only starts the old program |

## Check yourself

1. Why must the version entry be in the same transaction as the change?
2. How can an `ALTER TABLE` of one millisecond block everything for a minute?
3. Why do `NOT VALID` and `VALIDATE` belong in separate transactions?
4. What remains after a failed `CREATE INDEX CONCURRENTLY`?
5. In which order do you deploy a new column and the code that uses it?
6. Why do 200 small updates disturb less than a large one, if both take the same time?

[Back to course contents](../README.md) | Previous: [Module 13, Data Modelling](../13-data-modelling/README.md) | Next: [Module 15, Views](../15-views/README.md)
