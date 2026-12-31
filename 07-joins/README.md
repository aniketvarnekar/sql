# Module 7: Joins

Data about one thing is usually spread over several tables, and a join brings it together. The syntax fits on an index card. This module spends its time on what matters in practice: knowing which rows a join keeps, which it repeats, and which it drops without telling you.

**Before you start:** complete [Module 6](../06-aggregation/README.md). Keep the [database description](../database/README.md) at hand, since its diagrams show how the tables are connected.

## Topics

| # | Topic | What it covers |
|---|---|---|
| 1 | [Inner Joins](01-inner-joins.md) | Matching rows, `ON` and `USING`, several columns, periods |
| 2 | [Outer Joins](02-outer-joins.md) | Keeping rows without a partner, `ON` or `WHERE`, comparing lists |
| 3 | [Self and Cross Joins](03-self-and-cross-joins.md) | Hierarchies, pairs, combinations, complete grids |
| 4 | [Multi-Table Joins](04-multi-table-joins.md) | Finding the path, many-to-many, mixing join types |
| 5 | [Semi and Anti Joins](05-semi-and-anti-joins.md) | "Has" and "has not", without duplicates |
| 6 | [Lateral Joins](06-lateral-joins.md) | A subquery for each row, the latest *n* of each |
| 7 | [Join Pitfalls and Row Multiplication](07-join-pitfalls-and-row-multiplication.md) | Totals that are too high or too low, and how to check |

Do not skip chapter 7. It covers the mistakes that reach production.

## Which join do I need?

| I want | Use |
|---|---|
| Rows from both tables that belong together | `JOIN` |
| All rows of A, with those of B if there are any | `A LEFT JOIN B` |
| Rows of A that have at least one B | `WHERE EXISTS (...)` |
| Rows of A that have no B | `WHERE NOT EXISTS (...)` |
| Differences between two lists | `FULL JOIN` |
| Every combination of A and B | `CROSS JOIN` |
| The latest or best few of B for each A | `LEFT JOIN LATERAL (... LIMIT n) ON true` |
| Totals from B and C for each A | Aggregate B and C in subqueries, then `LEFT JOIN` |

## Terms that are easy to confuse

| Terms | The difference |
|---|---|
| Inner and left join | Drops rows without a partner, and keeps those of the first table |
| `ON` and `WHERE` in a left join | Decides what matches, and decides what stays |
| `USING` and `NATURAL JOIN` | You name the columns, and the database guesses them |
| Semi join and join | Tests for a match, and returns every match |
| `CROSS JOIN LATERAL` and `LEFT JOIN LATERAL` | Drops, and keeps, rows for which the subquery returns nothing |
| Correlated subquery and lateral join | One value per row, and any number of columns and rows |

## Check yourself

1. Why can an inner join return more rows than either table has?
2. What happens when you filter the right table of a left join in `WHERE`?
3. How do you list each pair of rows only once in a self join?
4. Why is `NOT EXISTS` better than `NOT IN`?
5. Why does `LEFT JOIN LATERAL` need `ON true`?
6. An order has three items and two payments. How many rows does joining both produce, and what happens to the totals?

[Back to course contents](../README.md) | Previous: [Module 6, Aggregation](../06-aggregation/README.md) | Next: [Module 8, Subqueries, CTEs and Set Operations](../08-subqueries-ctes-and-set-operations/README.md)
