# Versioned Migrations

Previous: [Star Schemas and Analytics](../13-data-modelling/08-star-schemas-and-analytics.md) | [Module 14 contents](README.md) | Next: [DDL Locks and Safe Changes](02-ddl-locks-and-safe-changes.md)

The code of an application is in Git. Every change can be traced, reviewed and undone. What about the database? If someone adds a column by hand on the server, nobody else knows about it, and the next installation will be missing it. **Migrations** solve this. Every change to the schema is a file in the repository, and each database knows which files it has already received.

**You will learn to:**

- write migrations, and apply them with a small tool of your own
- understand what tools such as Flyway or Alembic do
- follow the rules that keep migrations dependable
- plan for errors and for the way back

## The principle

A migration is a numbered SQL file with one change:

```text
migrations/
    001_create_gift_cards.sql
    002_add_gift_card_code.sql
    003_add_expiry.sql
```

A table in each database records what has been applied. A tool compares the two and runs the missing files in order:

```mermaid
flowchart LR
    G["Repository<br/>001, 002, 003"] --> T["Migration tool"]
    T -->|"applies 003"| P["Production<br/>has 001, 002"]
    T -->|"applies 002, 003"| S["Test system<br/>has 001"]
    T -->|"applies all"| D["New developer<br/>empty database"]
```

The result is that all databases go through the same steps in the same order. A new developer has the right structure after one command, and tests run against exactly what production will be.

## A migration tool in under 30 lines

You will normally use an existing tool. But the principle is so simple that it is worth seeing in full:

```bash
#!/usr/bin/env bash
set -euo pipefail

psql -qX -v ON_ERROR_STOP=1 -c "
    SET client_min_messages = warning;
    CREATE TABLE IF NOT EXISTS schema_migrations (
        version    text PRIMARY KEY,
        applied_at timestamptz NOT NULL DEFAULT now()
    )"

for file in migrations/*.sql; do
    version=$(basename "$file" .sql)
    applied=$(psql -qXAt -c "SELECT 1 FROM schema_migrations WHERE version = '$version'")
    if [ -n "$applied" ]; then
        continue
    fi
    echo "applying $version"
    psql -qX -v ON_ERROR_STOP=1 --single-transaction \
        -f "$file" \
        -c "INSERT INTO schema_migrations (version) VALUES ('$version')"
done
echo "up to date"
```

Run twice, with two files, it prints this:

```text
$ ./migrate.sh
applying 001_create_gift_cards
applying 002_add_gift_card_code
up to date
$ ./migrate.sh
up to date
```

The key point is `--single-transaction`. The change and the entry in `schema_migrations` are committed **together**. Either both are there or neither is.

Now a third file with a mistake in its second line:

```text
ALTER TABLE gift_cards ADD COLUMN expires_on date;
ALTER TABLE gift_card ADD COLUMN note text;
```

```text
$ ./migrate.sh
applying 003_add_expiry
psql:migrations/003_add_expiry.sql:2: ERROR:  relation "gift_card" does not exist
```

Afterwards, the version table and the columns of `gift_cards` look like this:

```text
        version
------------------------
 001_create_gift_cards
 002_add_gift_card_code

        columns
-----------------------
 card_id, amount, code
```

The first statement had succeeded, but `expires_on` is not there. PostgreSQL has undone it. You correct the file and start again. In a database without transactional DDL, such as MySQL, the table would now be half changed, and somebody would have to clean up by hand.

## Transactional DDL

You can use this yourself, to try out a change on real data without risk:

```sql
BEGIN;
ALTER TABLE books ADD COLUMN isbn text;
ALTER TABLE books ADD CONSTRAINT books_isbn_key UNIQUE (isbn);
SELECT count(*) AS new_columns FROM information_schema.columns
WHERE table_name = 'books' AND column_name = 'isbn';
ROLLBACK;
SELECT count(*) AS new_columns FROM information_schema.columns
WHERE table_name = 'books' AND column_name = 'isbn';
```

```text
BEGIN
ALTER TABLE
ALTER TABLE
 new_columns
-------------
           1
(1 row)

ROLLBACK
 new_columns
-------------
           0
(1 row)
```

