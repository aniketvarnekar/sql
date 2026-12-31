# Roles and Authentication

Previous: [LISTEN, NOTIFY and the Outbox Pattern](../23-application-integration/05-listen-notify-and-the-outbox-pattern.md) | [Module 24 contents](README.md) | Next: [Privileges and Least Privilege](02-privileges-and-least-privilege.md)

Two questions decide every access to a database. *Who are you?* is **authentication**. *What may you do?* is **authorisation**. This chapter deals with the first, and with the roles that both are based on. The following two chapters cover the second.

**You will learn to:**

- create roles for people, applications and groups
- read the file `pg_hba.conf`, which decides who may connect and how
- handle passwords without them ending up in a log
- change a password without interrupting the application

## Roles

PostgreSQL does not distinguish between users and groups. Both are **roles**. A role that may log in is what others call a user. A role that has members is what others call a group.

```sql
BEGIN;
CREATE ROLE shop_support NOLOGIN;
CREATE ROLE shop_dev LOGIN PASSWORD 'practice-only' IN ROLE shop_support;
SELECT rolname, rolcanlogin, rolsuper, rolcreaterole, rolcreatedb
FROM pg_roles
WHERE rolname IN ('student', 'shop_support', 'shop_dev')
ORDER BY rolname;
ROLLBACK;
```

```text
BEGIN
CREATE ROLE
CREATE ROLE
   rolname    | rolcanlogin | rolsuper | rolcreaterole | rolcreatedb
--------------+-------------+----------+---------------+-------------
 shop_dev     | t           | f        | f             | f
 shop_support | f           | f        | f             | f
 student      | t           | t        | t             | t
(3 rows)

ROLLBACK
```

`CREATE USER` is the same as `CREATE ROLE ... LOGIN`. Roles belong to the whole **server**, not to one database. The same role can have different privileges in each database.

