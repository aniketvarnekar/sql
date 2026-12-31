# Encryption and Auditing

Previous: [Row-Level Security](03-row-level-security.md) | [Module 24 contents](README.md) | Next: [Server Configuration](../25-operations/01-server-configuration.md)

Privileges control who may use the database. But data also travels over a network, lies on disks and in backups, and is read by people with legitimate access. This chapter shows what encryption achieves in each place, how to store passwords and sensitive data, and how to record who did what.

**You will learn to:**

- choose the right kind of encryption for a threat
- set up encrypted connections that cannot be intercepted
- store users' passwords and sensitive values correctly
- build an audit log that the application cannot alter

## What are you protecting against?

"The database is encrypted" can mean very different things:

![Encrypted connections protect only the network. Disk encryption protects only a stolen disk. Encryption within the database protects files and backups. Encryption in the application protects everywhere, including against administrators.](images/encryption-layers.svg)

*Figure 1. Each kind of encryption protects against certain threats, and leaves others open.*

| Kind | Where | Effort |
|---|---|---|
| Connection (TLS) | Between application and server | Low. Always use it |
| Disk | In the operating system or at the cloud provider | Low. Always use it |
| Column, in the database | With the extension `pgcrypto` | Medium |
| Column, in the application | Before the data reaches the database | High |

Disk encryption protects against stolen hardware, and nothing else. While the server is running, every query sees the data in plain text. An attacker with a stolen password does not notice the encryption at all.

## Encrypted connections

Without TLS, anybody on the network path can read queries and results. The server needs a certificate and a key:

```text
ssl = on
ssl_cert_file = 'server.crt'
ssl_key_file = 'server.key'
```

Together with `hostssl` in `pg_hba.conf`, it then only accepts encrypted connections. But the client must do its part too. `sslmode` determines what it demands:

| `sslmode` | Encrypted | Checks who the server is |
|---|---|---|
| `disable` | No | No |
| `prefer` (default) | If possible, otherwise **not** | No |
| `require` | Yes | No |
| `verify-ca` | Yes | The certificate comes from a trusted authority |
| `verify-full` | Yes | In addition, the name in the certificate matches the server |

I set up a server with a certificate in the wrong name, `wrong-name`, and connected with different modes:

```text
sslmode=disable
FATAL:  no pg_hba.conf entry for host "172.18.0.4", user "a1", database "postgres", no encryption

sslmode=require
connected, TLSv1.3

sslmode=verify-ca (with the certificate as a trusted root)
connected

sslmode=verify-full
server certificate for "wrong-name" does not match host name "sql-tls"
```

`require` encrypts, but talks to anyone. An attacker who redirects the connection can present their own certificate and read everything. Only `verify-full` prevents this.

In Java, it belongs in the URL. The JDBC driver also uses `prefer` by default:

```text
jdbc:postgresql://db.example.com:5432/bookstore?sslmode=verify-full&sslrootcert=/etc/ssl/db-ca.crt
```

Cloud providers supply the certificate of their authority for download. Whether the current connection is encrypted is shown by `pg_stat_ssl`:

```sql
SELECT ssl FROM pg_stat_ssl WHERE pid = pg_backend_pid();
```

```text
 ssl
-----
 f
(1 row)
```

In this course it is not, which is acceptable because the connection never leaves your computer.

## Storing users' passwords

This is about the passwords of your application's users, in one of your own tables. The most important rule: never store them in plain text, and **not encrypted either**. What can be encrypted can be decrypted. Store a **hash**, from which the password cannot be calculated back.

An ordinary hash such as SHA-256 is not suitable, because it is too fast. On my computer, the database calculated 1.6 million of them per second, and graphics cards manage billions. An attacker with a stolen table can try out all common passwords. A **password hash** is deliberately slow:

