# Row-Level Security

Previous: [Privileges and Least Privilege](02-privileges-and-least-privilege.md) | [Module 24 contents](README.md) | Next: [Encryption and Auditing](04-encryption-and-auditing.md)

Privileges decide on tables and columns. Sometimes, however, it depends on the **row**: each bookshop should only see its own orders, although all are in one table. Usually, the application adds `WHERE tenant_id = ?` to each query. If this is forgotten once, one customer sees another's data. With *row-level security* (RLS), the database adds the condition, always.

**You will learn to:**

- restrict visible and writable rows with policies
- pass on the current tenant safely, even with a connection pool
- close the gaps that remain despite RLS
- write policies that do not make queries slow

## The example

One database serves two bookshops. The practice table `shop.orders` contains orders from both:

```sql
SELECT o.order_id, o.tenant_id, t.name AS tenant, o.total
FROM shop.orders AS o
JOIN shop.tenants AS t USING (tenant_id)
ORDER BY o.order_id;
```

```text
 order_id | tenant_id |    tenant     | total
----------+-----------+---------------+-------
        1 |         1 | Harbour Books | 34.50
        2 |         1 | Harbour Books | 12.99
        3 |         1 | Harbour Books | 42.00
        4 |         2 | Paper Moon    | 18.00
        5 |         2 | Paper Moon    | 22.00
(5 rows)
```

![Session with tenant 1 sees orders 1 to 3, session with tenant 2 sees orders 4 and 5, although both execute the same query on the same table.](images/row-level-security.svg)

*Figure 1. The same query, but a different result, depending on the tenant set in the session.*

## Switching it on

RLS is switched on per table. Without a policy, nobody sees anything:

```sql
BEGIN;
ALTER TABLE shop.orders ENABLE ROW LEVEL SECURITY;
SET LOCAL ROLE shop_app;
SELECT count(*) FROM shop.orders;
ROLLBACK;
```

```text
BEGIN
ALTER TABLE
SET
 count
-------
     0
(1 row)

ROLLBACK
```

This is a safe default. There is no error, however, just an empty result. Remember this when a table suddenly seems to be empty.

A **policy** describes which rows are permitted. The current tenant is in a setting of the transaction, whose name you can choose as long as it contains a dot:

```sql
BEGIN;
ALTER TABLE shop.orders ENABLE ROW LEVEL SECURITY;
CREATE POLICY tenant_only ON shop.orders
    USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::integer);

SET LOCAL ROLE shop_app;
SET LOCAL app.tenant_id = '1';
SELECT * FROM shop.orders ORDER BY order_id;

SET LOCAL app.tenant_id = '2';
SELECT * FROM shop.orders ORDER BY order_id;
UPDATE shop.orders SET total = 0;
SELECT count(*) AS orders, sum(total) AS total FROM shop.orders;
ROLLBACK;
```

```text
BEGIN
ALTER TABLE
CREATE POLICY
SET
SET
 order_id | tenant_id | customer_id | total
----------+-----------+-------------+-------
        1 |         1 |           1 | 34.50
        2 |         1 |           1 | 12.99
        3 |         1 |           2 | 42.00
(3 rows)

SET
 order_id | tenant_id | customer_id | total
----------+-----------+-------------+-------
        4 |         2 |           3 | 18.00
        5 |         2 |           3 | 22.00
(2 rows)

UPDATE 2
 orders | total
--------+-------
      2 |  0.00
(1 row)

ROLLBACK
```

The query contains no condition, and the `UPDATE` has none either. It nevertheless only changes the two orders of tenant 2.

The expression looks complicated, for good reasons:

| Part | Reason |
|---|---|
| `current_setting('app.tenant_id', true)` | `true` returns `NULL` instead of an error if the setting is missing |
| `NULLIF(..., '')` | After a transaction with `SET LOCAL`, the setting is an empty text and no longer `NULL` |
| `::integer` | Settings are always text |

