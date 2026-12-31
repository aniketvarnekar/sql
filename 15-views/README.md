# Module 15: Views

This module begins the part of the course on logic inside the database. Views give a query a name. They come in two kinds that have little in common except the name: the ordinary view stores a definition, and the materialised view stores a result.

**Before you start:** complete [Module 7](../07-joins/README.md) on joins and [Module 14](../14-schema-migrations/README.md) on migrations. The sections on speed use simple execution plans, which [Module 20](../20-query-planner/02-reading-explain-analyze.md) explains fully.

## Topics

| # | Topic | What it covers |
|---|---|---|
| 1 | [Creating and Using Views](01-creating-and-using-views.md) | How views work, changes and dependencies, rights, speed |
| 2 | [Updatable Views](02-updatable-views.md) | Writing through a view, `WITH CHECK OPTION`, `INSTEAD OF` triggers |
| 3 | [Materialised Views](03-materialised-views.md) | Stored results, refreshing, summary tables |

## Which one do I need?

| Requirement | Solution |
|---|---|
| Several queries use the same calculation | View |
| Old programs need the previous structure for a while | Updatable view |
| A role may see only part of a table | View with the owner's rights, or row-level security ([Module 24](../24-security/03-row-level-security.md)) |
| An expensive result is read often and may be slightly old | Materialised view |
| As before, but recalculating everything takes too long | Summary table |
| An expensive result must always be current | Maintain it with each change ([Module 13](../13-data-modelling/05-denormalisation.md)) |
| The same query with different parameters | Function ([Module 16](../16-functions-procedures-and-triggers/01-sql-functions.md#functions-that-return-a-table)) |
| Needed only once | [CTE](../08-subqueries-ctes-and-set-operations/05-common-table-expressions.md) in the query |

## Checklist for a view

1. Are all columns listed, without `SELECT *`?
2. Is there no `ORDER BY` in it?
3. Does it join only tables that most users of the view need?
4. Do the rights of the owner or those of the caller apply, and is that intended?
5. If it is writable and has a `WHERE`: does it have `WITH CHECK OPTION`?
6. If it is materialised: who refreshes it, who notices if this fails, and can users see how old it is?

## Terms that are easy to confuse

| Terms | The difference |
|---|---|
| View and materialised view | Stores the query, and stores the result |
| View and temporary table | Always current, and a copy at one moment |
| `REFRESH` and `REFRESH CONCURRENTLY` | Blocks readers, and does not |
| `LOCAL` and `CASCADED` | Checks only this view, and also those below it |
| `security_invoker` and `security_barrier` | Whose rights apply, and in which order filters run |
| Materialised view and summary table | Always recalculated completely, and in parts |

## Check yourself

1. Why does a new column not appear in a view with `SELECT *`?
2. Why can a filter not move into a view with `rank()`?
3. Which views can be written to without a trigger?
4. How can a row disappear when it is changed through a view?
5. What does `CONCURRENTLY` need, and why?
6. Why does a column `now() AS refreshed_at` in a materialised view defeat the purpose of `CONCURRENTLY`?

[Back to course contents](../README.md) | Previous: [Module 14, Schema Migrations](../14-schema-migrations/README.md) | Next: [Module 16, Functions, Procedures and Triggers](../16-functions-procedures-and-triggers/README.md)
