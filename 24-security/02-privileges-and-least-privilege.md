# Privileges and Least Privilege

Previous: [Roles and Authentication](01-roles-and-authentication.md) | [Module 24 contents](README.md) | Next: [Row-Level Security](03-row-level-security.md)

Once a role is connected, privileges decide what it may do. The guiding idea is **least privilege**: everybody gets exactly what they need for their task. This does not prevent every attack, but it determines whether a stolen password costs you one table or the entire company.

**You will learn to:**

- grant and revoke privileges on schemas, tables, columns and functions
- make sure that future tables have the right privileges too
- avoid the traps where `REVOKE` has no effect
- set up a sensible set of roles for an application

## The path to a row

A query must pass several checks, and all of them have to succeed:

![A query needs CONNECT on the database, USAGE on the schema, SELECT on the table or its columns, and finally the row-level security policies decide which rows are visible.](images/access-layers.svg)

*Figure 1. Each layer can stop a query. The last is optional.*

A new role shows this. It may not even look into the schema:

```sql
BEGIN;
CREATE ROLE shop_support LOGIN;
GRANT SELECT ON shop.orders TO shop_support;
SET LOCAL ROLE shop_support;
SELECT count(*) FROM shop.orders;
ROLLBACK;
```

```text
BEGIN
CREATE ROLE
GRANT
SET
ERROR:  permission denied for schema shop
LINE 1: SELECT count(*) FROM shop.orders;
                             ^
ROLLBACK
```

The privilege on the table is there, but without `USAGE` on the schema, it is useless. This is the most common reason for "I did grant it, and it still doesn't work".

```sql
BEGIN;
CREATE ROLE shop_support LOGIN;
GRANT USAGE ON SCHEMA shop TO shop_support;
GRANT SELECT ON shop.orders TO shop_support;
SET LOCAL ROLE shop_support;
SELECT count(*) FROM shop.orders;
SELECT count(*) FROM shop.customers;
ROLLBACK;
```

```text
BEGIN
CREATE ROLE
GRANT
GRANT
SET
 count
-------
     5
(1 row)

ERROR:  permission denied for table customers
ROLLBACK
```

## The privileges

| Object | Privilege | Allows |
|---|---|---|
| Database | `CONNECT`, `CREATE`, `TEMPORARY` | Connecting, creating schemas, creating temporary tables |
| Schema | `USAGE`, `CREATE` | Accessing objects in it, creating objects |
| Table | `SELECT`, `INSERT`, `UPDATE`, `DELETE` | The four basic operations |
| Table | `TRUNCATE`, `REFERENCES`, `TRIGGER` | Emptying, foreign keys to it, triggers |
| Table | `MAINTAIN` | `VACUUM`, `ANALYZE`, `REINDEX` (from version 17) |
| Sequence | `USAGE`, `SELECT` | `nextval`, reading the state |
| Function | `EXECUTE` | Calling it |

`ALTER` and `DROP` are missing from the list. They cannot be granted: only the **owner** may do that, and members of the owner role. The owner has all privileges on their objects by default, and can grant them to themselves again after a `REVOKE`.

`\dp` shows who may do what:

```sql
\dp shop.orders
```

```text
                                    Access privileges
 Schema |  Name  | Type  |       Access privileges        | Column privileges | Policies
--------+--------+-------+--------------------------------+-------------------+----------
 shop   | orders | table | shop_owner=arwdDxtm/shop_owner+|                   |
        |        |       | shop_read=r/shop_owner        +|                   |
        |        |       | shop_write=awd/shop_owner      |                   |
(1 row)
```

Each line reads: *role = privileges / granted by whom*. The letters are `r` (read, so `SELECT`), `a` (append, so `INSERT`), `w` (write, so `UPDATE`), `d` (`DELETE`), `D` (`TRUNCATE`), `x` (`REFERENCES`), `t` (`TRIGGER`) and `m` (`MAINTAIN`). An empty name before the `=` means `PUBLIC`, that is, everybody.

It is easier to ask directly. The functions also take group membership into account:

```sql
SELECT r.rolname, t.tablename,
       has_table_privilege(r.rolname, 'shop.' || t.tablename, 'SELECT') AS can_select,
       has_table_privilege(r.rolname, 'shop.' || t.tablename, 'UPDATE') AS can_update,
       has_table_privilege(r.rolname, 'shop.' || t.tablename, 'TRUNCATE') AS can_truncate
FROM pg_roles AS r
CROSS JOIN pg_tables AS t
WHERE r.rolname IN ('shop_app', 'shop_report') AND t.schemaname = 'shop'
ORDER BY r.rolname, t.tablename;
```