| Attribute | Allows |
|---|---|
| `LOGIN` | Connecting to the server |
| `SUPERUSER` | Everything. All checks are skipped |
| `CREATEDB`, `CREATEROLE` | Creating databases, and creating and managing roles |
| `REPLICATION` | Copying the entire server ([Module 25](../25-operations/04-replication.md#what-it-takes)) |
| `BYPASSRLS` | Ignoring [row-level security](03-row-level-security.md) |
| `CONNECTION LIMIT 20` | At most 20 connections at a time |

New roles have none of these attributes. Leave it at that, unless there is a reason.

> [!WARNING]
> `student` in this course is a superuser. An application must never connect in this way. A superuser can read and change all data, read files on the server and even start programs there. A single SQL injection then becomes the takeover of the machine.

### Groups instead of individual privileges

Do not give privileges to individual people or applications, but to group roles. Whoever joins gets them all, and whoever leaves loses them all. The practice setup of this module is organised like this:

```mermaid
flowchart LR
    A["shop_app<br/>LOGIN<br/>the application"] -->|member of| W["shop_write<br/>may change data"]
    W -->|member of| R["shop_read<br/>may read"]
    B["shop_report<br/>LOGIN<br/>reports"] -->|member of| R
    O["shop_owner<br/>NOLOGIN<br/>owns the tables"]
```

`\drg` shows the memberships:

```sql
\drg shop*
```

```text
                List of role grants
  Role name  | Member of  |   Options    | Grantor
-------------+------------+--------------+---------
 shop_app    | shop_write | INHERIT, SET | student
 shop_report | shop_read  | INHERIT, SET | student
 shop_write  | shop_read  | INHERIT, SET | student
(3 rows)
```

`INHERIT` means that a member has the group's privileges automatically. `SET` means that they may switch to the role with `SET ROLE`. Both can be set individually, which is useful for powerful roles:

```sql
BEGIN;
CREATE ROLE shop_dev LOGIN;
GRANT shop_owner TO shop_dev WITH INHERIT FALSE, SET TRUE;
SET LOCAL SESSION AUTHORIZATION shop_dev;
SAVEPOINT s;
SELECT count(*) FROM shop.orders;
ROLLBACK TO s;
SET LOCAL ROLE shop_owner;
SELECT session_user, current_user, count(*) AS orders FROM shop.orders;
ROLLBACK;
```

```text
BEGIN
CREATE ROLE
GRANT ROLE
SET
SAVEPOINT
ERROR:  permission denied for schema shop
LINE 1: SELECT count(*) FROM shop.orders;
                             ^
ROLLBACK
SET
 session_user | current_user | orders
--------------+--------------+--------
 shop_dev     | shop_owner   |      5
(1 row)

ROLLBACK
```

The person logs in as themselves, and has no special powers at first. For a change to the tables, they switch deliberately, much like `sudo` on Linux. `session_user` still shows who logged in, and `current_user` shows whose privileges apply.

## Authentication: who may connect?

Before PostgreSQL asks for a password, it reads the file `pg_hba.conf` (*host-based authentication*). Each line is a rule. You can also query them:

```sql
SELECT rule_number AS n, type, database, user_name, address, auth_method
FROM pg_hba_file_rules
ORDER BY rule_number;
```

```text
 n | type  |   database    | user_name |  address  |  auth_method
---+-------+---------------+-----------+-----------+---------------
 1 | local | {all}         | {all}     |           | trust
 2 | host  | {all}         | {all}     | 127.0.0.1 | trust
 3 | host  | {all}         | {all}     | ::1       | trust
 4 | local | {replication} | {all}     |           | trust
 5 | host  | {replication} | {all}     | 127.0.0.1 | trust
 6 | host  | {replication} | {all}     | ::1       | trust
 7 | host  | {all}         | {all}     | all       | scram-sha-256
(7 rows)
```

The rules are read from top to bottom, and **only the first match counts**:

```mermaid
flowchart TD
    C["Connection:<br/>type, database, role, address"] --> Q{"Does the<br/>next rule match?"}
    Q -->|no| N{"Are there<br/>more rules?"}
    N -->|yes| Q
    N -->|no| X["Rejected"]
    Q -->|yes| M["Check with the method<br/>of this rule"]
    M -->|passed| OK["Connected"]
    M -->|failed| X
```

If the password is wrong, the next rule is *not* tried. A general rule at the top therefore makes all stricter ones below it ineffective.

The rules shown come from the Docker image. `local` and `127.0.0.1` have `trust`: whoever is inside the container is not asked for a password. That is why `psql` never asked you for one in this course. All other addresses need one. You can see both by connecting from inside the container using the server's network name, `db`:

```bash
docker compose exec db psql "postgresql://shop_app:app-practice@db:5432/bookstore" -c "SELECT current_user"
docker compose exec db psql "postgresql://shop_app:wrong@db:5432/bookstore" -c "SELECT current_user"
```

```text
 current_user
--------------
 shop_app
(1 row)

psql: error: connection to server at "db" (172.18.0.2), port 5432 failed: FATAL:  password authentication failed for user "shop_app"
```

The same message appears if the role does not exist at all. This is intentional, so that nobody can try out names. The real reason is in the server's log.

### The most important methods

| Method | Check | Use |
|---|---|---|
| `scram-sha-256` | Password. It never travels over the network, not even as a simple hash | The standard for applications |
| `md5` | Password, with an outdated method | No longer. Version 18 warns of its removal |
| `password` | Password in plain text | Never |
| `peer` | The operating system's user, only for local connections | Administration on the server |
| `cert` | The client's certificate | Between services, in sensitive environments |
| `ldap`, `gss`, `oauth` | A central directory. `oauth` is new in version 18 | People in larger companies |
| `trust` | None | Only in a closed container or a test |
| `reject` | Always rejects | Exceptions |

A sensible file for a server in production is short:

```text
# TYPE   DATABASE   USER          ADDRESS        METHOD
local    all        postgres                     peer
hostssl  bookstore  shop_app      10.0.1.0/24    scram-sha-256
hostssl  bookstore  shop_report   10.0.2.15/32   scram-sha-256
```

`hostssl` permits only encrypted connections. Everything that is not listed is rejected. After a change, `SELECT pg_reload_conf();` applies the file. Check `pg_hba_file_rules` first: its column `error` shows lines with mistakes.

> [!IMPORTANT]
> `pg_hba.conf` is the second barrier, not the first. A database does not belong on the public internet. Restrict access with a firewall or a private network, and set `listen_addresses` accordingly. For the same reason, this course's `docker-compose.yml` binds the port to `127.0.0.1`.

## Handling passwords

The server does not store the password, but a value calculated from it with SCRAM:

```sql
BEGIN;
CREATE ROLE shop_dev LOGIN PASSWORD 'practice-only' VALID UNTIL '2030-01-01';
SELECT rolname, left(rolpassword, 19) || '...' AS stored FROM pg_authid WHERE rolname = 'shop_dev';
ROLLBACK;
```

```text
BEGIN
CREATE ROLE
 rolname  |         stored
----------+------------------------
 shop_dev | SCRAM-SHA-256$4096:...
(1 row)

ROLLBACK
```

Only superusers may read `pg_authid`. All others see the roles in `pg_roles`, without passwords.

But the **statement** contains the password in plain text. I created a role in this way on a test server, and then looked at `pg_stat_statements`:

```text
                     query
------------------------------------------------
 CREATE ROLE a1 LOGIN PASSWORD 'visible-secret'
```

With `log_statement = 'ddl'`, it is in the log file as well. The solution is the command `\password` in `psql`:

```text
bookstore=# \password shop_app
Enter new password for user "shop_app":
Enter it again:
```

`psql` calculates the SCRAM value itself and sends only that. So the password never leaves your computer.

| Rule | Reason |
|---|---|
| Generate passwords: long and random | Nobody has to remember an application's password |
| One role per application | You can see who did what, and lock out just one |
| Keep it in a secret store or an environment variable | Never in the repository, not even in an old commit |
| For `psql`, use the file `~/.pgpass` | Passwords on the command line are visible in the process list and the shell's history |

`VALID UNTIL` locks the password at a point in time. It does not end existing connections, and warns nobody. For an application, it is a time bomb. For temporary access by a person, it is useful.

### Changing a password without interruption

If you change the password of a running application, new connections fail until every instance knows the new one. With **two** login roles in the same group, there is no gap:

1. The application uses `shop_app_a`. Give `shop_app_b` a new password.
2. Change the application's configuration to `shop_app_b`, and restart the instances one after the other.
3. When nobody uses `shop_app_a` any more (check `pg_stat_activity`), lock it with `ALTER ROLE shop_app_a NOLOGIN`.
4. Next time, swap them.

This works because neither role owns anything or has its own privileges. Both only belong to the group `shop_write`.

## Settings per role

Settings can be attached to a role. They apply from its next connection:

```sql
BEGIN;
ALTER ROLE shop_app SET statement_timeout = '5s';
ALTER ROLE shop_report SET statement_timeout = '5min';
ALTER ROLE shop_report SET default_transaction_read_only = on;
\drds shop*
ROLLBACK;
```

```text
BEGIN
ALTER ROLE
ALTER ROLE
ALTER ROLE
                     List of settings
    Role     | Database |             Settings
-------------+----------+----------------------------------
 shop_app    |          | statement_timeout=5s
 shop_report |          | statement_timeout=5min          +
             |          | default_transaction_read_only=on
(2 rows)

ROLLBACK
```

They are defaults and not limits: a session can change them with `SET`. So `default_transaction_read_only` protects against mistakes, but not against intent. Only missing privileges do that.

## Removing a role

A role that owns something or has privileges cannot be dropped:

```sql
DROP ROLE shop_owner;
```

```text
ERROR:  role "shop_owner" cannot be dropped because some objects depend on it
DETAIL:  owner of schema shop
owner of table shop.tenants
owner of sequence shop.customers_customer_id_seq
owner of table shop.customers
owner of sequence shop.orders_order_id_seq
owner of table shop.orders
```

First, hand over its objects, and then remove its privileges:

```sql
BEGIN;
REASSIGN OWNED BY shop_owner TO student;
DROP OWNED BY shop_owner;
DROP ROLE shop_owner;
SELECT tableowner, count(*) AS tables FROM pg_tables WHERE schemaname = 'shop' GROUP BY tableowner;
ROLLBACK;
```

```text
BEGIN
REASSIGN OWNED
DROP OWNED
DROP ROLE
 tableowner | tables
------------+--------
 student    |      3
(1 row)

ROLLBACK
```

> [!WARNING]
> Mind the order. `DROP OWNED` deletes everything the role still owns. `REASSIGN OWNED` must come first. Both only work in the current database, so repeat them in every database.

When somebody leaves the company, lock the role at once with `ALTER ROLE ... NOLOGIN`, end its connections with `pg_terminate_backend`, and tidy up later.

## Differences in other databases

- **MySQL** identifies an account by name *and* origin: `'app'@'10.0.1.%'`. It has had roles since version 8.0.
- **SQL Server** distinguishes *logins* for the server from *users* in each database.
- **Oracle** equates user and schema: each user has a schema with the same name.
- **SQLite** has neither users nor passwords. Whoever can read the file can read everything.
- With **cloud providers**, you do not get a real superuser. Many allow login with the platform's identity instead of a password. If available, this is preferable, because there is no password to be stolen.

## Common mistakes

- **Connecting the application as a superuser** or as the owner of the tables.
- **One role for everybody.** Nobody can tell who did it, and changing the password affects all.
- **`trust` for an entire network**, "just for now".
- **A general rule at the top** of `pg_hba.conf`.
- **Setting passwords with `ALTER ROLE ... PASSWORD`**, where they end up in the log and statistics.
- **Making a database reachable from the internet.**

## Interview questions

<details>
<summary><strong>1. What is the difference between a user and a role in PostgreSQL?</strong></summary>

There is only the role. With the attribute <code>LOGIN</code>, it can connect and is called a user. A role can also be a member of other roles and thus receive their privileges, so it also serves as a group.

</details>

<details>
<summary><strong>2. How does pg_hba.conf work?</strong></summary>

Each line names a connection type, database, role, address and method. The first matching line decides, and its method is final: if the check fails, no further line is tried. If none matches, the connection is rejected. So specific rules belong at the top.

</details>

<details>
<summary><strong>3. What is the difference between session_user and current_user?</strong></summary>

<code>session_user</code> is who logged in. <code>current_user</code> is whose privileges are being checked. They differ after <code>SET ROLE</code>, and within a <code>SECURITY DEFINER</code> function. For a log of changes, <code>session_user</code> is the right one.

</details>

<details>
<summary><strong>4. How do you change the password of an application without downtime?</strong></summary>

With two login roles that belong to the same group. The unused one gets a new password, the application is switched to it step by step, and then the old one is locked. If only one role is possible, the pool's open connections continue to work after the change, but new ones fail until the configuration has been updated.

</details>

## Exercises

**1.** A `pg_hba.conf` contains these lines. What happens when `shop_app` connects from 10.0.1.7 with the wrong password? What is wrong with the file?

```text
host   all        all       10.0.0.0/8     trust
host   bookstore  shop_app  10.0.1.0/24    scram-sha-256
```

<details>
<summary>Show answer</summary>

The connection succeeds. The first line already matches, and `trust` checks nothing. The second is never reached. Anyone in the network 10.x.x.x can log in as any role, including a superuser. The first line must be deleted. In addition, `hostssl` would be better than `host`.

</details>

**2.** Create a role `shop_support` that may log in, hold at most 3 connections and read all tables in `shop`. Test it, and roll back.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE ROLE shop_support LOGIN CONNECTION LIMIT 3 IN ROLE shop_read;
SET LOCAL ROLE shop_support;
SELECT name, email FROM shop.customers ORDER BY customer_id;
DELETE FROM shop.customers;
ROLLBACK;
```

```text
BEGIN
CREATE ROLE
SET
 name  |       email
-------+-------------------
 Amira | amira@example.com
 Ben   | ben@example.com
 Chloe | chloe@example.com
(3 rows)

ERROR:  permission denied for table customers
ROLLBACK
```

No `GRANT` on a table was needed, because the group already has the privileges. `DELETE` fails.

</details>

**3.** List all roles that can log in and are superusers. Why should this list be as short as possible, and which one is on it here?

<details>
<summary>Show answer</summary>

```sql
SELECT rolname FROM pg_roles WHERE rolsuper AND rolcanlogin ORDER BY rolname;
```

```text
 rolname
---------
 student
(1 row)
```

No other security measure in the database applies to a superuser: privileges, row-level security and protection of logs are all skipped.

</details>

## Summary

- Users and groups are both roles. Give privileges to groups, and logins to people and applications.
- The application is neither a superuser nor the owner of the tables.
- In `pg_hba.conf`, the first matching rule decides. Use `hostssl` and `scram-sha-256`.
- Set passwords with `\password`, because `ALTER ROLE ... PASSWORD` leaves them in logs and statistics.
- Two login roles in one group make changing passwords possible without interruption.

---

Previous: [LISTEN, NOTIFY and the Outbox Pattern](../23-application-integration/05-listen-notify-and-the-outbox-pattern.md) | [Module 24 contents](README.md) | Next: [Privileges and Least Privilege](02-privileges-and-least-privilege.md)
