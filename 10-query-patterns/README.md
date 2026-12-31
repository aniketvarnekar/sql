# Module 10: Query Patterns

This module contains no new keywords. It shows how the tools of Modules 4 to 9 work together on problems that come up again and again, in applications, reports and interviews. If you recognise the pattern behind a question, most of the query is already written.

**Before you start:** complete [Module 9](../09-window-functions/README.md). Chapter 6 also builds on [recursive CTEs](../08-subqueries-ctes-and-set-operations/06-recursive-ctes.md).

## Topics

| # | Topic | What it covers |
|---|---|---|
| 1 | [Top N per Group](01-top-n-per-group.md) | Four solutions compared, with measurements |
| 2 | [Finding and Removing Duplicates](02-finding-and-removing-duplicates.md) | Comparison keys, choosing a survivor, merging, prevention |
| 3 | [Gaps and Islands](03-gaps-and-islands.md) | Missing numbers, streaks, sessions, overlapping periods |
| 4 | [Pivoting and Unpivoting](04-pivoting-and-unpivoting.md) | Rows to columns and back, unknown columns |
| 5 | [Cohorts and Funnels](05-cohorts-and-funnels.md) | Retention, conversion, and the definitions behind them |
| 6 | [Traversing Hierarchies and Graphs](06-traversing-hierarchies-and-graphs.md) | Totals in trees, lists of parts, routes, dependencies |

## Recognising the pattern

| The question contains | Pattern |
|---|---|
| "the latest", "the top three", "for each" | [Top N per group](01-top-n-per-group.md) |
| "twice", "the same customer again", "clean up" | [Duplicates](02-finding-and-removing-duplicates.md) |
| "in a row", "missing", "how long was it", "sessions", "overlapping" | [Gaps and islands](03-gaps-and-islands.md) |
| "a column for each month", "side by side" | [Pivoting](04-pivoting-and-unpivoting.md) |
| "come back", "still active after", "drop off", "conversion" | [Cohorts and funnels](05-cohorts-and-funnels.md) |
| "everything below", "reports to", "consists of", "depends on", "route" | [Hierarchies and graphs](06-traversing-hierarchies-and-graphs.md) |

## How to work on a larger query

1. Write down what **one row of the result** stands for.
2. Settle the definitions: which status counts, what happens with ties, `NULL` and empty groups.
3. Build it step by step in CTEs, and look at each step.
4. Test it on a few made-up rows, including the awkward cases.
5. Compare the total with a simple query.

## Terms that are easy to confuse

| Terms | The difference |
|---|---|
| Duplicate rows in a table and in a result | Wrong data, and usually a join that matches several rows |
| Gap and island | A stretch without values, and an unbroken stretch with them |
| Long and wide form | One row per value, and one column per value |
| Retention and conversion | Coming back over time, and moving on to the next step |
| Tree and graph | One path to each node, and possibly many |

## Check yourself

1. When is a lateral join the best way to find the latest row per group, and when is it not?
2. Why must `row_number()` and not `rank()` be used to delete duplicates?
3. What are the three steps of the general method for islands?
4. Why can a query not return a number of columns that depends on the data?
5. Why should some cells of a retention table stay empty?
6. Why does a list of parts need `UNION ALL`, while a search for reachable nodes can use `UNION`?

This completes the part of the course about querying. The next modules are about designing and changing databases.

[Back to course contents](../README.md) | Previous: [Module 9, Window Functions](../09-window-functions/README.md) | Next: [Module 11, Tables and Constraints](../11-tables-and-constraints/README.md)