| Method | Time for one hash | Per second |
|---|---|---|
| SHA-256 | 0.0006 ms | 1,600,000 |
| bcrypt, cost 10 | 67 ms | 15 |
| bcrypt, cost 12 | 238 ms | 4 |

The extension `pgcrypto` contains bcrypt:

```sql
BEGIN;
CREATE EXTENSION pgcrypto;
CREATE TEMP TABLE users (email text PRIMARY KEY, password_hash text NOT NULL);
INSERT INTO users VALUES
    ('amira@example.com', crypt('correct horse', gen_salt('bf', 10))),
    ('ben@example.com',   crypt('correct horse', gen_salt('bf', 10)));
SELECT email, left(password_hash, 7) AS method, length(password_hash) AS length,
       password_hash = crypt('correct horse', password_hash) AS right_password,
       password_hash = crypt('wrong', password_hash) AS wrong_password
FROM users ORDER BY email;
SELECT count(DISTINCT password_hash) AS different_hashes FROM users;
ROLLBACK;
```

```text
BEGIN
CREATE EXTENSION
CREATE TABLE
INSERT 0 2
       email       | method  | length | right_password | wrong_password
-------------------+---------+--------+----------------+----------------
 amira@example.com | $2a$10$ |     60 | t              | f
 ben@example.com   | $2a$10$ |     60 | t              | f
(2 rows)

 different_hashes
------------------
                2
(1 row)

ROLLBACK
```

Both have the same password, but different hashes. `gen_salt` adds a random value, the *salt*, to each. So identical passwords do not stand out, and precalculated tables are useless. The method, cost and salt are part of the stored text, and `crypt` reads them from there when checking.

> [!IMPORTANT]
> In practice, calculate the hash in the **application**, for example with `BCryptPasswordEncoder` or Argon2 from Spring Security. Otherwise, the password travels to the database in plain text and can appear in logs there. It also uses up computing time on the server that is hardest to scale. Better still, leave logging in to an identity provider.

## Encrypting individual columns

Some values must be readable again, such as a bank account number for a transfer. For these, hashing is not an option.

```sql
BEGIN;
CREATE EXTENSION pgcrypto;
CREATE TEMP TABLE accounts (owner text, iban_encrypted bytea);
INSERT INTO accounts VALUES ('Amira', pgp_sym_encrypt('GB33BUKB20201555555555', 'the-key'));
SELECT owner, length(iban_encrypted) > 60 AS longer, pgp_sym_decrypt(iban_encrypted, 'the-key') AS iban
FROM accounts;
SELECT pgp_sym_decrypt(iban_encrypted, 'another-key') FROM accounts;
ROLLBACK;
```

```text
BEGIN
CREATE EXTENSION
CREATE TABLE
INSERT 0 1
 owner | longer |          iban
-------+--------+------------------------
 Amira | t      | GB33BUKB20201555555555
(1 row)

ERROR:  Wrong key or corrupt data
ROLLBACK
```

This protects files and backups, but the key is part of the query. The server knows it for a moment, and it can end up in the log or in `pg_stat_activity`. If the key is stored in the same database, the encryption is worthless.

**In the application**, encryption is stronger: the server never sees the plain text or the key. The key is in a separate system, such as AWS KMS or HashiCorp Vault. The price is high, however:

| No longer possible | Partial remedy |
|---|---|
| `WHERE iban = ...` | A second column with an HMAC of the value |
| `LIKE`, ranges, sorting | None |
| Joins and aggregation on the value | None |
| Changing the key easily | Store the key's version in each row |

An **HMAC** is a hash with a secret key. The same value always gives the same result, so you can search for it and enforce uniqueness, without revealing the value:

```sql
BEGIN;
CREATE EXTENSION pgcrypto;
SELECT hmac('GB33BUKB20201555555555', 'search-key', 'sha256')
     = hmac('GB33BUKB20201555555555', 'search-key', 'sha256') AS hmac_is_equal,
       pgp_sym_encrypt('GB33BUKB20201555555555', 'the-key')
     = pgp_sym_encrypt('GB33BUKB20201555555555', 'the-key') AS encrypted_is_equal;
ROLLBACK;
```

