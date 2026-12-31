# Module 12: Modifying Data

Reading the wrong data is annoying. Writing the wrong data is permanent. This module covers the statements that insert, change and delete rows, with particular attention to what goes wrong in practice: two users at the same moment, a list with duplicates, a file with errors, and a missing `WHERE`.

**Before you start:** complete [Module 11](../11-tables-and-constraints/README.md), since upserts rely on unique constraints. You should also know [joins](../07-joins/README.md) and [common table expressions](../08-subqueries-ctes-and-set-operations/05-common-table-expressions.md).

> [!IMPORTANT]
> All examples that change data run between `BEGIN` and `ROLLBACK`. If you run them without, and want your sample data back, see [Environment Setup](../01-introduction/03-environment-setup.md) for how to reset the database.

## Topics

| # | Topic | What it covers |
|---|---|---|
| 1 | [INSERT and RETURNING](01-insert-and-returning.md) | Many rows, rows from a query, generated ids, parent and children |
| 2 | [UPDATE](02-update.md) | Updates from other tables, lost updates, version numbers |
| 3 | [DELETE and TRUNCATE](03-delete-and-truncate.md) | Archiving, emptying tables, deleting in batches |
| 4 | [Upsert with ON CONFLICT](04-upsert-with-on-conflict.md) | Insert or update, safely with many sessions |
| 5 | [MERGE](05-merge.md) | Synchronising a table with a list |
| 6 | [Bulk Loading with COPY](06-bulk-loading-with-copy.md) | Files, faulty rows, staging tables, speed |

## Which statement?

| Task | Statement |
|---|---|
| Add rows | `INSERT` with many rows |
| Add rows from another table | `INSERT ... SELECT` |
| Change rows using another table | `UPDATE ... FROM` |
| Insert, or update if present | `INSERT ... ON CONFLICT DO UPDATE` |
| Insert, or skip if present | `INSERT ... ON CONFLICT DO NOTHING` |
| Make a table equal to a list | `MERGE` |
| Move rows to an archive | `WITH moved AS (DELETE ... RETURNING *) INSERT ...` |
| Empty a table | `TRUNCATE` |
| Load a file | `COPY` or `\copy` |

## Before you change data by hand

1. Run the condition as a `SELECT`, and note the number of rows.
2. `BEGIN`.
3. Run the change, and compare the number of rows.
4. Check the result.
5. `COMMIT` or `ROLLBACK`, without delay.

## Terms that are easy to confuse

| Terms | The difference |
|---|---|
| `DELETE` and `TRUNCATE` | Removes selected rows, and empties the entire table with a strong lock |
| `EXCLUDED` and the table name | The row you tried to insert, and the row that exists |
| `ON CONFLICT` and `MERGE` | Safe for simultaneous inserts, and more flexible |
| `COPY` and `\copy` | File on the server, and file on your computer |
| Optimistic and pessimistic locking | Check when saving, and lock when reading |
| `old` and `new` | Values before and after the change, in `RETURNING` |

## Check yourself

1. How do you insert an order and its items in one statement?
2. Why is `SET stock = stock - 1` safe, and reading the stock first is not?
3. What does `UPDATE ... FROM` do if the source contains a key twice? What does `MERGE` do?
4. Why does a table not shrink after `DELETE`?
5. When does `ON CONFLICT DO NOTHING RETURNING id` return nothing?
6. Why should a file from a partner first go into a staging table?

[Back to course contents](../README.md) | Previous: [Module 11, Tables and Constraints](../11-tables-and-constraints/README.md) | Next: [Module 13, Data Modelling](../13-data-modelling/README.md)