> [!WARNING]
> On a busy system, do not leave such a transaction open. It holds its locks until the end ([next chapter](02-ddl-locks-and-safe-changes.md)).

A few commands cannot run in a transaction. The most important is `CREATE INDEX CONCURRENTLY`:

```sql
BEGIN;
CREATE INDEX CONCURRENTLY books_year_idx ON books (published_year);
ROLLBACK;
```

```text
BEGIN
ERROR:  CREATE INDEX CONCURRENTLY cannot run inside a transaction block
ROLLBACK
```

Every tool has a way to run a single migration without a transaction. Put such a command in a file of its own, so that no other change can be left half done.

## Rules

**1. Never change a migration that has been applied.** Databases that already have it will not run it again. The result would be two different structures with the same version number. Correct mistakes with a new migration. Many tools store a checksum of each file and report later changes.

**2. One subject per file.** Small migrations are easier to review, hold locks for a shorter time, and fail in fewer ways.

**3. Do not use application code in migrations.** A migration that uses the current class `Customer` will break in a year, when the class has changed. Write SQL.

**4. Separate structure and mass data.** Adding a column takes milliseconds. Filling it for 50 million rows takes an hour. These are two different steps ([Backfilling Large Tables](04-backfilling-large-tables.md)).

**5. Test on a copy with realistic data.** A migration that is instantaneous with 100 rows may block production for minutes. Contradictory data, too, usually exists only in production.

**6. Nobody changes the schema by hand.** Withdraw the right to do so from ordinary users. If it is ever necessary in an emergency, add the same change as a migration immediately afterwards.

### Numbers or timestamps?

If two people work on different branches, both may create a file `004_...`. Many tools therefore use the time of creation, such as `20250801_1412_add_isbn.sql`. This avoids the collision, but not the real problem. Two migrations that do not know about each other may be applied in a different order in different places. Run all migrations in the automated tests after merging.

## Up and down

Many tools expect two parts for each migration: `up` applies the change, and `down` reverses it. During development, this is practical. In production, its value is limited:

- If a column was dropped, `down` can create it again, but not its contents.
- Data written since the change does not fit the old structure.

Most teams therefore always go **forward**: a mistake is corrected with the next migration. The real safeguard is that each change is compatible with the *previous version of the application*. Then the code can be rolled back without touching the database. The chapter [Expand and Contract](03-expand-and-contract.md) shows how.

## When do migrations run?

| Time | Advantage | Risk |
|---|---|---|
| A separate step before the deployment | Controlled, visible errors | One more step in the pipeline |
| When the application starts | Nothing to forget | Several instances start at the same moment, and slow migrations delay the start |

