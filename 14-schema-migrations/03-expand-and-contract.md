# Expand and Contract

Previous: [DDL Locks and Safe Changes](02-ddl-locks-and-safe-changes.md) | [Module 14 contents](README.md) | Next: [Backfilling Large Tables](04-backfilling-large-tables.md)

Renaming a column takes a millisecond. It also breaks every running program that still uses the old name. No lock helps here, as the problem is not the database but the moment of transition: code and schema can never change at exactly the same instant. The pattern **expand and contract** divides a breaking change into steps, each of which is harmless.

**You will learn to:**

- recognise which changes break running code
- rename, split or convert a column without interruption
- keep two columns in step during the transition
- remove old columns safely

## Two versions at once

During a deployment, the new version is started while the old one is still running. For seconds or for days, both work with the same database:

```mermaid
flowchart LR
    U["Users"] --> A["Version 1<br/>uses name"]
    U --> B["Version 2<br/>uses full_name"]
    A --> D[("One database")]
    B --> D
```

So the schema must suit **both** versions. This also gives you the way back: if version 2 has a fault, version 1 can take over again, provided that the schema still suits it.

| Change | Old code after the change | New code before the change |
|---|---|---|
| Add an optional column | Works | Breaks if it uses it |
| Add a required column without a default | **Breaks** when inserting | |
| Add a table | Works | Breaks if it uses it |
| Rename or drop a column | **Breaks** | |
| Change the type | Usually **breaks** | |
| Make a constraint stricter | **Breaks**, if it writes such values | |

Two rules follow:

1. **Additions go before the code.** First the column, then the version that uses it.
2. **Removals go after the code.** First the version that no longer needs it, then the drop.

A rename is both at once, and is therefore divided.

## The pattern

![Five steps from adding the new column to dropping the old one.](images/expand-and-contract.svg)

*Figure 1. Each step is harmless on its own, and all but the last can be reversed.*

**1. Expand.** Add the new structure. Nobody uses it yet.

**2. Write both.** A new version of the code writes to both columns, and still reads the old one. From now on, no *new* rows are missing a value.

**3. Backfill.** Fill in the old rows, in batches. Wait until no instance of the old version is running. Otherwise it could create further rows without the new value.

**4. Read new.** The next version reads the new column. It still writes both, so that a return to the previous version remains possible.

**5. Contract.** Once everything has been stable for some time, stop writing the old column, and then drop it.

That is several deployments for one rename. For a small internal application, a maintenance window of one minute is the more sensible solution. The effort is worthwhile if many users depend on the system, or if a mistake would be expensive.

## Writing both columns

The application can do it. But then every program that writes to the table must be changed at the same time. A **trigger** does it for all of them:

```sql
BEGIN;
CREATE TEMP TABLE people (person_id int PRIMARY KEY, name text);
INSERT INTO people VALUES (1, 'Asha Rao'), (2, 'Ben Carter');

ALTER TABLE people ADD COLUMN full_name text;

CREATE FUNCTION pg_temp.sync_person_name() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        NEW.full_name := coalesce(NEW.full_name, NEW.name);
        NEW.name := coalesce(NEW.name, NEW.full_name);
    ELSIF NEW.full_name IS DISTINCT FROM OLD.full_name THEN
        NEW.name := NEW.full_name;
    ELSIF NEW.name IS DISTINCT FROM OLD.name THEN
        NEW.full_name := NEW.name;
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER sync_person_name BEFORE INSERT OR UPDATE ON people
FOR EACH ROW EXECUTE FUNCTION pg_temp.sync_person_name();

INSERT INTO people (person_id, name) VALUES (3, 'written by old code');
INSERT INTO people (person_id, full_name) VALUES (4, 'written by new code');
UPDATE people SET name = 'Asha R. (old code)' WHERE person_id = 1;

SELECT * FROM people ORDER BY person_id;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 2
ALTER TABLE
CREATE FUNCTION
CREATE TRIGGER
INSERT 0 1
INSERT 0 1
UPDATE 1
 person_id |        name         |      full_name
-----------+---------------------+---------------------
         1 | Asha R. (old code)  | Asha R. (old code)
         2 | Ben Carter          |
         3 | written by old code | written by old code
         4 | written by new code | written by new code
(4 rows)

ROLLBACK
```

It works in both directions, whichever version is writing. Only row 2 is still missing the new value, because it has not been touched since the change. That is the task of the backfill:

```text
UPDATE people SET full_name = name WHERE full_name IS NULL;
```

[Module 16](../16-functions-procedures-and-triggers/04-triggers.md) explains triggers in detail. When the transition is over, the trigger must be removed. Write this step into the plan from the beginning, as forgotten transitional triggers are a frequent annoyance.

