# Module 13: Data Modelling

A slow query can be repaired in an afternoon. A wrong data model stays with a system for years. This module shows how to get from a description in ordinary language to tables that do not contradict themselves, when you may break the rules, and which patterns have proved useful for trees, history and reports.

**Before you start:** complete [Module 11](../11-tables-and-constraints/README.md). You should also know [joins](../07-joins/README.md) and [recursive queries](../08-subqueries-ctes-and-set-operations/06-recursive-ctes.md), which chapters 6 and 8 use.

## Topics

| # | Topic | What it covers |
|---|---|---|
| 1 | [Entity-Relationship Modelling](01-entity-relationship-modelling.md) | From requirements to a diagram, and from the diagram to tables |
| 2 | [Functional Dependencies](02-functional-dependencies.md) | What determines what, finding keys, splitting without loss |
| 3 | [First to Third Normal Form](03-first-to-third-normal-form.md) | Anomalies, and how to remove them step by step |
| 4 | [BCNF and Higher Normal Forms](04-bcnf-and-higher-normal-forms.md) | Remaining redundancy, independent facts, how far to go |
| 5 | [Denormalisation](05-denormalisation.md) | Storing what could be calculated, and keeping it correct |
| 6 | [Hierarchies and Polymorphic Relationships](06-hierarchies-and-polymorphic-relationships.md) | Trees, references to several tables, subtypes, flexible attributes |
| 7 | [History, Auditing and Soft Deletes](07-history-auditing-and-soft-deletes.md) | Periods of validity, changes, deleting |
| 8 | [Star Schemas and Analytics](08-star-schemas-and-analytics.md) | Facts, dimensions, grain, changing dimensions |

## A design in eight steps

1. Collect the requirements, and the questions the system must answer.
2. Find entities, attributes and relationships.
3. Ask "at most?" and "at least?" for each relationship, in both directions.
4. Draw the diagram, and discuss it with the people who know the subject.
5. Write down the functional dependencies, and check for BCNF.
6. Decide what must be remembered: prices, addresses, changes, deletions.
7. Create the tables with keys and constraints, using the [checklist of Module 11](../11-tables-and-constraints/README.md#checklist-for-a-new-table).
8. Test the design with the questions from step 1. Denormalise only what is measurably too slow.

## Warning signs

| You see | Consider |
|---|---|
| `phone1`, `phone2`, `phone3` | A table with one row per number |
| Values separated by commas | A junction table |
| The same name or address in many rows | A table of its own |
| `target_type` and `target_id` | A foreign key for each target |
| `attribute` and `value` | Columns, or `jsonb` |
| Tables called `sales_2024`, `sales_2025` | One table, partitioned if necessary |
| A total that does not agree with its items | A generated column, or a check against the source |

## Terms that are easy to confuse

| Terms | The difference |
|---|---|
| Partial and transitive dependency | On part of a key, and through another non-key column |
| Third normal form and BCNF | One exception for parts of keys, and no exception |
| Redundant copy and snapshot | Must follow its source, and must not |
| Valid time and recorded time | When it was true, and when it was stored |
| Soft delete and archive | Marked in the same table, and moved to another |
| Fact and dimension | What happened, and what describes it |
| Star and snowflake schema | Dimensions in one table each, and split further |

## Check yourself

1. Where do you store the date on which a customer registered for an event?
2. Can you prove a functional dependency by looking at the data?
3. Which three anomalies does redundancy cause?
4. Why is `unit_price` in the order items not redundant?
5. What do you need to do for each denormalised value?
6. Why should `target_type` and `target_id` be avoided?
7. What does one row of your fact table stand for?

[Back to course contents](../README.md) | Previous: [Module 12, Modifying Data](../12-modifying-data/README.md) | Next: [Module 14, Schema Migrations](../14-schema-migrations/README.md)