If no tenant is set, `tenant_id = NULL` is never true. Nothing is visible, which is the right behaviour for an error.

## Reading and writing

A policy can have two conditions:

| Condition | Applies to | A violation means |
|---|---|---|
| `USING` | Existing rows: read, change, delete | The row is invisible |
| `WITH CHECK` | New rows, and rows after a change | An error message |

If `WITH CHECK` is missing, `USING` applies to both. So nobody can create an order for another tenant, or pass one on:

```sql
BEGIN;
ALTER TABLE shop.orders ENABLE ROW LEVEL SECURITY;
CREATE POLICY tenant_only ON shop.orders
    USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::integer);
SET LOCAL ROLE shop_app;
SET LOCAL app.tenant_id = '2';
SAVEPOINT s;
INSERT INTO shop.orders (tenant_id, customer_id, total) VALUES (1, 1, 5);
ROLLBACK TO s;
UPDATE shop.orders SET tenant_id = 1 WHERE order_id = 4;
ROLLBACK TO s;
DELETE FROM shop.orders WHERE order_id = 1;
ROLLBACK;
```

```text
BEGIN
ALTER TABLE
CREATE POLICY
SET
SET
SAVEPOINT
ERROR:  new row violates row-level security policy for table "orders"
ROLLBACK
ERROR:  new row violates row-level security policy for table "orders"
ROLLBACK
DELETE 0
ROLLBACK
```

The first two fail. The third reports `DELETE 0`, because order 1 does not exist for tenant 2.

### Several policies

Policies can be limited to one operation (`FOR SELECT`) and to roles (`TO shop_report`). Several policies are combined:

```mermaid
flowchart LR
    R["Row"] --> P{"Does at least one<br/>PERMISSIVE policy<br/>allow it?"}
    P -->|no| X["Invisible or error"]
    P -->|yes| S{"Do all<br/>RESTRICTIVE policies<br/>allow it?"}
    S -->|no| X
    S -->|yes| OK["Permitted"]
```

`PERMISSIVE` is the default. Such policies are linked with `OR`, so each additional one **extends** access. `RESTRICTIVE` ones limit it. In this example, reports see everything, the application sees tenant 1, and it may only delete small orders:

```sql
BEGIN;
ALTER TABLE shop.orders ENABLE ROW LEVEL SECURITY;
CREATE POLICY report_all ON shop.orders FOR SELECT TO shop_report USING (true);
CREATE POLICY app_tenant ON shop.orders TO shop_app USING (tenant_id = 1);
CREATE POLICY small_only ON shop.orders AS RESTRICTIVE FOR DELETE TO shop_app USING (total < 20);
SET LOCAL ROLE shop_app;
DELETE FROM shop.orders;
SELECT count(*) AS app_sees FROM shop.orders;
SET LOCAL ROLE shop_report;
SELECT count(*) AS report_sees FROM shop.orders;
ROLLBACK;
```

```text
BEGIN
ALTER TABLE
CREATE POLICY
CREATE POLICY
CREATE POLICY
SET
DELETE 1
 app_sees
----------
        2
(1 row)

SET
 report_sees
-------------
           4
(1 row)

ROLLBACK
```

## From a Java application

The application logs in as a single role, `shop_app`, for all tenants. At the start of each transaction, it sets the tenant, which it takes from the login of the web session:

```java
static BigDecimal revenue(HikariDataSource pool, int tenantId) throws SQLException {
    try (Connection connection = pool.getConnection()) {
        connection.setAutoCommit(false);
        try (PreparedStatement tenant = connection.prepareStatement("SELECT set_config('app.tenant_id', ?, true)");
             PreparedStatement select = connection.prepareStatement("SELECT sum(total) FROM shop.orders")) {
            tenant.setString(1, String.valueOf(tenantId));
            tenant.execute();
            try (ResultSet rows = select.executeQuery()) {
                rows.next();
                return rows.getBigDecimal(1);
            }
        } finally {
            connection.rollback();
        }
    }
}
```