Before you switch reading to the new column, prove that both agree:

```sql
WITH people (person_id, name, full_name) AS (
    VALUES (1, 'Asha Rao', 'Asha Rao'), (2, 'Ben Carter', NULL), (3, 'Chloe Martin', 'Chloe M.')
)
SELECT count(*) FILTER (WHERE full_name IS NULL) AS missing,
       count(*) FILTER (WHERE full_name <> name) AS different
FROM people;
```

```text
 missing | different
---------+-----------
       1 |         1
(1 row)
```

Only when both numbers are 0 is it time for step 4.

## From integer to bigint

This is the most frequent emergency of this kind: the ids of a table are approaching 2.1 billion, the limit of `integer`. `ALTER COLUMN id TYPE bigint` would rewrite the table and block everything for hours. With expand and contract:

1. Add a column `id_new bigint`.
2. A trigger copies `id` to `id_new` for each new or changed row.
3. Fill in the old rows in batches.
4. Create a unique index on `id_new`, with `CONCURRENTLY`. Add `NOT NULL` in two steps.
5. In one short transaction: drop the trigger, the foreign keys that refer to the table, and the old primary key. Rename the columns, create the new primary key with `USING INDEX`, transfer the sequence, and add the foreign keys again with `NOT VALID`. Validate them afterwards.
6. Convert the referencing columns in the other tables in the same way. This must be finished before new ids exceed the old limit.

The plan needs weeks of preparation, which is why [Module 11](../11-tables-and-constraints/02-primary-keys-and-key-choice.md) recommends `bigint` from the start.

## Renaming a table

For a table, there is a shorter way: a **view** with the old name. Simple views can be written to ([Module 15](../15-views/02-updatable-views.md)), so the old code notices nothing:

```sql
BEGIN;
CREATE TEMP TABLE clients (client_id int PRIMARY KEY, name text);
INSERT INTO clients VALUES (1, 'Asha');

ALTER TABLE clients RENAME TO buyers;
CREATE TEMP VIEW clients AS SELECT client_id, name FROM buyers;

INSERT INTO clients VALUES (2, 'written by old code');
UPDATE clients SET name = 'Asha Rao' WHERE client_id = 1;
SELECT * FROM buyers ORDER BY client_id;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 1
ALTER TABLE
CREATE VIEW
INSERT 0 1
UPDATE 1
 client_id |        name
-----------+---------------------
         1 | Asha Rao
         2 | written by old code
(2 rows)

ROLLBACK
```

Renaming and creating the view happen in one transaction, so there is no moment without the name `clients`. When no program uses it any more, drop the view. The same trick works for a renamed column, if the table gets a new name as well and the view offers the old names of both.

## Splitting a column

`name` should become `first_name` and `last_name`. The steps are the same, but the conversion is a question of content. How do you split "Anna Maria da Silva"? In which direction can you synchronise? From two columns, one can be formed reliably, but not vice versa. Clarify such questions before you begin. If the conversion loses information, there is no way back after step 4.

## Dropping a column safely

Even a column that "nobody uses" is dangerous. ORMs often list all columns of a class in each query. If the column is dropped while such a version is running, *every* query on the table fails.

1. If the column is `NOT NULL` without a default, first remove that rule or add a default, as the new code no longer supplies a value. Then remove the column from the code, and deploy. Many ORMs have an option to ignore a column.
2. Make sure that it really is no longer used: search the code, reports, exports and other services.
3. Wait. A week costs nothing.
4. Drop it. PostgreSQL only marks the column as removed, so this is immediate.

If you are unsure, rename the column first, to `old_name_unused`. If something breaks, renaming it back takes a second. A dropped column can only be recovered from a backup.

## Stricter rules

A constraint is a breaking change too, if running code violates it. Therefore: first change the code so that it writes only valid values, then correct the old data, then add the constraint with `NOT VALID` and `VALIDATE`. A constraint should be the last step, and not the way to discover which programs are wrong.

## Planning

Write the plan down before the first step:

| Step | Kind | Way back | Condition for the next step |
|---|---|---|---|
| Add `full_name` and trigger | Migration | Drop both | Column exists everywhere |
| Backfill | Job | Not needed | No row differs |
| Read `full_name` | Deployment | Previous version | One week without errors |
| Write only `full_name` | Deployment | Previous version, thanks to the trigger | No access to `name` |
| Drop trigger and `name` | Migration | None | |

Make a ticket for the last step at once. Otherwise the database fills up with half-finished transitions, and in two years nobody knows which of the columns is right.

## Differences in other databases

The pattern is independent of the system. For MySQL, tools such as gh-ost perform similar steps at the level of whole tables. For PostgreSQL, tools such as pgroll and Reshape automate expand and contract with views and triggers.

