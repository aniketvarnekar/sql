# Module 24: Security

So far, you have worked as a superuser who may do everything. An application must never do that. This module shows how to limit access so that a mistake or a stolen password causes as little damage as possible.

**Before you start:** you should know [schemas](../02-relational-model/02-schemas-and-search-path.md), [functions](../16-functions-procedures-and-triggers/01-sql-functions.md) and [connection pools](../23-application-integration/02-connection-pooling.md). The examples need practice roles and tables in the schema `shop`:

```bash
docker compose up -d --wait
docker compose exec db psql -q -U student -d bookstore -f /security/setup.sql
```

Two bookshops share the tables there: Harbour Books (tenant 1) and Paper Moon (tenant 2). You are logged in as `student`, and switch to another role with `SET ROLE` or `SET LOCAL ROLE`. You can also log in directly as the application:

```bash
docker compose exec db psql -U shop_app -d bookstore
```

When you have finished the module, remove the roles and tables with `/security/remove.sql`, in the same way as the setup.

## Topics

| # | Topic | What it covers |
|---|---|---|
| 1 | [Roles and Authentication](01-roles-and-authentication.md) | Users, groups, `pg_hba.conf`, passwords |
| 2 | [Privileges and Least Privilege](02-privileges-and-least-privilege.md) | `GRANT`, `REVOKE` and its traps, roles for an application |
| 3 | [Row-Level Security](03-row-level-security.md) | Policies, tenants, gaps, speed |
| 4 | [Encryption and Auditing](04-encryption-and-auditing.md) | TLS, passwords, encrypted columns, audit logs |

## Which protection against which threat?

| Threat | Means | Chapter |
|---|---|---|
| Strangers connect to the server | Private network, `pg_hba.conf`, strong passwords | 1 |
| The application is taken over | Its role has few privileges and owns nothing | 2 |
| A forgotten `WHERE` shows other customers' data | Row-level security | 3 |
| Somebody listens in on the network | TLS with `verify-full` | 4 |
| A disk or backup is stolen | Encrypted disks and backups | 4 |
| The table of users is stolen | Slow, salted password hashes | 4 |
| An administrator reads too much | Encryption in the application, a log outside | 4 |
| Nobody knows who changed something | One role per application, audit log | 1, 4 |
| SQL injection | [Parameters](../23-application-integration/01-parameterised-queries-and-sql-injection.md), few privileges | Module 23, 2 |

## Error messages

| Message | Usual reason |
|---|---|
| `no pg_hba.conf entry for host ...` | No rule matches the address, role, database or encryption |
| `password authentication failed` | The password is wrong, has expired, or the role does not exist |
| `permission denied for schema` | `USAGE` on the schema is missing |
| `permission denied for table` | The privilege is missing, or only applies to some columns |
| `must be owner of table` | `ALTER` and `DROP` are reserved for the owner |
| `new row violates row-level security policy` | The new row would not be permitted for you |
| An empty result without an error | RLS is enabled, but no policy matches, or the tenant is not set |

## Terms that are easy to confuse

| Terms | The difference |
|---|---|
| Authentication and authorisation | Who are you, and what may you do |
| `session_user` and `current_user` | Who logged in, and whose privileges apply |
| Privilege and ownership | Can be granted individually, and includes everything, even `DROP` |
| `USING` and `WITH CHECK` | Which rows are visible, and which may be written |
| Permissive and restrictive | Extends access, and limits it |
| Encrypting and hashing | Can be reversed with a key, and cannot be reversed |
| Hash and HMAC | Anybody can calculate it, and only with the secret key |
| `require` and `verify-full` | Encrypted, and encrypted with a verified server |

## Check yourself

1. Why does the order of the lines in `pg_hba.conf` matter?
2. Why should the application not own its tables?
3. A new table is not readable for the application. What was forgotten?
4. Why does RLS seem to have no effect when you test it as `student`?
5. What is wrong with `SET app.tenant_id = '1'` and a connection pool?
6. Why is SHA-256 unsuitable for passwords?

[Back to course contents](../README.md) | Previous: [Module 23, Application Integration](../23-application-integration/README.md) | Next: [Module 25, Operations](../25-operations/README.md)