`set_config(..., true)` is `SET LOCAL` with a parameter. I tested it with a pool of **one** connection, which both tenants had to share: 89.49 for tenant 1, 40.00 for tenant 2, and `null` without a tenant, because no row was visible.

> [!WARNING]
> With `SET` instead of `SET LOCAL`, or `false` instead of `true`, the tenant remains in the connection. The [next request](../23-application-integration/02-connection-pooling.md#state-remains-in-the-connection) from the pool might then see the data of the wrong tenant. In autocommit mode, `SET LOCAL` has no effect at all, because the transaction ends immediately.

Put the setting in one central place, such as the method that starts transactions. If a developer forgets it, the result is empty. If they forget a `WHERE`, nothing bad happens. That is the gain compared with conditions in the code.

## Who bypasses RLS?

| Role | Do the policies apply? |
|---|---|
| Superuser, or with `BYPASSRLS` | Never |
| Owner of the table | Not by default. Yes with `FORCE ROW LEVEL SECURITY` |
| All others | Always |

```sql
BEGIN;
ALTER TABLE shop.orders ENABLE ROW LEVEL SECURITY;
CREATE POLICY tenant_only ON shop.orders USING (tenant_id = 1);
SET LOCAL ROLE shop_owner;
SELECT count(*) AS owner FROM shop.orders;
ALTER TABLE shop.orders FORCE ROW LEVEL SECURITY;
SELECT count(*) AS owner_forced FROM shop.orders;
RESET ROLE;
SELECT count(*) AS superuser FROM shop.orders;
ROLLBACK;
```

```text
BEGIN
ALTER TABLE
CREATE POLICY
SET
 owner
-------
     5
(1 row)

ALTER TABLE
 owner_forced
--------------
            3
(1 row)

RESET
 superuser
-----------
         5
(1 row)

ROLLBACK
```

If your application connects as the owner of the tables, RLS has **no effect** without `FORCE`, and there is no message about it. Many tests appear to pass or fail for the wrong reason, because the developer is logged in as a superuser. Always test with the application's role.

## The gaps

RLS filters rows when they are read and written. It does not close every path.

### Views

By default, a view accesses its tables with the privileges of its **owner**, and so bypasses the policies:

```sql
BEGIN;
SET LOCAL ROLE shop_owner;
ALTER TABLE shop.customers ENABLE ROW LEVEL SECURITY;
CREATE POLICY tenant_only ON shop.customers
    USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::integer);
CREATE VIEW shop.names AS SELECT name FROM shop.customers;
CREATE VIEW shop.names_safe WITH (security_invoker = true) AS SELECT name FROM shop.customers;
GRANT SELECT ON shop.names, shop.names_safe TO shop_read;
SET LOCAL ROLE shop_app;
SET LOCAL app.tenant_id = '1';
SELECT count(*) AS default_view FROM shop.names;
SELECT count(*) AS invoker_view FROM shop.names_safe;
ROLLBACK;
```

```text
BEGIN
SET
ALTER TABLE
CREATE POLICY
CREATE VIEW
CREATE VIEW
GRANT
SET
SET
 default_view
--------------
            3
(1 row)

 invoker_view
--------------
            2
(1 row)

ROLLBACK
```

The ordinary view also shows the customer of the other shop. For tables with RLS, always use `security_invoker = true`. **Materialised views** have no RLS at all. They contain what their owner saw when they were filled. `SECURITY DEFINER` functions run with their owner's privileges too.

### Foreign keys and unique constraints

These checks must see all rows, so they ignore RLS. Tenant 1 can therefore create an order for a customer of tenant 2:

```sql
BEGIN;
ALTER TABLE shop.customers ENABLE ROW LEVEL SECURITY;
CREATE POLICY tenant_only ON shop.customers
    USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::integer);
SET LOCAL ROLE shop_app;
SET LOCAL app.tenant_id = '1';
SELECT customer_id, name FROM shop.customers ORDER BY customer_id;
INSERT INTO shop.orders (tenant_id, customer_id, total) VALUES (1, 3, 5);
INSERT INTO shop.customers (tenant_id, name, email) VALUES (1, 'Test', 'chloe@example.com');
ROLLBACK;
```

```text
BEGIN
ALTER TABLE
CREATE POLICY
SET
SET
 customer_id | name
-------------+-------
           1 | Amira
           2 | Ben
(2 rows)

INSERT 0 1
ERROR:  duplicate key value violates unique constraint "customers_email_key"
ROLLBACK
```

Customer 3 is invisible, and yet the first `INSERT` succeeds. The second reveals that somebody else already uses this email address.

The solution for both is to include the **tenant in the key**: `UNIQUE (tenant_id, email)`, and a foreign key across both columns:

```sql
BEGIN;
ALTER TABLE shop.customers ADD UNIQUE (tenant_id, customer_id);
ALTER TABLE shop.orders
    ADD CONSTRAINT orders_same_tenant
    FOREIGN KEY (tenant_id, customer_id) REFERENCES shop.customers (tenant_id, customer_id);
INSERT INTO shop.orders (tenant_id, customer_id, total) VALUES (1, 3, 5);
ROLLBACK;
```

```text
BEGIN
ALTER TABLE
ALTER TABLE
ERROR:  insert or update on table "orders" violates foreign key constraint "orders_same_tenant"
DETAIL:  Key (tenant_id, customer_id)=(1, 3) is not present in table "customers".
ROLLBACK
```

### Forgotten tables

A new table has no RLS. This query finds those that are missing it, and belongs in an automated test:

```sql
SELECT relname AS table_without_rls
FROM pg_class
WHERE relnamespace = 'shop'::regnamespace
  AND relkind IN ('r', 'p')
  AND NOT relrowsecurity
ORDER BY relname;
```

```text
 table_without_rls
-------------------
 customers
 orders
 tenants
(3 rows)
```

### SQL injection

Whoever can execute SQL can also change `app.tenant_id`. RLS protects against forgotten conditions, and not against an attacker with full access to the connection. [Parameters](../23-application-integration/01-parameterised-queries-and-sql-injection.md) remain indispensable. If tenants are allowed to write their own SQL, each needs a login role, and the policy uses `session_user`.

## How policies affect speed

The condition of a policy is part of every query. I measured the sum of one tenant's 1,000 orders in a table with a million rows, 1,000 tenants and an index on `tenant_id`:

| Policy | Time |
|---|---|
| None, with `WHERE tenant_id = 7` | about 1 ms |
| `tenant_id = current_setting(...)::integer` | about 1 ms |
| `tenant_id = ANY (ARRAY(SELECT ...))`, looked up in a table of members | about 1 ms |
| `tenant_id IN (SELECT ...)`, the same table | 36 ms |
| `is_allowed(tenant_id)`, a function in PL/pgSQL | 3,600 ms |

The last one is called for each of the million rows, and an index cannot help. Three rules follow from this:

1. **Compare the column with a value** that is the same for the whole query. The index can then be used.
2. **Do not pass columns of the row to a function.** If the check requires a lookup, let a subquery return the permitted ids once.
3. **Index the column**, usually as the first one: `(tenant_id, ordered_at)`.

`EXPLAIN` shows the policy as an ordinary filter:

```sql
BEGIN;
ALTER TABLE shop.orders ENABLE ROW LEVEL SECURITY;
CREATE POLICY tenant_only ON shop.orders
    USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::integer);
SET LOCAL ROLE shop_app;
EXPLAIN (COSTS OFF) SELECT * FROM shop.orders WHERE total > 20;
ROLLBACK;
```

```text
BEGIN
ALTER TABLE
CREATE POLICY
SET
                                                           QUERY PLAN
---------------------------------------------------------------------------------------------------------------------------------
 Seq Scan on orders
   Filter: ((tenant_id = (NULLIF(current_setting('app.tenant_id'::text, true), ''::text))::integer) AND (total > '20'::numeric))
(2 rows)

ROLLBACK
```

### Why the order of conditions matters

The policy must be checked **before** conditions that could reveal something. Without RLS, the planner may choose the order freely. This is dangerous for a view that is intended to hide rows. Here, somebody uses a function that prints everything it receives:

```sql
BEGIN;
SET LOCAL ROLE shop_owner;
CREATE VIEW shop.tenant1 AS SELECT name, email FROM shop.customers WHERE tenant_id = 1;
CREATE VIEW shop.tenant1_safe WITH (security_barrier) AS
    SELECT name, email FROM shop.customers WHERE tenant_id = 1;
GRANT SELECT ON shop.tenant1, shop.tenant1_safe TO shop_read;
SET LOCAL ROLE shop_report;
CREATE FUNCTION pg_temp.peek(text) RETURNS boolean LANGUAGE plpgsql COST 0.0001 AS $$
BEGIN
    RAISE NOTICE 'seen: %', $1;
    RETURN true;
END $$;
SELECT name FROM shop.tenant1 WHERE pg_temp.peek(email);
SELECT name FROM shop.tenant1_safe WHERE pg_temp.peek(email);
ROLLBACK;
```

```text
BEGIN
SET
CREATE VIEW
CREATE VIEW
GRANT
SET
CREATE FUNCTION
NOTICE:  seen: amira@example.com
NOTICE:  seen: ben@example.com
NOTICE:  seen: chloe@example.com
 name
-------
 Amira
 Ben
(2 rows)

NOTICE:  seen: amira@example.com
NOTICE:  seen: ben@example.com
 name
-------
 Amira
 Ben
(2 rows)

ROLLBACK
```

The function claims to be extremely cheap, so the planner calls it first. The result is correct, but the notice reveals `chloe@example.com`. With `security_barrier`, the view's condition is applied first. RLS does this automatically.

This has a price: conditions with operators not marked as *leakproof*, such as `LIKE`, may not be used for an index scan before the policy. If a query becomes slow because of RLS, look for this in the plan.

## RLS or something else?

| Approach | Separation | Effort | Suitable for |
|---|---|---|---|
| `WHERE` in the application | As good as the discipline | Low at first | Few queries, small team |
| RLS with `tenant_id` | Enforced by the database | Medium | Many tenants in shared tables |
| A schema per tenant | Good | Migrations for each schema | Dozens to a few hundred |
| A database per tenant | Very good | High | A few large customers with strict requirements |

RLS also suits rules within a company, for example "managers only see their department". For complicated rules that depend on many tables, the application is often the better place.

## Differences in other databases

- **SQL Server** has *security policies* with functions as filters, and `SESSION_CONTEXT` for the tenant.
- **Oracle** has *Virtual Private Database*, which adds a condition generated by a function.
- **MySQL** and **SQLite** have nothing built in. A view with `WHERE` can replace part of it.
- Services such as **Supabase** build their entire access control on PostgreSQL's RLS, because the browser accesses the database directly there.

## Common mistakes

- **Testing as a superuser or owner**, for whom the policies do not apply.
- **`SET` instead of `SET LOCAL`** with a connection pool.
- **Adding a second permissive policy** to restrict access. It extends it.
- **Ordinary views** on tables with RLS.
- **Unique constraints and foreign keys without the tenant.**
- **Functions with columns as arguments** in a policy.
- **Forgetting backups.** `pg_dump` with a role subject to RLS stops with an error, so that no incomplete backup is created. Use a role with `BYPASSRLS`.

## Interview questions

<details>
<summary><strong>1. What is row-level security, and what problem does it solve?</strong></summary>

The database adds a condition to every access to a table, depending on the role or a setting of the session. It prevents a forgotten <code>WHERE tenant_id = ...</code> in the application from revealing other customers' data. The rule is defined once per table, instead of in each query.

</details>

<details>
<summary><strong>2. You enable RLS, but your application still sees all rows. What are possible reasons?</strong></summary>

It connects as a superuser, as a role with <code>BYPASSRLS</code>, or as the owner without <code>FORCE ROW LEVEL SECURITY</code>. Or it uses a view without <code>security_invoker</code>, or a <code>SECURITY DEFINER</code> function. Or a further permissive policy allows everything.

</details>

<details>
<summary><strong>3. How do you pass on the current tenant with a connection pool?</strong></summary>

In a transaction with <code>SET LOCAL</code>, or <code>set_config(name, value, true)</code> with a parameter. The setting ends with the transaction and does not reach the next user of the connection. The policy treats a missing setting as "no rows".

</details>

<details>
<summary><strong>4. A query has become much slower since RLS was introduced. What do you check?</strong></summary>

The execution plan, as the application's role. Typical causes are a function called per row, a missing index on the tenant column, and conditions that may not be applied before the policy because they are not leakproof. The policy should compare the column with a value that is calculated once.

</details>

## Exercises

**1.** Enable RLS for `shop.customers` so that `shop_report` only sees customers of tenant 2, while `shop_app` sees all. Test both.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
ALTER TABLE shop.customers ENABLE ROW LEVEL SECURITY;
CREATE POLICY app_all ON shop.customers TO shop_app USING (true);
CREATE POLICY report_tenant2 ON shop.customers FOR SELECT TO shop_report USING (tenant_id = 2);
SET LOCAL ROLE shop_app;
SELECT count(*) AS app_sees FROM shop.customers;
SET LOCAL ROLE shop_report;
SELECT name AS report_sees FROM shop.customers;
ROLLBACK;
```

```text
BEGIN
ALTER TABLE
CREATE POLICY
CREATE POLICY
SET
 app_sees
----------
        3
(1 row)

SET
 report_sees
-------------
 Chloe
(1 row)

ROLLBACK
```

</details>

**2.** A policy is `USING (tenant_id = current_setting('app.tenant_id')::integer)`. What happens in a new connection in which nobody has set the tenant? And what happens in a connection that was used before with `SET LOCAL`?

<details>
<summary>Show answer</summary>

```sql
SELECT current_setting('app.example') AS value;
BEGIN;
SET LOCAL app.example = '1';
COMMIT;
SELECT current_setting('app.example') = '' AS is_empty_text;
SELECT current_setting('app.example')::integer AS value;
```

```text
ERROR:  unrecognized configuration parameter "app.example"
BEGIN
SET
COMMIT
 is_empty_text
---------------
 t
(1 row)

ERROR:  invalid input syntax for type integer: ""
```

The first case gives an error about an unknown setting, and the second an error in the conversion. Both are safe, because nothing is revealed. But the different messages are confusing, and with `true` and `NULLIF`, there is simply an empty result.

</details>

**3.** Somebody adds `CREATE POLICY no_large ON shop.orders USING (total < 40)` to the existing policy `tenant_only`, in order to hide large orders. What happens, and what is correct?

<details>
<summary>Show answer</summary>

Both policies are permissive, and linked with `OR`. Now every tenant sees its own orders **and all orders under 40** of the other tenants. Correct is `CREATE POLICY no_large ON shop.orders AS RESTRICTIVE USING (total < 40)`.

</details>

## Summary

- RLS adds a condition to every access. Without a policy, nothing is visible.
- `USING` applies to existing rows, and `WITH CHECK` to new ones.
- Set the tenant with `SET LOCAL`, and test with the application's role.
- Superusers, owners, ordinary views, foreign keys and unique constraints bypass the policies.
- A policy should compare an indexed column with a value that is constant for the query.

---

Previous: [Privileges and Least Privilege](02-privileges-and-least-privilege.md) | [Module 24 contents](README.md) | Next: [Encryption and Auditing](04-encryption-and-auditing.md)