## Common mistakes

- **Renaming directly**, because it is so fast.
- **Deploying code before the migration** that it needs.
- **Backfilling before all writers fill the new column**, so that gaps remain.
- **Switching over without comparing.**
- **Never finishing the last step.**
- **Doing all this for a system** that nobody would miss for a minute.

## Interview questions

<details>
<summary><strong>1. How do you rename a column without downtime?</strong></summary>

Not directly, but with expand and contract: add the new column, write to both (in the code or with a trigger), fill in old rows in batches, compare, read from the new column, stop writing the old one, and finally drop it. At every point, the schema is compatible with both running versions.

</details>

<details>
<summary><strong>2. In which order do you deploy code and schema changes?</strong></summary>

Additions before the code that uses them, and removals after the code that no longer needs them. In this way, old and new versions can run at the same time, and the code can be rolled back without changing the database.

</details>

<details>
<summary><strong>3. How would you change an <code>integer</code> primary key to <code>bigint</code> in a table with a billion rows?</strong></summary>

With a new `bigint` column, a trigger for new and changed rows, a backfill in batches, a unique index built concurrently, and a short transaction that exchanges the columns and the primary key. Referencing tables need the same treatment. A direct change of type would rewrite the table under an exclusive lock.

</details>

<details>
<summary><strong>4. Why can dropping an unused column cause errors?</strong></summary>

A running version of the application may still list it in its queries, for example because an ORM selects all mapped columns. Prepared statements and views can also refer to it. First remove it from the code, deploy, wait, and only then drop it.

</details>

## Exercises

**1.** Which of these changes can be made before deploying the new code, without breaking the old code? (a) New table, (b) new required column without a default, (c) `price` from `numeric(8,2)` to `numeric(10,2)`, (d) new `CHECK (stock >= 0)`, (e) dropping an index.

<details>
<summary>Show answer</summary>

- (a) Yes.
- (b) No. The old code does not supply a value, and its inserts fail. With a default, yes.
- (c) Yes. All old values are still valid, and the table is not rewritten.
- (d) Only if the old code never writes negative values.
- (e) It breaks nothing, but queries can become slow. First check whether the index is used ([Module 19](../19-indexes/08-index-maintenance.md#unused-indexes)).

</details>

**2.** Orders have a column `status text`. It should be replaced by `status_id`, which refers to a table `order_statuses`. Write down the steps.

<details>
<summary>Show answer</summary>

1. Create and fill `order_statuses`. Add `orders.status_id` as an empty column with a foreign key.
2. Create a trigger that derives `status_id` from `status`, and vice versa.
3. Fill old rows in batches. Compare.
4. `NOT NULL` for `status_id` in two steps.
5. Deploy the version that reads and writes `status_id`.
6. After a while, drop the trigger and `status`.

Also ask whether the benefit justifies all this. The existing check constraint may be good enough.

</details>

**3.** Test with the trigger from this chapter what happens if new code changes `full_name` for a person whose row has not been backfilled yet.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE TEMP TABLE people (person_id int PRIMARY KEY, name text, full_name text);
INSERT INTO people (person_id, name) VALUES (2, 'Ben Carter');
CREATE FUNCTION pg_temp.sync_person_name() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.full_name IS DISTINCT FROM OLD.full_name THEN
        NEW.name := NEW.full_name;
    ELSIF NEW.name IS DISTINCT FROM OLD.name THEN
        NEW.full_name := NEW.name;
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER sync_person_name BEFORE UPDATE ON people
FOR EACH ROW EXECUTE FUNCTION pg_temp.sync_person_name();
UPDATE people SET full_name = 'Benjamin Carter' WHERE person_id = 2;
UPDATE people SET full_name = name WHERE full_name IS NULL;
SELECT * FROM people;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 1
CREATE FUNCTION
CREATE TRIGGER
UPDATE 1
UPDATE 0
 person_id |      name       |    full_name
-----------+-----------------+-----------------
         2 | Benjamin Carter | Benjamin Carter
(1 row)

ROLLBACK
```

Both columns receive the new value. The later backfill leaves the row alone, because of its condition `full_name IS NULL`. Without that condition, a backfill could overwrite newer values.

</details>

## Summary

- During a deployment, two versions use one schema. It must suit both.
- Add before the code, and remove after the code.
- Expand, write both, backfill, read new, contract.
- A trigger or a view bridges the transition.
- Plan the removal of the old structure from the beginning.

---

Previous: [DDL Locks and Safe Changes](02-ddl-locks-and-safe-changes.md) | [Module 14 contents](README.md) | Next: [Backfilling Large Tables](04-backfilling-large-tables.md)
