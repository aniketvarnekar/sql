# Module 4: Query Fundamentals

This module covers the parts of `SELECT` that you will use every day: choosing columns, filtering, searching text, sorting, removing duplicates and splitting results into pages. It ends with the order in which a query really takes effect, which explains most of the errors people meet along the way.

**Before you start:** complete [Module 2](../02-relational-model/README.md), and at least the first three chapters of [Module 3](../03-data-types/README.md). A few examples use joins, `GROUP BY` or window functions before the modules that teach them. Read those for the idea, and do not worry about the syntax yet.

## Topics

| # | Topic | What it covers |
|---|---|---|
| 1 | [SELECT and Expressions](01-select-and-expressions.md) | Columns, calculations, aliases, `SELECT *`, `VALUES` |
| 2 | [Filtering with WHERE](02-filtering-with-where.md) | Conditions, precedence, `IN`, `BETWEEN`, `NULL`, optional filters |
| 3 | [Pattern Matching and Regex](03-pattern-matching-and-regex.md) | `LIKE`, `ILIKE`, regular expressions, patterns and indexes |
| 4 | [Sorting](04-sorting.md) | Ties, position of `NULL`, custom orders, cost |
| 5 | [DISTINCT and DISTINCT ON](05-distinct-and-distinct-on.md) | Removing duplicates, one row per group |
| 6 | [LIMIT, OFFSET and Keyset Pagination](06-limit-offset-and-keyset-pagination.md) | First rows, paging that stays fast and correct |
| 7 | [Logical Execution Order](07-logical-execution-order.md) | The steps of a query, and what each clause can see |

Read them in order. Chapter 7 brings the others together.

## The shape of a query

```text
SELECT   columns and expressions      5  what to return
FROM     tables                       1  where the data is
WHERE    conditions on rows           2  which rows
GROUP BY columns                      3  how to group them
HAVING   conditions on groups         4  which groups
ORDER BY columns                      6  in which order
LIMIT    number                       7  how many
```

The numbers show the order in which the clauses take effect. `GROUP BY` and `HAVING` are taught in [Module 6](../06-aggregation/README.md).

## Terms that are easy to confuse

| Terms | The difference |
|---|---|
| `'text'` and `"name"` | A value, and the name of a column or table |
| `LIKE` and `~` | A simple pattern for the whole text, and a regular expression that matches anywhere |
| `DISTINCT` and `DISTINCT ON` | Removes duplicate rows, and keeps the first row of each group |
| `WHERE` and `HAVING` | Filters rows before grouping, and groups afterwards |
| `LIMIT` and `FETCH FIRST ... WITH TIES` | Stops at the number, and includes rows equal to the last |
| `OFFSET` and keyset pagination | Skips rows by counting them, and continues after a known row |
| Logical and physical order | What the result must be, and how the database produces it |

## Check yourself

1. How does PostgreSQL read `a OR b AND c`?
2. Why can `WHERE x = 1` and `WHERE x <> 1` together return fewer rows than the table has?
3. Which of `LIKE 'The%'` and `LIKE '%Maps'` can use a B-tree index, and what kind of index does it need?
4. Why should a sorted, paged list always end its `ORDER BY` with a unique column?
5. How do you get the latest order of each customer?
6. Why is page 10,000 slow with `OFFSET`, and what is the alternative?
7. Why does `ORDER BY` accept a column alias when `WHERE` does not?

[Back to course contents](../README.md) | Previous: [Module 3, Data Types](../03-data-types/README.md) | Next: [Module 5, Functions and Expressions](../05-functions-and-expressions/README.md)