```text
BEGIN
CREATE EXTENSION
 hmac_is_equal | encrypted_is_equal
---------------+--------------------
 t             | f
(1 row)

ROLLBACK
```

So encrypt only a few columns that really need it. For most data, TLS, disk encryption, few privileges and protected backups are the better investment.

### The best protection: not having the data

What you do not store cannot be stolen. Let a payment provider store card numbers, and keep only its reference. Delete personal data once it is no longer needed. Never copy production data to test systems without replacing names and addresses.

Under laws such as the GDPR, people can demand that their data be deleted. Plan for this in the design: personal data in few tables, a clear [concept for deletion](../13-data-modelling/07-history-auditing-and-soft-deletes.md), and a deadline after which backups expire.

## The places people forget

| Place | What is in it | Measure |
|---|---|---|
| Backups and dumps | Everything, outside all privileges | Encrypt, restrict access, delete old ones |
| Server log | Statements with values | Control `log_statement`, `log_min_duration_statement`. `log_parameter_max_length = 0` leaves out parameters |
| `pg_stat_statements` | Statement texts. Values in ordinary queries are replaced by `$1`, but not in commands such as `CREATE ROLE` | Restrict `pg_monitor` |
| Error messages | `DETAIL: Key (email)=(...) already exists` | Do not pass them on to users |
| Application log | SQL with parameters, in debug mode | Switch it off in production |
| Test databases | Copies of production | Anonymise |

## Auditing: who did what?

An audit log answers questions after the event: who changed this price? Who read the customer's data? PostgreSQL offers three levels:

| Means | Records | Suitable for |
|---|---|---|
| Server log (`log_connections`, `log_statement = 'ddl'`) | Logins, changes to the structure | Always |
| Trigger with a log table | Old and new contents of each row | Important tables |
| Extension `pgaudit` | Statements, including reading, per object | Legal requirements |

A trigger sees no `SELECT`. If reading has to be recorded, you need `pgaudit` or a log in the application. `pgaudit` is not part of PostgreSQL itself. It must be installed separately, and most cloud providers offer it.

### A log that the application cannot alter

[Module 16](../16-functions-procedures-and-triggers/04-triggers.md) built a log with a trigger. Without further measures, however, the application needs `INSERT` on the log table, and can forge entries. The solution combines everything from this module: another owner, no privileges and a `SECURITY DEFINER` function:

```mermaid
flowchart LR
    A["shop_app"] -->|"UPDATE (allowed)"| O["shop.orders"]
    O -->|fires| T["Trigger function<br/>SECURITY DEFINER<br/>runs as shop_owner"]
    T -->|INSERT| L["shop.audit_log"]
    A -.->|"no privileges"| L
    L -->|copied| X["Separate system"]
```

```sql
BEGIN;
SET LOCAL ROLE shop_owner;
CREATE TABLE shop.audit_log (
    log_id      bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    happened_at timestamptz NOT NULL DEFAULT now(),
    db_user     text NOT NULL,
    app_user    text,
    action      text NOT NULL,
    order_id    integer NOT NULL,
    old_row     jsonb,
    new_row     jsonb
);
CREATE FUNCTION shop.write_audit() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp AS $$
BEGIN
    INSERT INTO shop.audit_log (db_user, app_user, action, order_id, old_row, new_row)
    VALUES (session_user, current_setting('app.user_name', true), TG_OP,
            coalesce(NEW.order_id, OLD.order_id), to_jsonb(OLD), to_jsonb(NEW));
    RETURN NULL;
END $$;
CREATE TRIGGER orders_audit AFTER INSERT OR UPDATE OR DELETE ON shop.orders
FOR EACH ROW EXECUTE FUNCTION shop.write_audit();

RESET ROLE;
SET LOCAL SESSION AUTHORIZATION shop_app;
SET LOCAL app.user_name = 'amira';
UPDATE shop.orders SET total = 30 WHERE order_id = 1;
DELETE FROM shop.orders WHERE order_id = 2;

SAVEPOINT s;
DELETE FROM shop.audit_log;
ROLLBACK TO s;
ALTER TABLE shop.orders DISABLE TRIGGER orders_audit;
ROLLBACK TO s;

RESET SESSION AUTHORIZATION;
SELECT db_user, app_user, action, order_id, old_row ->> 'total' AS old, new_row ->> 'total' AS new
FROM shop.audit_log ORDER BY log_id;
ROLLBACK;
```

