# Schemas and the Search Path

Previous: [Relations, Tuples and Keys](01-relations-tuples-and-keys.md) | [Module 2 contents](README.md) | Next: [NULL and Three-Valued Logic](03-null-and-three-valued-logic.md)

A database with twelve tables is easy to navigate. One with four hundred is not. Schemas divide a database into named areas, much as folders divide a disk. They are simple to use, but the way PostgreSQL decides *which* `books` you mean when you write `books` causes real confusion, and occasionally a security hole.

**You will learn to:**

- place schemas within the hierarchy of server, database and table
- create, use and remove schemas
- predict which table an unqualified name refers to
- decide when separate schemas are worth having

## Where schemas fit

```mermaid
flowchart TB
    S["Server (cluster)"] --> D1["Database: bookstore"]
    S --> D2["Database: postgres"]
    D1 --> SC1["Schema: public"]
    D1 --> SC2["Schema: reporting<br/>(created in this chapter)"]
    D1 --> SC3["Schema: pg_catalog"]
    SC1 --> T1["books"]
    SC1 --> T2["orders"]
    SC2 --> T3["monthly_sales"]
    SC3 --> T4["pg_class and other<br/>system tables"]
```

The boundaries at each level are of very different strength:

| Between | Can one query use both? |
|---|---|
| Two tables in a schema | Yes |
| Two schemas in a database | Yes, by naming the schema |
| Two databases on a server | No |

A connection belongs to one database. If you try to reach into another, PostgreSQL refuses:

```sql
SELECT * FROM shop.public.books;
```

```text
ERROR:  cross-database references are not implemented: "shop.public.books"
LINE 1: SELECT * FROM shop.public.books;
                      ^
```

So if two sets of tables will ever need to be joined, put them in two schemas of one database, not in two databases. Reaching another database requires an extension such as `postgres_fdw` ([Module 26](../26-scaling-and-ecosystem/03-foreign-data-wrappers.md)).

> [!NOTE]
> The word differs between products. In MySQL, "schema" and "database" are the same thing. In Oracle, a schema is tied to a user. SQL Server's schemas are similar to PostgreSQL's, with `dbo` as the default.

## Creating and using schemas

Every new database has a schema named `public`, and the bookstore tables are in it. To refer to a table in a particular schema, write `schema.table`. This is called a **qualified name**.

```sql
BEGIN;
CREATE SCHEMA reporting;

CREATE TABLE reporting.monthly_sales AS
SELECT date_trunc('month', o.ordered_at)::date AS month,
       sum(oi.quantity * oi.unit_price) AS revenue
FROM public.orders AS o
JOIN public.order_items AS oi ON oi.order_id = o.order_id
WHERE o.status <> 'cancelled'
GROUP BY 1;

SELECT * FROM reporting.monthly_sales ORDER BY month;
ROLLBACK;
```

```text
BEGIN
CREATE SCHEMA
SELECT 5
   month    | revenue
------------+---------
 2025-03-01 |  110.96
 2025-04-01 |   34.75
 2025-05-01 |  141.97
 2025-06-01 |  138.50
 2025-07-01 |  162.73
(5 rows)

ROLLBACK
```

The query reads from one schema and writes to another without any special arrangement.

A schema that still contains objects cannot be dropped by accident:

```sql
BEGIN;
CREATE SCHEMA reporting;
CREATE TABLE reporting.monthly_sales (month date, revenue numeric);
DROP SCHEMA reporting;
ROLLBACK;
```

```text
BEGIN
CREATE SCHEMA
CREATE TABLE
ERROR:  cannot drop schema reporting because other objects depend on it
DETAIL:  table reporting.monthly_sales depends on schema reporting
HINT:  Use DROP ... CASCADE to drop the dependent objects too.
ROLLBACK
```

`DROP SCHEMA reporting CASCADE` would remove the schema and everything in it.

> [!WARNING]
> `CASCADE` also removes objects in *other* schemas that depend on what you drop, such as views. Run it inside a transaction first and read the notices that PostgreSQL prints.

Within one schema, tables, views, indexes, sequences and materialised views share a single set of names. You cannot have a table and a view that are both called `books`:

```sql
CREATE VIEW books AS SELECT 1 AS n;
```

```text
ERROR:  relation "books" already exists
```

## The search path

Nobody writes `public.books` all day. When a name has no schema, PostgreSQL looks through a list of schemas called the **search path** and uses the *first* match.

```sql
SHOW search_path;
```

```text
   search_path
-----------------
 "$user", public
(1 row)
```

`"$user"` stands for a schema with the same name as the current user. There is no schema named `student`, so it is skipped, and `public` is searched next. If a table exists only in a schema that is not on the path, it will not be found without its schema name.

![An unqualified name is looked up among temporary tables, then pg_catalog, then each schema on the search path. The first match, public.books, is used.](images/search-path-lookup.svg)

