# Module 8: Subqueries, CTEs and Set Operations

Until now, most of your queries have answered a question in one step. Real questions often need several: calculate something, compare it with something else, combine the results. This module covers the tools for building queries out of other queries, and for keeping the result readable.

**Before you start:** complete [Module 7](../07-joins/README.md). The rules for `NULL` from [Module 2](../02-relational-model/03-null-and-three-valued-logic.md) return in chapters 3 and 4.

## Topics

| # | Topic | What it covers |
|---|---|---|
| 1 | [Scalar Subqueries and Derived Tables](01-scalar-subqueries-and-derived-tables.md) | A query as a value or as a table, aggregating twice |
| 2 | [Correlated Subqueries](02-correlated-subqueries.md) | One answer per row, the name trap, speed |
| 3 | [EXISTS, IN, ANY and ALL](03-exists-in-any-and-all.md) | Comparing with a set, lists from an application, empty sets |
| 4 | [UNION, INTERSECT and EXCEPT](04-union-intersect-and-except.md) | Combining results, proving that two queries agree |
| 5 | [Common Table Expressions](05-common-table-expressions.md) | Named steps, materialisation, changing data in a step |
| 6 | [Recursive CTEs](06-recursive-ctes.md) | Trees of any depth, paths, cycles |

## Which tool do I need?

| I want to | Use |
|---|---|
| Compare each row with an overall figure | A scalar subquery |
| Aggregate a result that is already aggregated | A derived table or a CTE |
| Compare each row with its own group | A join to a grouped derived table, or a correlated subquery for a few rows |
| Test whether related rows exist | `EXISTS` or `NOT EXISTS` |
| Filter by a list from my application | `= ANY ($1)` with an array |
| Put similar rows from several tables into one list | `UNION ALL` |
| Find rows that are in one result but not in another | `EXCEPT` or `NOT EXISTS` |
| Use the same intermediate result twice, or make a long query readable | A CTE |
| Follow a hierarchy of unknown depth | A recursive CTE |

## Terms that are easy to confuse

| Terms | The difference |
|---|---|
| Scalar subquery and derived table | One value, and a table in `FROM` |
| Correlated and uncorrelated | Depends on the outer row, and runs once |
| Derived table and CTE | Written where it is used, and named at the top |
| `<> ANY` and `<> ALL` | Differs from at least one, and differs from every one |
| `UNION` and `UNION ALL` | Removes repeated rows, and keeps them |
| `UNION` and `JOIN` | Adds rows, and adds columns |
| Inlined and materialised CTE | Merged into the query, and calculated separately |

## Check yourself

1. What does a scalar subquery return when it finds no row? And when it finds two?
2. Why should every column in a subquery have an alias in front of it?
3. What is `5 > ALL (...)` for an empty set?
4. Why is `UNION ALL` the better default?
5. When does PostgreSQL calculate a CTE separately?
6. What ends a recursive query, and what could prevent it from ending?

[Back to course contents](../README.md) | Previous: [Module 7, Joins](../07-joins/README.md) | Next: [Module 9, Window Functions](../09-window-functions/README.md)