```text
BEGIN
SET
CREATE TABLE
CREATE FUNCTION
CREATE TRIGGER
RESET
SET
SET
UPDATE 1
DELETE 1
SAVEPOINT
ERROR:  permission denied for table audit_log
ROLLBACK
ERROR:  must be owner of table orders
ROLLBACK
RESET
 db_user  | app_user | action | order_id |  old  |  new
----------+----------+--------+----------+-------+-------
 shop_app | amira    | UPDATE |        1 | 34.50 | 30.00
 shop_app | amira    | DELETE |        2 | 12.99 |
(2 rows)

ROLLBACK
```

Both changes were recorded, although `shop_app` has no privileges for the log at all. It can neither delete the entries nor switch off the trigger. In the function, `current_user` would be `shop_owner`, so it records `session_user`.

### What it cannot do

- **`app_user` is information, and not proof.** The application sets it. Whoever takes over the application can enter any name. `db_user`, on the other hand, is reliable.
- **An owner or superuser can do anything**, including changing the log. Only a copy outside the database, which is out of their reach, protects against this. Send the server log to a separate system continuously.
- **If the change is rolled back**, so is the entry. The log shows changes, and not attempts. Failed attempts are in the server log.
- **The log itself contains personal data.** It needs restricted access and a deadline for deletion.
- **It grows.** [Partitions](../21-query-tuning/05-table-partitioning.md) by month make deletion easy.

### Recommended settings for the server log

```text
log_connections = 'all'
log_disconnections = on
log_statement = 'ddl'
log_line_prefix = '%m [%p] %u@%d %h '
```

This gives each line the time, process, role, database and address. `log_statement = 'all'` is rarely sensible: the log becomes enormous and contains sensitive values.

## A checklist

1. The database is only reachable from the private network.
2. `hostssl` on the server, `sslmode=verify-full` in the application.
3. The application's role is neither an owner nor a superuser. Migrations have their own.
4. No `trust` rule for network addresses, and no password in the repository.
5. Every query uses parameters.
6. Shared tables of several tenants have RLS, and a test checks it.
7. Disks and backups are encrypted, and access to backups is restricted.
8. Logins and DDL are logged, and the log leaves the server.
9. Security updates (the last part of the version number, such as 18.7) are installed promptly.
10. When a person leaves, their access ends on the same day.

## Differences in other databases

- **SQL Server** and **Oracle** have *Transparent Data Encryption* (TDE), which encrypts the database's files. PostgreSQL itself does not, so the disk is encrypted instead. Some commercial variants of PostgreSQL offer TDE.
- **SQL Server** also has *Always Encrypted*: the driver encrypts columns, and the server never sees the plain text.
- **MySQL** encrypts InnoDB tables with a key ring. Its built-in functions are `AES_ENCRYPT` and `SHA2`.
- **Auditing** is included in SQL Server and Oracle, and part of MySQL's commercial edition.

## Common mistakes

- **Encrypting users' passwords**, or using MD5 or SHA-256 for them.
- **`sslmode=require`**, believing that the server is verified.
- **The key next to the data**, in the same database or the same backup.
- **Considering disk encryption sufficient.**
- **Encrypting everything** and then being unable to search.
- **An audit log that the application itself can change.**
- **Unprotected backups**, a very common source of data leaks.