*Figure 1. How PostgreSQL finds a table by name.*

Two places are searched before your list even though they are not shown in it. `current_schemas(true)` reveals one of them:

```sql
SELECT current_schemas(true) AS effective_path,
       current_schema() AS new_objects_go_to;
```

```text
   effective_path    | new_objects_go_to
---------------------+-------------------
 {pg_catalog,public} | public
(1 row)
```

`pg_catalog` holds PostgreSQL's own tables, types and functions. The other is the session's temporary schema, which appears once you create a temporary table.

New objects are created in the first schema on the path that exists, here `public`.

### Changing it

| Scope | Command |
|---|---|
| Current transaction | `SET LOCAL search_path TO reporting, public;` |
| Current session | `SET search_path TO reporting, public;` |
| One user, from their next connection | `ALTER ROLE analyst SET search_path TO reporting, public;` |
| One database, from the next connection | `ALTER DATABASE bookstore SET search_path TO reporting, public;` |

### One name, two tables

Because the first match wins, the same query can read different tables depending on the path:

```sql
BEGIN;
CREATE SCHEMA archive;
CREATE TABLE archive.books (title text);
INSERT INTO archive.books VALUES ('An Out of Print Book');

SELECT count(*) AS with_default_path FROM books;
SET LOCAL search_path TO archive, public;
SELECT count(*) AS with_archive_first FROM books;
ROLLBACK;
```

```text
BEGIN
CREATE SCHEMA
CREATE TABLE
INSERT 0 1
 with_default_path
-------------------
                12
(1 row)

SET
 with_archive_first
--------------------
                  1
(1 row)

ROLLBACK
```

The two `SELECT` statements are identical, and neither reports an error. When a query returns impossible results on one connection only, check `SHOW search_path` on that connection.

Temporary tables create the same trap more often, because they are searched first:

```sql
BEGIN;
CREATE TEMP TABLE books (title text);
SELECT count(*) AS temporary_table FROM books;
SELECT count(*) AS real_table FROM public.books;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
 temporary_table
-----------------
               0
(1 row)

 real_table
------------
         12
(1 row)

ROLLBACK
```

Give temporary tables distinctive names, such as `tmp_books`.

### A security problem

Suppose any user can create objects in a schema on your path. They could create a function there with the same name as one you use. If your code then runs with higher privileges and finds their version first, it executes their code with your rights.

PostgreSQL 15 reduced the risk: ordinary users can no longer create objects in `public` unless they are granted that right. Databases upgraded from an older version may keep the old, more permissive setting.

Good practice is to:

- grant `CREATE` on a schema only to roles that need it
- set a fixed `search_path` on every function declared `SECURITY DEFINER`, which runs with its owner's rights ([Module 16](../16-functions-procedures-and-triggers/01-sql-functions.md#rights))
- qualify names in migration scripts and scheduled jobs, where you cannot be sure of the path

## When to use separate schemas

| Use | Example | Benefit |
|---|---|---|
| **Separate areas of a system** | `sales`, `inventory`, `hr` | Order, and permissions per area |
| **Raw and finished data** | `staging`, `reporting` | Unchecked data stays apart from trusted data |
| **Extensions** | `extensions` | Their many functions do not clutter `public` |
| **One schema per customer** | `tenant_0001`, `tenant_0002` | Isolation between customers |

For a small application, `public` on its own is perfectly reasonable.

### Multi-tenant systems

Software that serves many client companies, or *tenants*, can separate their data in three ways:

| Approach | Isolation | Work per tenant | Suits |
|---|---|---|---|
| **Shared tables** with a `tenant_id` column | Weakest, though row-level security helps ([Module 24](../24-security/03-row-level-security.md)) | None | Many small tenants |
| **One schema each** | Good | Every migration runs once per tenant | Dozens to hundreds |
| **One database each** | Strongest | Separate connections, backups and migrations | Few, large or regulated tenants |

One schema per tenant looks attractive and becomes painful in the thousands. A hundred tables for each of 5,000 tenants makes 500,000 tables, which slows migrations, backups and PostgreSQL's own catalog lookups. Shared tables are the usual default.

## Looking at the catalogs

Two schemas describe the database itself:

- **`pg_catalog`** is PostgreSQL's own record of every object. It is complete, but specific to PostgreSQL.
- **`information_schema`** presents similar information in a form defined by the SQL standard. It is portable, but leaves out PostgreSQL features such as indexes.

To list user schemas and count their tables:

```sql
SELECT table_schema, count(*) AS tables
FROM information_schema.tables
WHERE table_type = 'BASE TABLE'
  AND table_schema NOT IN ('pg_catalog', 'information_schema')
GROUP BY table_schema
ORDER BY table_schema;
```