If several processes could start migrating at once, they need a lock. PostgreSQL has *advisory locks* for such purposes, which belong to no table ([Module 22](../22-transactions-and-concurrency/08-job-queues-and-advisory-locks.md#advisory-locks)). Flyway, golang-migrate and Rails take one on their own. Django and Alembic do not, and neither does the small script above:

```sql
SELECT pg_try_advisory_lock(4711) AS got_lock;
SELECT pg_advisory_unlock(4711) AS released;
```

```text
 got_lock
----------
 t
(1 row)

 released
----------
 t
(1 row)
```

As long as one session holds the lock with this number, a second one gets `false`, or waits with `pg_advisory_lock`.

The separate step is preferable for larger systems. It should use a database user of its own. The application itself does not need the right to change tables ([Module 24](../24-security/02-privileges-and-least-privilege.md#a-set-of-roles-for-an-application)).

## Common tools

| Tool | Language | Migrations in |
|---|---|---|
| Flyway | Java, or as a program | SQL |
| Liquibase | Java, or as a program | SQL, XML, YAML |
| golang-migrate, goose | Go, or as a program | SQL |
| Alembic | Python (SQLAlchemy) | Python, SQL |
| Django, Rails | Part of the framework | Python, Ruby |
| Prisma Migrate, Drizzle, Knex | TypeScript | SQL, TypeScript |
| Atlas | Any | Compares the actual with the desired structure |

Many can **generate** a migration by comparing the classes with the database. That saves typing, but you must read the result. A renamed column usually looks to the tool like "drop one, add another", and all of its data would be lost.

## An existing database

What if there is already a database without migrations? Save its structure as the first file, with `pg_dump --schema-only`, and mark this version as applied in production without running it. This is called a *baseline*. From then on, new databases start with the baseline.

From time to time, compare the structure of production with that of a newly created database, for example with `pg_dump --schema-only` and `diff`. Any difference is called *drift*, and shows that someone has worked around the process.

## Differences in other databases

- **MySQL** and **Oracle** commit each DDL statement immediately. A migration that fails half way must be repaired by hand, so use one statement per file.
- **SQL Server** and **SQLite** support DDL in transactions.

## Common mistakes

- **Editing an applied migration.**
- **Creating the schema from the classes in production** (`ddl-auto=update` in Hibernate, and similar settings). Nobody controls what happens.
- **Trusting generated migrations without reading them.**
- **Mixing schema changes with long updates.**
- **Relying on `down`** as an emergency plan.
- **No lock**, although several instances migrate at start.

## Interview questions

<details>
<summary><strong>1. How do you manage changes to a database schema in a team?</strong></summary>

With versioned migrations in the repository, which are reviewed like code and applied by a tool in a fixed order. A table in the database records the applied versions. The same files create development, test and production databases. Nobody changes the schema by hand.

</details>

<details>
<summary><strong>2. Why should an applied migration not be changed?</strong></summary>

Databases that have already run it will not run it again, whereas new ones receive the new content. The structures diverge although the version is the same. Corrections go into a new migration.

</details>

<details>
<summary><strong>3. What does transactional DDL mean, and why is it useful?</strong></summary>

Structural changes can be part of a transaction and be rolled back. If a migration fails in the middle, no half-finished state remains, and the entry in the version table is consistent with the structure. PostgreSQL supports this for nearly everything. Exceptions include `CREATE INDEX CONCURRENTLY`.

</details>

<details>
<summary><strong>4. How do you roll back a failed deployment with a schema change?</strong></summary>

Ideally by returning to the old code only, because the change was designed to be compatible with it. The schema stays as it is, and is corrected with a further migration if necessary. Down migrations cannot restore deleted data, and are therefore only of limited use in production.

</details>

## Exercises

**1.** The file `005_add_phone.sql` has been applied everywhere, but contains the wrong type (`integer` in place of `text`). What do you do?

<details>
<summary>Show answer</summary>

Create a new file, such as `006_phone_as_text.sql`, with `ALTER TABLE customers ALTER COLUMN phone TYPE text USING phone::text`. File 005 stays as it is. Leading zeros that were lost cannot be restored by either.

</details>

**2.** Write a migration in a transaction that adds a required column `language` with the default `'en'` to `customers`, and allows only `en`, `fr` and `de`. Check it, and roll it back.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
ALTER TABLE customers
    ADD COLUMN language text NOT NULL DEFAULT 'en'
    CONSTRAINT customers_language_check CHECK (language IN ('en', 'fr', 'de'));
SELECT language, count(*) FROM customers GROUP BY language;
ROLLBACK;
```

```text
BEGIN
ALTER TABLE
 language | count
----------+-------
 en       |    10
(1 row)

ROLLBACK
```

</details>

**3.** A tool generates this migration after `email` was renamed to `email_address` in the code: `ALTER TABLE users DROP COLUMN email; ALTER TABLE users ADD COLUMN email_address text;`. What is wrong, and what would be right?

<details>
<summary>Show answer</summary>

All email addresses would be deleted. `ALTER TABLE users RENAME COLUMN email TO email_address` keeps the data. But even that breaks every instance of the application that still uses the old name. [Chapter 3](03-expand-and-contract.md) shows the way without interruption.

</details>

## Summary

- Each change to the schema is a file in the repository, and each database records what it has received.
- The change and its version entry belong in the same transaction.
- Applied files are never edited. Mistakes are corrected with a new migration.
- Structure and mass data are separate steps.
- Read what a tool generates before you run it.

---

Previous: [Star Schemas and Analytics](../13-data-modelling/08-star-schemas-and-analytics.md) | [Module 14 contents](README.md) | Next: [DDL Locks and Safe Changes](02-ddl-locks-and-safe-changes.md)