## Interview questions

<details>
<summary><strong>1. How do you store users' passwords?</strong></summary>

As a slow, salted hash with bcrypt, scrypt or Argon2, calculated in the application. Not encrypted, because then a key could restore them, and not with SHA-256, because billions of attempts per second are possible there. The cost factor is set so that one check takes about 100 to 300 ms, and it is increased over the years.

</details>

<details>
<summary><strong>2. What is the difference between sslmode=require and verify-full?</strong></summary>

Both encrypt. <code>require</code> does not check who is at the other end, so an attacker in between can present their own certificate. <code>verify-full</code> checks that a trusted authority issued the certificate, and that the name in it matches the server.

</details>

<details>
<summary><strong>3. The disk is encrypted. Is the data then protected against an SQL injection?</strong></summary>

No. Disk encryption protects against theft of the disk or an unprotected copy of it. To the running server, the data is in plain text, and so it is for every query, whoever sends it. Parameters and few privileges help against injection.

</details>

<details>
<summary><strong>4. How do you build an audit log that a compromised application cannot forge?</strong></summary>

The table belongs to another role, and the application has no privileges for it. A trigger with a <code>SECURITY DEFINER</code> function writes the entries. Because the application does not own the tables, it cannot switch off the trigger. Against administrators, only a copy in a separate system helps.

</details>

## Exercises

**1.** Name a suitable protection for each: (a) a laptop with a dump is stolen, (b) somebody records traffic in the data centre, (c) an administrator reads salaries, (d) a forgotten `WHERE` shows orders of another customer.

<details>
<summary>Show answer</summary>

(a) Encrypt the dump, or better, do not copy production data to laptops at all. (b) TLS. (c) Encryption in the application, with a key the administrator does not have. An audit log outside their reach at least makes it noticeable. (d) Row-level security.

</details>

**2.** A table stores `sha256(password)`. Two users have the same value in it. What does an attacker learn, and which property is missing?

<details>
<summary>Show answer</summary>

They have the same password. If it is found for one, it is known for the other. The salt is missing:

```sql
SELECT sha256('summer2025') = sha256('summer2025') AS same_password_same_hash;
```

```text
 same_password_same_hash
-------------------------
 t
(1 row)
```

In addition, the method is much too fast. Even with a salt, common passwords would be found within seconds.

</details>

**3.** Extend the audit log's query: for every changed order, show only the fields that differ between `old_row` and `new_row`. Use two JSON values as an example.

<details>
<summary>Show answer</summary>

```sql
WITH entry AS (
    SELECT '{"order_id": 1, "total": 34.50, "tenant_id": 1}'::jsonb AS old_row,
           '{"order_id": 1, "total": 30.00, "tenant_id": 1}'::jsonb AS new_row
)
SELECT o.key, o.value AS old, n.value AS new
FROM entry
CROSS JOIN LATERAL jsonb_each_text(old_row) AS o
JOIN LATERAL jsonb_each_text(new_row) AS n ON n.key = o.key
WHERE o.value IS DISTINCT FROM n.value;
```

```text
  key  |  old  |  new
-------+-------+-------
 total | 34.50 | 30.00
(1 row)
```

</details>

## Summary

- TLS protects the network, disk encryption a stolen disk, and only encryption in the application protects against the server's administrators.
- Use `sslmode=verify-full`. `require` does not check the server.
- Store passwords as a slow, salted hash, calculated in the application.
- Backups, logs and test copies contain the same data, and need the same protection.
- An audit log belongs to another role, is written by a `SECURITY DEFINER` trigger, and has a copy outside.

---

Previous: [Row-Level Security](03-row-level-security.md) | [Module 24 contents](README.md) | Next: [Server Configuration](../25-operations/01-server-configuration.md)