```text
 table_schema | tables
--------------+--------
 public       |     12
(1 row)
```

If you have already loaded the practice tables of a later module, their schema appears here too: `large` ([Module 19](../19-indexes/README.md)), `lab` ([Module 22](../22-transactions-and-concurrency/README.md)) or `shop` ([Module 24](../24-security/README.md)).

In `psql`, `\dn` lists schemas, `\dt reporting.*` lists the tables in one, and `\dt *.*` lists every table in all of them.

## Common mistakes

- **Using separate databases for data that must be joined.** Use schemas.
- **Assuming a table is missing.** `relation "monthly_sales" does not exist` may only mean that its schema is not on the path. `\dt *.monthly_sales` finds it wherever it is.
- **Changing `search_path` with `SET` on pooled connections.** The setting stays on the connection and affects whoever uses it next. Use `SET LOCAL` inside a transaction.
- **Giving a temporary table the name of a real one.**
- **Running `DROP SCHEMA ... CASCADE` without checking what depends on it.**

## Interview questions

<details>
<summary><strong>1. What is the difference between a database and a schema in PostgreSQL?</strong></summary>

A database is a separate collection of data, and each connection belongs to exactly one. A schema is a namespace within a database. A single query can combine tables from different schemas, but not from different databases without an extension such as `postgres_fdw`.

</details>

<details>
<summary><strong>2. How does PostgreSQL resolve an unqualified table name?</strong></summary>

It searches the session's temporary schema, then `pg_catalog`, then the schemas in `search_path` from left to right, and uses the first match. If `pg_catalog` is listed explicitly in the path, it is searched in that position instead. If nothing matches, it reports that the relation does not exist, even if a table with that name exists in some other schema.

</details>

<details>
<summary><strong>3. Why can <code>search_path</code> be a security risk?</strong></summary>

If a less trusted user can create objects in a schema that is searched early, they can place a function or table there that hides the intended one. Privileged code that uses unqualified names may then run or read the attacker's version. The defences are to restrict `CREATE` on schemas, fix the `search_path` of `SECURITY DEFINER` functions, and use qualified names in sensitive code.

</details>

<details>
<summary><strong>4. How would you isolate customers in a multi-tenant application?</strong></summary>

The default is shared tables with a `tenant_id` on every row, ideally enforced by row-level security, because it scales to many tenants and needs only one migration. A schema per tenant gives better isolation and simpler per-tenant exports, but migrations and catalog size grow with every tenant. A database per tenant is the strongest, and suits a small number of large or regulated customers. The choice depends on tenant count, regulation and how different the tenants' needs are.

</details>

## Exercises

**1.** After `SET search_path TO archive, reporting, public;`, a table named `sales` exists in `reporting` and in `public`, and there is no schema named `archive`. Which `sales` does `SELECT * FROM sales` read? Where would `CREATE TABLE notes (...)` put the new table?

<details>
<summary>Show answer</summary>

It reads `reporting.sales`. The missing schema is skipped without an error, and `reporting` comes before `public`. The new table goes into `reporting` too, because it is the first schema on the path that exists.

</details>

**2.** Create a schema `sandbox` with a copy of the `authors` table, in a transaction, and count the rows. Then roll back. (`CREATE TABLE ... AS SELECT` copies data.)

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE SCHEMA sandbox;
CREATE TABLE sandbox.authors AS SELECT * FROM public.authors;
SELECT count(*) FROM sandbox.authors;
ROLLBACK;
```

```text
BEGIN
CREATE SCHEMA
SELECT 9
 count
-------
     9
(1 row)

ROLLBACK
```

`CREATE TABLE ... AS` copies columns and rows only. The copy has no primary key, no other constraints and no indexes.

</details>

**3.** A report returns yesterday's numbers when run from an analyst's session and today's numbers from yours. The SQL is identical. What would you check?

<details>
<summary>Show answer</summary>

Compare `SHOW search_path` in both sessions. The analyst's path may put a schema with an old copy of the table first. Also check whether their session has a temporary table of the same name. `SELECT 'sales'::regclass::oid` in each session shows whether the name leads to the same table. Writing the schema name in the report's SQL prevents the problem.

</details>

## Summary

- A server holds databases, a database holds schemas, and a schema holds tables. Queries can cross schemas but not databases.
- An unqualified name is resolved to the first match among temporary tables, `pg_catalog` and the search path.
- The same SQL can read different tables on connections with different paths.
- Restrict who can create objects in shared schemas, and qualify names in scripts and privileged functions.
- Use schemas to separate areas of a system. For many small tenants, prefer shared tables.

---

Previous: [Relations, Tuples and Keys](01-relations-tuples-and-keys.md) | [Module 2 contents](README.md) | Next: [NULL and Three-Valued Logic](03-null-and-three-valued-logic.md)