```text
   rolname   | tablename | can_select | can_update | can_truncate
-------------+-----------+------------+------------+--------------
 shop_app    | customers | t          | t          | f
 shop_app    | orders    | t          | t          | f
 shop_app    | tenants   | t          | f          | f
 shop_report | customers | t          | f          | f
 shop_report | orders    | t          | f          | f
 shop_report | tenants   | t          | f          | f
(6 rows)
```

Such a query is suitable for an automated test: if a migration accidentally grants too much, the test fails.

## Future tables

`GRANT ... ON ALL TABLES IN SCHEMA` applies to the tables that exist **now**. A table created tomorrow has no privileges, and the application fails after the next migration. `ALTER DEFAULT PRIVILEGES` takes care of this:

```sql
BEGIN;
ALTER DEFAULT PRIVILEGES FOR ROLE shop_owner IN SCHEMA shop
    GRANT SELECT ON TABLES TO shop_read;
SET LOCAL ROLE shop_owner;
CREATE TABLE shop.returns (return_id integer);
RESET ROLE;
CREATE TABLE shop.created_by_student (id integer);
SELECT has_table_privilege('shop_app', 'shop.returns', 'SELECT') AS returns,
       has_table_privilege('shop_app', 'shop.created_by_student', 'SELECT') AS created_by_student;
ROLLBACK;
```

```text
BEGIN
ALTER DEFAULT PRIVILEGES
SET
CREATE TABLE
RESET
CREATE TABLE
 returns | created_by_student
---------+--------------------
 t       | f
(1 row)

ROLLBACK
```

> [!IMPORTANT]
> Default privileges depend on **who creates the table**. They apply here to tables of `shop_owner`, and not to those of `student`. So always let the same role create all tables.

## Privileges on columns

`GRANT` can be limited to columns. In this example, the reports should not see any email addresses:

```sql
BEGIN;
REVOKE SELECT ON shop.customers FROM shop_read;
GRANT SELECT (customer_id, tenant_id, name) ON shop.customers TO shop_read;
SET LOCAL ROLE shop_report;
SELECT customer_id, name FROM shop.customers ORDER BY customer_id;
SELECT * FROM shop.customers;
ROLLBACK;
```

```text
BEGIN
REVOKE
GRANT
SET
 customer_id | name
-------------+-------
           1 | Amira
           2 | Ben
           3 | Chloe
(3 rows)

ERROR:  permission denied for table customers
ROLLBACK
```

`SELECT *` fails completely, rather than leaving out the column. It also fails if the hidden column only appears in the `WHERE`. Otherwise, its contents could be guessed.

With `GRANT UPDATE (total) ON ...`, you can also restrict which columns may be changed.

The alternative is a [view](../15-views/01-creating-and-using-views.md) with the permitted columns. It can also shorten values, for example to `a***@example.com`, and combine several tables.

## When REVOKE has no effect

Privileges add up. There is no "deny" that would take precedence. `REVOKE` only takes back exactly what was granted. This leads to three traps.

**A column after the entire table:**

```sql
BEGIN;
REVOKE SELECT (email) ON shop.customers FROM shop_read;
SELECT has_column_privilege('shop_read', 'shop.customers', 'email', 'SELECT') AS can_read_email;
ROLLBACK;
```

```text
BEGIN
REVOKE
 can_read_email
----------------
 t
(1 row)

ROLLBACK
```

There is no error message, but also no effect. The privilege on the table includes all columns. It has to be revoked first, as in the section above.

**`PUBLIC`.** Everybody may execute a new function. Revoking it from an individual role changes nothing:

```sql
BEGIN;
CREATE FUNCTION shop.revenue() RETURNS numeric LANGUAGE sql AS 'SELECT sum(total) FROM shop.orders';
REVOKE EXECUTE ON FUNCTION shop.revenue() FROM shop_report;
SELECT has_function_privilege('shop_report', 'shop.revenue()', 'EXECUTE') AS after_first;
REVOKE EXECUTE ON FUNCTION shop.revenue() FROM PUBLIC;
SELECT has_function_privilege('shop_report', 'shop.revenue()', 'EXECUTE') AS after_second;
ROLLBACK;
```

