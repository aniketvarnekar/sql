# Module 9: Window Functions

Window functions calculate over a group of rows without combining them. They answer questions about position, change and development over time: who is first, what came before, how much so far. Queries that would otherwise need several self joins or subqueries often become short and fast.

**Before you start:** complete [Module 6](../06-aggregation/README.md) and the chapter on [common table expressions](../08-subqueries-ctes-and-set-operations/05-common-table-expressions.md). Window functions and CTEs are nearly always used together.

## Topics

| # | Topic | What it covers |
|---|---|---|
| 1 | [OVER and PARTITION BY](01-over-and-partition-by.md) | Detail and summary in one row, when windows are calculated |
| 2 | [Ranking Functions](02-ranking-functions.md) | `row_number`, `rank`, `dense_rank`, `ntile`, the first few of each group |
| 3 | [LAG, LEAD and Value Functions](03-lag-lead-and-value-functions.md) | Comparing neighbouring rows, first and last values, filling gaps |
| 4 | [Window Frames](04-window-frames.md) | `ROWS`, `RANGE` and `GROUPS`, and the surprising default |
| 5 | [Running Totals and Moving Averages](05-running-totals-and-moving-averages.md) | Balances, periods to date, smoothing, running shares |
| 6 | [Distribution Functions](06-distribution-functions.md) | Relative position, segments, medians, outliers |

## Which function do I need?

| I want | Use |
|---|---|
| A group's total or average next to each row | `sum(x) OVER (PARTITION BY g)` |
| Each row's share of the total | `1.0 * x / sum(x) OVER ()` |
| Exactly one row, or *n* rows, per group | `row_number()` and a filter outside |
| Places in a competition | `rank()` |
| The *n*-th highest value | `dense_rank()` |
| The change from the previous row | `x - lag(x) OVER (ORDER BY t)` |
| A running total | `sum(x) OVER (ORDER BY t, id ROWS UNBOUNDED PRECEDING)` |
| A seven-day average | `avg(x) OVER (ORDER BY day ROWS 6 PRECEDING)`, with one row for every day |
| The top 10% | `cume_dist()` or `ntile(10)` |

## A checklist for every window

1. **Partition.** Should the calculation start again for each customer, month or category?
2. **Order.** Is it unique? If not, add the primary key.
3. **Frame.** Have you written it out, wherever an aggregate has an `ORDER BY`?
4. **Rows.** Does `WHERE` remove rows that the calculation needs? Are any days missing?

## Terms that are easy to confuse

| Terms | The difference |
|---|---|
| `GROUP BY` and `PARTITION BY` | One row per group, and all rows kept |
| Partition and frame | The group a row belongs to, and the part of it that counts for this row |
| `rank` and `dense_rank` | With gaps after ties, and without |
| `ROWS` and `RANGE` | Counts rows, and looks at values |
| `ORDER BY` in `OVER` and at the end | Order of the calculation, and order of the result |
| `percent_rank` and share of the total | Position, and amount |

## Check yourself

1. Why does a window function not work in `WHERE`, and what do you do instead?
2. Which ranking function returns exactly one row per group?
3. What is the default frame when a window has an `ORDER BY`?
4. Why does `last_value` often return the current row?
5. Why should a moving average load more days than it shows?
6. How do you find customers who are among the top 10% by spending?

[Back to course contents](../README.md) | Previous: [Module 8, Subqueries, CTEs and Set Operations](../08-subqueries-ctes-and-set-operations/README.md) | Next: [Module 10, Query Patterns](../10-query-patterns/README.md)
