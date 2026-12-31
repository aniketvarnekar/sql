# Module 6: Aggregation

Aggregation turns many rows into a few meaningful figures: totals, averages, counts and rates. It is behind every report and dashboard. The syntax is short. The difficulty lies in being sure that the number is right, so this module pays special attention to the ways in which a plausible total can be wrong.

**Before you start:** complete [Module 4](../04-query-fundamentals/README.md) and chapters 4 and 5 of [Module 5](../05-functions-and-expressions/README.md), on `CASE` and `NULL`. Several examples join two tables. Module 7 teaches joins properly. Until then, read `JOIN ... ON` as "with the matching rows from".

## Topics

| # | Topic | What it covers |
|---|---|---|
| 1 | [Aggregate Functions](01-aggregate-functions.md) | Counting, adding, averaging, lists, `NULL` and empty input |
| 2 | [GROUP BY](02-group-by.md) | One result per group, the grain, empty groups, inflated totals |
| 3 | [HAVING](03-having.md) | Filtering groups; "both", "all" and "none" questions |
| 4 | [FILTER and Conditional Aggregation](04-filter-and-conditional-aggregation.md) | Several figures in one query, pivots, rates |
| 5 | [Grouping Sets, ROLLUP and CUBE](05-grouping-sets-rollup-and-cube.md) | Subtotals and grand totals |
| 6 | [Statistical and Ordered-Set Aggregates](06-statistical-and-ordered-set-aggregates.md) | Medians, percentiles, spread, correlation |

Chapters 1 to 4 are essential. Chapters 5 and 6 are for reporting and monitoring, and can wait until you need them.

## Before you trust a total

Ask these questions about any grouped query:

1. **What is one row of the result?** Finish the sentence "one row is one ...".
2. **Could a join have repeated rows?** Compare `count(*)` with `count(DISTINCT key)`.
3. **Which rows are missing?** Think of inner joins, `NULL`, and groups without rows.
4. **Which rows should not be there?** Think of cancelled, refunded, failed and test data.
5. **Do the parts add up to the whole?** Check against a simple query without joins.

## Terms that are easy to confuse

| Terms | The difference |
|---|---|
| `count(*)` and `count(x)` | Rows, and rows in which `x` has a value |
| `WHERE` and `HAVING` | Filters rows before grouping, and groups afterwards |
| `WHERE` and `FILTER` | Restricts the whole query, and a single aggregate |
| `ROLLUP` and `CUBE` | Subtotals along a hierarchy, and for every combination |
| Average and median | The sum divided by the count, and the middle value |
| `percentile_cont` and `percentile_disc` | A calculated value, and one that occurs in the data |
| `max` and `greatest` | Across rows, and across columns |

## Check yourself

1. What do `count` and `sum` return when no rows match?
2. Why should you group by a key and not by a name?
3. How do you find customers who bought both of two books?
4. Why can joining items and payments double a total?
5. How do you tell a subtotal from a missing value in a `ROLLUP`?
6. Why is the average of ten p95 values meaningless?

[Back to course contents](../README.md) | Previous: [Module 5, Functions and Expressions](../05-functions-and-expressions/README.md) | Next: [Module 7, Joins](../07-joins/README.md)