```text
BEGIN
CREATE FUNCTION
REVOKE
 after_first
-------------
 t
(1 row)

REVOKE
 after_second
--------------
 f
(1 row)

ROLLBACK
```

**A second path.** A role can have a privilege through several groups. If one is revoked, the others remain. So always check the result with `has_table_privilege`.

What `PUBLIC` may do by default:

| Object | Default for everybody |
|---|---|
| Database | `CONNECT` and `TEMPORARY` |
| Function | `EXECUTE` |
| Schema `public` | `USAGE`. `CREATE` only up to version 14 |
| Tables, other schemas | Nothing |

For a server with several databases, `REVOKE CONNECT ON DATABASE bookstore FROM PUBLIC` is therefore advisable. Databases that were upgraded from version 14 or older keep the generous right to create objects in `public`. There, run `REVOKE CREATE ON SCHEMA public FROM PUBLIC`.

## A set of roles for an application

| Role | Login | May | Used by |
|---|---|---|---|
| `shop_owner` | No | Owns all objects | Nobody directly |
| `shop_migrate` | Yes | Member of `shop_owner` | The migration tool |
| `shop_write` | No | Read and change data | Group |
| `shop_read` | No | Read | Group |
| `shop_app` | Yes | Member of `shop_write` | The application |
| `shop_report` | Yes | Member of `shop_read` | Reports, dashboards |

The separation between `shop_app` and `shop_migrate` is the most effective single measure. The application cannot drop tables, change columns or switch off triggers:

```sql
BEGIN;
SET LOCAL ROLE shop_app;
SAVEPOINT s;
DROP TABLE shop.orders;
ROLLBACK TO s;
TRUNCATE shop.orders;
ROLLBACK TO s;
CREATE TABLE shop.notes (note text);
ROLLBACK;
```

```text
BEGIN
SET
SAVEPOINT
ERROR:  must be owner of table orders
ROLLBACK
ERROR:  permission denied for table orders
ROLLBACK
ERROR:  permission denied for schema shop
LINE 1: CREATE TABLE shop.notes (note text);
                     ^
ROLLBACK
```

The migration tool logs in as `shop_migrate`. For the tables to belong to `shop_owner` and not to `shop_migrate`, it must switch roles first. This can be set permanently:

```text
CREATE ROLE shop_migrate LOGIN IN ROLE shop_owner;
ALTER ROLE shop_migrate SET role = 'shop_owner';
```

In Spring Boot, `spring.flyway.user` and `spring.datasource.username` are two separate settings, so that Flyway and the application can use different roles.

### Ready-made roles

PostgreSQL has several predefined groups, which make a superuser unnecessary for many tasks:

| Role | Allows |
|---|---|
| `pg_read_all_data` | Reading all tables, for example for a backup |
| `pg_write_all_data` | Changing all tables |
| `pg_monitor` | Reading all statistics views, for monitoring |
| `pg_maintain` | `VACUUM`, `ANALYZE`, `REINDEX` everywhere |
| `pg_signal_backend` | Cancelling other people's queries |
| `pg_read_server_files`, `pg_execute_server_program` | Reading files and starting programs on the server. Practically equal to a superuser |

## Opening something in a controlled way

Sometimes a role needs *one* operation that it has no privileges for, such as "cancel an order, but change nothing else". For this, there are functions with `SECURITY DEFINER`, which run with their owner's privileges. [Module 16](../16-functions-procedures-and-triggers/01-sql-functions.md) explains them, including the two compulsory measures: a fixed `search_path`, and `REVOKE EXECUTE ... FROM PUBLIC`.

## Differences in other databases

- **SQL Server** has `DENY`, which takes precedence over every `GRANT`. PostgreSQL has nothing comparable.
- **MySQL** has no owners. All rights, including `ALTER` and `DROP`, are granted, and schema and database are the same thing.
- **Oracle** separates system privileges such as `CREATE TABLE` from object privileges.
- **`ALTER DEFAULT PRIVILEGES`** is a speciality of PostgreSQL. In MySQL and SQL Server, a privilege on the database or schema also covers future tables.

## Common mistakes

- **`GRANT ALL`**, because something did not work. Find out which privilege is missing.
- **Forgetting `USAGE` on the schema.**
- **Forgetting future tables**, and noticing it after the next release.
- **Different roles creating tables**, so that default privileges only sometimes apply.
- **Revoking a column** while the privilege on the table remains.
- **Trusting `REVOKE`** without checking the result.
- **`pg_read_all_data` for an application** that needs three tables.

## Interview questions

