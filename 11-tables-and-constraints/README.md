# Module 11: Tables and Constraints

This module begins the part of the course about design. You will create tables and give them rules that the database enforces, whichever program writes to them. Code is rewritten every few years, but data often lives for decades. The rules you attach to it now decide whether it can still be trusted then.

**Before you start:** complete [Module 3](../03-data-types/README.md) on data types, and [Module 4](../04-query-fundamentals/README.md). Chapter 5 uses [range types](../03-data-types/07-range-types.md).

The examples change the structure of the database, but each of them runs in a transaction that ends with `ROLLBACK`. Your sample data stays as it is.

## Topics

| # | Topic | What it covers |
|---|---|---|
| 1 | [Creating, Altering and Dropping Tables](01-creating-altering-and-dropping-tables.md) | Definitions, defaults, names, schemas, changing and copying tables |
| 2 | [Primary Keys and Key Choice](02-primary-keys-and-key-choice.md) | Natural and surrogate keys, `bigint` and UUIDs, composite keys |
| 3 | [Foreign Keys and Referential Actions](03-foreign-keys-and-referential-actions.md) | References, what happens on deletion, missing indexes |
| 4 | [UNIQUE, CHECK and NOT NULL](04-unique-check-and-not-null.md) | Everyday rules, the role of `NULL`, rules for some rows |
| 5 | [Exclusion Constraints](05-exclusion-constraints.md) | Overlapping bookings, temporal keys |
| 6 | [Identity, Sequences and Generated Columns](06-identity-sequences-and-generated-columns.md) | Automatic numbers, gaps, calculated columns |

## Checklist for a new table

1. Does it have a primary key? Is the type large enough for the future?
2. If the key is a surrogate, which columns identify the real thing? Do they have a `UNIQUE` constraint?
3. Is every column `NOT NULL`, unless you can say what a missing value means?
4. Does every reference have a foreign key, with a deliberate choice for deletion, and an index?
5. Which values would be nonsense? Is there a `CHECK` against them?
6. May two rows overlap in time?
7. Is any column calculated from others? Should it be generated, or left out?
8. Do the names follow the rules of the project?

## Terms that are easy to confuse

| Terms | The difference |
|---|---|
| Primary key and unique constraint | One per table and never `NULL`, and any number, with `NULL` allowed |
| Natural and surrogate key | Has a meaning outside the database, and has none |
| `CASCADE` and `SET NULL` | Deletes the child rows, and keeps them without a reference |
| `NO ACTION` and `RESTRICT` | Both refuse the deletion, but only the check of `NO ACTION` can be deferred |
| Unique constraint and exclusion constraint | Compares for equality, and with any suitable operator |
| Default and generated column | A starting value, and a value that always follows the others |
| Virtual and stored | Calculated on reading, and on writing |

## Check yourself

1. What does `CREATE TABLE ... AS SELECT` copy, and what does it leave out?
2. Why are random UUIDs slower to insert than ordered ones?
3. Which index does PostgreSQL not create for you?
4. Does `CHECK (price > 0)` reject a missing price?
5. How do you allow only one active subscription per user?
6. Why can an identity column have gaps, and why is that not an error?

[Back to course contents](../README.md) | Previous: [Module 10, Query Patterns](../10-query-patterns/README.md) | Next: [Module 12, Modifying Data](../12-modifying-data/README.md)
