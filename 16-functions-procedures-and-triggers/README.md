# Module 16: Functions, Procedures and Triggers

PostgreSQL can do more than store and query. It can run your own code, close to the data. This module shows how to write such code, and, just as important, when to leave it alone.

**Before you start:** complete [Module 12](../12-modifying-data/README.md) on changing data and [Module 15](../15-views/README.md) on views. Experience with any programming language is enough for PL/pgSQL.

## Topics

| # | Topic | What it covers |
|---|---|---|
| 1 | [SQL Functions](01-sql-functions.md) | Queries with parameters, volatility, cost, rights |
| 2 | [PL/pgSQL Fundamentals](02-plpgsql-fundamentals.md) | Variables, conditions, loops, errors, dynamic SQL |
| 3 | [Stored Procedures](03-stored-procedures.md) | Complete operations, `COMMIT` in portions, dependable jobs |
| 4 | [Triggers](04-triggers.md) | Automatic reactions, audit logs, cost and traps |
| 5 | [Where to Put Business Logic](05-where-to-put-business-logic.md) | Constraint, statement, function, trigger or application |

## Which one do I need?

| Requirement | Solution |
|---|---|
| A reusable calculation or query with parameters | SQL function |
| A query without parameters | [View](../15-views/01-creating-and-using-views.md) |
| Conditions, error handling or dynamic SQL | PL/pgSQL function |
| Try something out once | `DO` block |
| A long job with intermediate commits | Procedure |
| Something must happen at every change, whoever makes it | Trigger |
| A rule for the values of a row | [Constraint](../11-tables-and-constraints/README.md) |

## Checklist for a function

1. Would a single SQL statement, a view or a constraint be enough?
2. Is it marked as `IMMUTABLE`, `STABLE` or `VOLATILE`, and is that true?
3. Do parameters and variables have prefixes, so that they cannot be confused with columns?
4. Is `INTO STRICT` used where exactly one row is expected?
5. Are only specific errors caught?
6. Does dynamic SQL use `%I` and `USING`?
7. For `SECURITY DEFINER`: is `search_path` fixed, and the right to execute revoked from `PUBLIC`?
8. Is the definition in the repository, with tests?

## Terms that are easy to confuse

| Terms | The difference |
|---|---|
| Function and procedure | Returns a value within a query, and carries out an operation, with `COMMIT` if necessary |
| SQL function and PL/pgSQL function | Can be merged with the query, and runs step by step |
| `BEGIN` in SQL and in PL/pgSQL | Starts a transaction, and only a block |
| `STABLE` and `IMMUTABLE` | Same result within a statement, and for ever |
| `BEFORE` and `AFTER` | Can change the row, and reacts to the result |
| Row trigger and statement trigger | Once per row, and once per statement |
| `SECURITY DEFINER` and `SECURITY INVOKER` | Rights of the owner, and of the caller |

## Check yourself

1. Why can a function without `STABLE` prevent the use of an index?
2. What happens to earlier changes in a block whose error is caught?
3. In which situations is `COMMIT` in a procedure not allowed?
4. What does `RETURN NULL` do in a `BEFORE` row trigger?
5. Why can an application not guarantee uniqueness on its own?
6. When is a statement trigger better than a row trigger?

[Back to course contents](../README.md) | Previous: [Module 15, Views](../15-views/README.md) | Next: [Module 17, JSON and Text Search](../17-json-and-text-search/README.md)