<details>
<summary><strong>1. What does least privilege mean for an application's database user?</strong></summary>

It may read and change data in the tables it needs, and nothing else. It does not own the tables, is no superuser and cannot execute DDL. Migrations run with another role. After an SQL injection, an attacker can then not drop tables, read files or cover their tracks.

</details>

<details>
<summary><strong>2. After a migration, the application reports "permission denied" for a new table. Why?</strong></summary>

<code>GRANT ... ON ALL TABLES</code> only applied to the tables that existed then. The new one needs its own <code>GRANT</code>, or there must be <code>ALTER DEFAULT PRIVILEGES</code> for the role that creates it. If default privileges are set, the table was probably created by a different role.

</details>

<details>
<summary><strong>3. You revoke SELECT on a column, but the role can still read it. What is the reason?</strong></summary>

It has the privilege on the whole table, or through another group, or through <code>PUBLIC</code>. Privileges add up, and there is no prohibition. The privilege on the table must be revoked, and the permitted columns granted individually.

</details>

<details>
<summary><strong>4. Why should the application not own its tables?</strong></summary>

The owner may change and drop them, and disable triggers and row-level security. These rights cannot be taken away separately. They bypass exactly the measures intended to protect against a compromised application.

</details>

## Exercises

**1.** The application should be able to insert and read orders, but never delete them. Make this change to the roles of the practice setup, and test it.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
REVOKE DELETE ON shop.orders FROM shop_write;
SET LOCAL ROLE shop_app;
INSERT INTO shop.orders (tenant_id, customer_id, total) VALUES (1, 2, 16.75);
DELETE FROM shop.orders WHERE order_id = 1;
ROLLBACK;
```

```text
BEGIN
REVOKE
SET
INSERT 0 1
ERROR:  permission denied for table orders
ROLLBACK
```

The privilege was granted to the group `shop_write`, so it must be revoked there, and not from `shop_app`.

</details>

**2.** `INSERT` into a table with a `serial` column fails with "permission denied for sequence". With `GENERATED ALWAYS AS IDENTITY`, the same works. Reproduce it, and explain what is missing.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
SET LOCAL ROLE shop_owner;
CREATE TABLE shop.with_identity (id integer GENERATED ALWAYS AS IDENTITY, note text);
CREATE TABLE shop.with_serial (id serial, note text);
GRANT INSERT ON shop.with_identity, shop.with_serial TO shop_write;
SET LOCAL ROLE shop_app;
INSERT INTO shop.with_identity (note) VALUES ('works');
INSERT INTO shop.with_serial (note) VALUES ('fails');
ROLLBACK;
```

```text
BEGIN
SET
CREATE TABLE
CREATE TABLE
GRANT
SET
INSERT 0 1
ERROR:  permission denied for sequence with_serial_id_seq
ROLLBACK
```

With `serial`, the default value calls `nextval`, and the role needs `USAGE` on the sequence. An identity column does not check this separately. This is one more reason to [prefer it](../11-tables-and-constraints/06-identity-sequences-and-generated-columns.md).

</details>

**3.** A person from support should be able to correct the names of customers, but nothing else. Which privileges do they need? Note that an `UPDATE` with `WHERE` also has to read.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE ROLE shop_support LOGIN;
GRANT USAGE ON SCHEMA shop TO shop_support;
GRANT SELECT (customer_id, name), UPDATE (name) ON shop.customers TO shop_support;
SET LOCAL ROLE shop_support;
UPDATE shop.customers SET name = 'Benjamin' WHERE customer_id = 2;
UPDATE shop.customers SET email = 'new@example.com' WHERE customer_id = 2;
ROLLBACK;
```

```text
BEGIN
CREATE ROLE
GRANT
GRANT
SET
UPDATE 1
ERROR:  permission denied for table customers
ROLLBACK
```

Without `SELECT (customer_id)`, the condition in the first `UPDATE` would already fail.

</details>

## Summary

- A query needs `CONNECT`, `USAGE` on the schema and the privilege on the table or column.
- `ALTER DEFAULT PRIVILEGES` covers future tables, but only those of the role named in it.
- Privileges add up. A `REVOKE` can remain without effect, so check the result.
- The application does not own the tables, and migrations use their own role.
- Predefined roles such as `pg_monitor` make many superusers unnecessary.

---

Previous: [Roles and Authentication](01-roles-and-authentication.md) | [Module 24 contents](README.md) | Next: [Row-Level Security](03-row-level-security.md)
