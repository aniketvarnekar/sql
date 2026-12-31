# Module 2: The Relational Model

SQL is built on a model of data that is more than fifty years old and still explains most of its behaviour. This module covers that model and the two places where practice differs most from theory: schemas, which organise tables, and `NULL`, which represents missing data.

**Before you start:** complete [Module 1](../01-introduction/README.md), and have the sample database running. Some examples use grouping and joins before they are taught in [Modules 6](../06-aggregation/README.md) and [7](../07-joins/README.md). Follow what they show, and do not worry about the syntax yet.

## Topics

| # | Topic | What it covers |
|---|---|---|
| 1 | [Relations, Tuples and Keys](01-relations-tuples-and-keys.md) | The vocabulary of the model, kinds of key, foreign keys, relationships |
| 2 | [Schemas and the Search Path](02-schemas-and-search-path.md) | Namespaces, how names are looked up, multi-tenant designs |
| 3 | [NULL and Three-Valued Logic](03-null-and-three-valued-logic.md) | Unknown values, truth tables, the `NOT IN` and `count` traps |
| 4 | [Relational Algebra](04-relational-algebra.md) | The operators behind every query, how planners rewrite queries, division |

If you are short of time, do not skip topic 3. It prevents more mistakes in practice than the rest of the module combined.

## Terms that are easy to confuse

| Terms | The difference |
|---|---|
| Relation and relationship | A relation is one table. A relationship connects two |
| Candidate key and primary key | A table can have several candidate keys. The primary key is the one you choose |
| Primary key and `UNIQUE` | Both prevent duplicates. Only a unique column may contain `NULL` |
| Natural and surrogate key | A natural key means something in the real world. A surrogate is generated |
| Selection and `SELECT` | Selection filters rows, which is `WHERE`. `SELECT` lists columns, which is projection |
| `= NULL` and `IS NULL` | The first is never true. The second tests for a missing value |
| `<>` and `IS DISTINCT FROM` | Only the second gives a definite answer when a value is missing |
| `NULL` and `''` | No value, and a value that is empty text |

## Check yourself

1. Why can the data in a table never prove that a column is a key?
2. Where does the foreign key go in a one-to-many relationship, and why there?
3. The same query returns different results on two connections to the same database. Name two possible causes from this module.
4. Why does `WHERE id NOT IN (SELECT ...)` sometimes return nothing at all?
5. In a `CHECK` constraint, what happens when the condition is unknown?
6. Why may the planner move a filter inside an inner join, but not always inside an outer join?

[Back to course contents](../README.md) | Previous: [Module 1, Introduction](../01-introduction/README.md) | Next: [Module 3, Data Types](../03-data-types/README.md)
