# Partial and Expression Indexes

Previous: [Covering Indexes and Index-Only Scans](03-covering-indexes-and-index-only-scans.md) | [Module 19 contents](README.md) | Next: [GIN Indexes](05-gin-indexes.md)

An index does not have to contain every row, and it does not have to contain a column. It can be limited to the one per cent of rows that you really search for. And it can store the result of a calculation, such as the email address in lower case. Both variants are inconspicuous, and solve problems that no ordinary index can solve.

**You will learn to:**

- index only a part of a table
- enforce rules such as "only one active subscription per customer"
- make conditions with functions fast
- avoid the traps with parameters, volatile functions and `LIKE`

## Partial indexes

1% of the orders are pending. These are the ones the warehouse asks for every few seconds. An index with a `WHERE` clause contains only them:

```sql
BEGIN;
CREATE INDEX orders_status_idx ON large.orders (status);
CREATE INDEX orders_pending_idx ON large.orders (ordered_at) WHERE status = 'pending';
SELECT pg_size_pretty(pg_relation_size('large.orders_status_idx')) AS complete,
       pg_size_pretty(pg_relation_size('large.orders_pending_idx')) AS partial;

EXPLAIN (COSTS OFF)
SELECT * FROM large.orders WHERE status = 'pending' ORDER BY ordered_at LIMIT 20;
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
CREATE INDEX
 complete | partial
----------+---------
 6904 kB  | 240 kB
(1 row)

                     QUERY PLAN
-----------------------------------------------------
 Limit
   ->  Index Scan using orders_pending_idx on orders
(2 rows)

ROLLBACK
```

The partial index is much smaller, and even does more: it is sorted by date. A new order that is not pending does not touch it.

Typical uses:

| Situation | Index |
|---|---|
| Queue with open tasks | `(created_at) WHERE processed_at IS NULL` |
| Soft deletion | `(email) WHERE deleted_at IS NULL` |
| Rare exceptions | `(order_id) WHERE status = 'failed'` |
| Column that is mostly `NULL` | `(coupon_code) WHERE coupon_code IS NOT NULL` |

### The query must match

PostgreSQL uses a partial index only if it can be certain that the query needs no other rows. The condition must follow from the `WHERE` of the query:

```sql
BEGIN;
CREATE INDEX ON large.orders (ordered_at) WHERE status = 'pending';
EXPLAIN (COSTS OFF) SELECT * FROM large.orders WHERE status = 'pending' AND ordered_at > '2025-10-01';
EXPLAIN (COSTS OFF) SELECT * FROM large.orders WHERE ordered_at > '2025-10-01';
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
                                   QUERY PLAN
---------------------------------------------------------------------------------
 Index Scan using orders_ordered_at_idx on orders
   Index Cond: (ordered_at > '2025-10-01 00:00:00+00'::timestamp with time zone)
(2 rows)

                                 QUERY PLAN
-----------------------------------------------------------------------------
 Seq Scan on orders
   Filter: (ordered_at > '2025-10-01 00:00:00+00'::timestamp with time zone)
(2 rows)

ROLLBACK
```

> [!WARNING]
> Be careful with parameters. With `WHERE status = $1`, PostgreSQL does not know when planning in general whether `$1` is `'pending'`. If it uses a *generic plan* for a prepared statement, that is, one plan for all values ([Module 20](../20-query-planner/01-how-the-planner-works.md#custom-and-generic-plans)), it cannot consider the index. Write the fixed value directly in the query: `WHERE status = 'pending' AND customer_id = $1`.

```sql
BEGIN;
CREATE INDEX ON large.orders (ordered_at) WHERE status = 'pending';
SET LOCAL plan_cache_mode = force_generic_plan;
PREPARE by_status (text) AS SELECT * FROM large.orders WHERE status = $1 ORDER BY ordered_at LIMIT 20;
EXPLAIN (COSTS OFF) EXECUTE by_status('pending');
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
SET
PREPARE
             QUERY PLAN
-------------------------------------
 Limit
   ->  Sort
         Sort Key: ordered_at
         ->  Seq Scan on orders
               Filter: (status = $1)
(5 rows)

ROLLBACK
```

### Rules for a part of the rows

A partial unique index enforces a rule that a `UNIQUE` constraint cannot express. Each customer may have any number of old subscriptions, but only one active one:

```sql
CREATE TEMP TABLE subscriptions (customer_id int, plan text, ended_on date);
CREATE UNIQUE INDEX one_active_subscription ON subscriptions (customer_id) WHERE ended_on IS NULL;

INSERT INTO subscriptions VALUES (1, 'basic', '2024-12-31'), (1, 'basic', '2025-06-30'), (1, 'pro', NULL);
INSERT INTO subscriptions VALUES (1, 'team', NULL);
```

```text
CREATE TABLE
CREATE INDEX
INSERT 0 3
ERROR:  duplicate key value violates unique constraint "one_active_subscription"
DETAIL:  Key (customer_id)=(1) already exists.
```

This rule also holds when two requests arrive at the same time. A check in the application could not guarantee this.

## Expression indexes

[Module 3](../03-data-types/02-text-and-collations.md) already showed the problem: an ordinary index on a column does not help with `lower(...)` around this column. An index on the expression does:

```sql
BEGIN;
CREATE INDEX ON large.customers (email);
EXPLAIN (COSTS OFF) SELECT * FROM large.customers WHERE lower(email) = 'user500@example.com';

CREATE UNIQUE INDEX ON large.customers (lower(email));
EXPLAIN (COSTS OFF) SELECT * FROM large.customers WHERE lower(email) = 'user500@example.com';
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
                       QUERY PLAN
--------------------------------------------------------
 Seq Scan on customers
   Filter: (lower(email) = 'user500@example.com'::text)
(2 rows)

CREATE INDEX
                         QUERY PLAN
------------------------------------------------------------
 Index Scan using customers_lower_idx on customers
   Index Cond: (lower(email) = 'user500@example.com'::text)
(2 rows)

ROLLBACK
```

The result of `lower` is calculated when writing, and stored in the index. When searching, nothing has to be calculated for the rows. The unique variant also prevents two accounts whose addresses differ only in upper and lower case.

The rules:

- **The query must contain the same expression.** `upper(email)` does not use an index on `lower(email)`.
- **An expression needs double brackets**, except for a simple function call: `((price * quantity))`.
- **After creating it, run `ANALYZE`.** PostgreSQL collects separate statistics for the expression. Without them, it can only guess the number of matches.
- **Each write executes the function.** Slow functions make inserting slow.

### Only IMMUTABLE

The expression must always return the same result for the same input, or the index would become wrong. This is why the obvious solution for "all orders of a day" fails:

```sql
BEGIN;
CREATE INDEX ON large.orders ((ordered_at::date));
ROLLBACK;

BEGIN;
CREATE INDEX ON large.orders (((ordered_at AT TIME ZONE 'UTC')::date));
EXPLAIN (COSTS OFF)
SELECT * FROM large.orders WHERE (ordered_at AT TIME ZONE 'UTC')::date = '2024-06-01';
ROLLBACK;
```

```text
BEGIN
ERROR:  functions in index expression must be marked IMMUTABLE
ROLLBACK
BEGIN
CREATE INDEX
                                        QUERY PLAN
------------------------------------------------------------------------------------------
 Bitmap Heap Scan on orders
   Recheck Cond: (((ordered_at AT TIME ZONE 'UTC'::text))::date = '2024-06-01'::date)
   ->  Bitmap Index Scan on orders_timezone_idx
         Index Cond: (((ordered_at AT TIME ZONE 'UTC'::text))::date = '2024-06-01'::date)
(4 rows)

ROLLBACK
```

To which day a `timestamptz` belongs depends on the time zone of the session. With a fixed time zone, the result is unambiguous. Usually, however, a range is the better solution, because an ordinary index on `ordered_at` is then enough: `ordered_at >= '2024-06-01' AND ordered_at < '2024-06-02'`.

[Module 16](../16-functions-procedures-and-triggers/01-sql-functions.md) covers volatility. Do not declare a function as `IMMUTABLE` only to be able to index it, if it is not.

### Expression or generated column?

| | Expression index | Generated column (`STORED`) with an index |
|---|---|---|
| Query | Must repeat the expression exactly | Uses the name of the column |
| Space in the table | None | One value per row |
| Creating it on a large table | `CREATE INDEX CONCURRENTLY` | Rewrites the table under a lock |
| Value visible | No | Yes |

An index on a *virtual* generated column is not yet possible in version 18.

For `jsonb`, both are popular: `CREATE INDEX ON products ((attributes ->> 'supplier'))`. [Module 17](../17-json-and-text-search/03-modelling-and-indexing-jsonb.md#indexes) compares the options.

## LIKE and operator classes

A search for the beginning of a text should be ideal for a sorted index. Nevertheless, this does not work:

```sql
BEGIN;
CREATE INDEX ON large.customers (email);
EXPLAIN (COSTS OFF) SELECT * FROM large.customers WHERE email LIKE 'user500%';

CREATE INDEX ON large.customers (email text_pattern_ops);
EXPLAIN (COSTS OFF) SELECT * FROM large.customers WHERE email LIKE 'user500%';
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
              QUERY PLAN
---------------------------------------
 Seq Scan on customers
   Filter: (email ~~ 'user500%'::text)
(2 rows)

CREATE INDEX
                                  QUERY PLAN
------------------------------------------------------------------------------
 Index Scan using customers_email_idx1 on customers
   Index Cond: ((email ~>=~ 'user500'::text) AND (email ~<~ 'user501'::text))
   Filter: (email ~~ 'user500%'::text)
(3 rows)

ROLLBACK
```

The reason is the sort order of the language. In many collations, characters such as hyphens are partly ignored, so the texts with the same beginning are not necessarily next to each other. The **operator class** `text_pattern_ops` sorts by individual characters. It serves `LIKE 'abc%'` and `=`, but not `<`, `>` and `ORDER BY`. A column with the collation `"C"` needs no special class.

An operator class determines how an index works with a type. You will meet others with [GIN](05-gin-indexes.md) and GiST, for example `jsonb_path_ops` and `gin_trgm_ops`.

## Combining

Everything from the last three chapters can be combined:

```text
CREATE UNIQUE INDEX customers_active_email_idx
ON customers (lower(email))
INCLUDE (customer_id)
WHERE deleted_at IS NULL;
```

This index is unique regardless of case, applies only to accounts that have not been deleted, and answers the login query without reading the table.

```mermaid
flowchart TD
    A["Which rows are<br/>searched for?"] -->|"always the same small part"| B["WHERE in the index"]
    A -->|"all"| C["Complete index"]
    B --> D{"Column inside a<br/>function?"}
    C --> D
    D -->|yes| E["Index on the expression"]
    D -->|no| F["Index on the column"]
```

## Differences in other databases

| | Partial index | Expression index |
|---|---|---|
| PostgreSQL | Yes | Yes |
| SQL Server | Yes (*filtered index*), simple conditions | Through a computed column |
| MySQL | No. A trick is an expression that returns `NULL` | Yes, from version 8.0.13 |
| Oracle | Through an expression that returns `NULL` | Yes (*function-based index*) |
| SQLite | Yes | Yes |

## Common mistakes

- **A parameter for the value of a partial index.**
- **The expression in the query differs from the one in the index**, for example through a different time zone.
- **A partial index for a condition that applies to most rows.** It saves nothing.
- **`now()` in the condition of an index.** Not allowed, as the result changes.
- **Forgetting `ANALYZE` after creating an expression index.**

## Interview questions

<details>
<summary><strong>1. When do you use a partial index?</strong></summary>

If queries always look for the same small part of a table, such as open tasks or accounts that have not been deleted. It is smaller, stays in memory more easily, and is only changed for these rows. As a unique index, it can enforce a rule for a part of the rows.

</details>

<details>
<summary><strong>2. The query <code>WHERE lower(email) = ?</code> is slow, although <code>email</code> is indexed. Why, and what can be done?</strong></summary>

The index contains the original values, sorted differently. The function would have to be calculated for each row. The solution is an index on `lower(email)`. Alternatives are to store the address in lower case, or to use a case-insensitive collation or the type `citext`.

</details>

<details>
<summary><strong>3. Why does an expression in an index have to be <code>IMMUTABLE</code>?</strong></summary>

The result is stored in the index. If the function returned something different later, for example because of another time zone, the search would no longer find existing rows. PostgreSQL therefore only accepts functions that promise always to return the same value for the same input.

</details>

<details>
<summary><strong>4. How do you ensure that each user has at most one default address?</strong></summary>

With a partial unique index: `CREATE UNIQUE INDEX ON addresses (user_id) WHERE is_default`. The database guarantees it even with simultaneous requests. When changing the default address, first remove the old mark and then set the new one, in the same transaction.

</details>

## Exercises

**1.** A table `jobs` has 50 million completed tasks and some 1,000 open ones. The query is: `SELECT * FROM jobs WHERE finished_at IS NULL AND priority >= 5 ORDER BY priority DESC, created_at LIMIT 10`. Which index do you create?

<details>
<summary>Show answer</summary>

`CREATE INDEX ON jobs (priority DESC, created_at) WHERE finished_at IS NULL`. It contains only the 1,000 open tasks, exactly in the order required.

</details>

**2.** Create an index that makes `WHERE attributes ->> 'supplier' = 'S17'` on `large.products` fast, and check it.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE INDEX ON large.products ((attributes ->> 'supplier'));
ANALYZE large.products;
EXPLAIN (COSTS OFF) SELECT * FROM large.products WHERE attributes ->> 'supplier' = 'S17';
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
ANALYZE
                              QUERY PLAN
-----------------------------------------------------------------------
 Bitmap Heap Scan on products
   Recheck Cond: ((attributes ->> 'supplier'::text) = 'S17'::text)
   ->  Bitmap Index Scan on products_expr_idx
         Index Cond: ((attributes ->> 'supplier'::text) = 'S17'::text)
(4 rows)

ROLLBACK
```

</details>

**3.** Ensure in a temporary table that there is only one row per combination of `book_id` and `customer_id`, but only for reviews that have not been withdrawn (`withdrawn_at IS NULL`). Test it.

<details>
<summary>Show answer</summary>

```sql
CREATE TEMP TABLE reviews_demo (book_id int, customer_id int, rating int, withdrawn_at timestamptz);
CREATE UNIQUE INDEX one_valid_review ON reviews_demo (book_id, customer_id) WHERE withdrawn_at IS NULL;

INSERT INTO reviews_demo VALUES (1, 1, 2, '2025-05-01');
INSERT INTO reviews_demo VALUES (1, 1, 5, NULL);
INSERT INTO reviews_demo VALUES (1, 1, 4, NULL);
```

```text
CREATE TABLE
CREATE INDEX
INSERT 0 1
INSERT 0 1
ERROR:  duplicate key value violates unique constraint "one_valid_review"
DETAIL:  Key (book_id, customer_id)=(1, 1) already exists.
```

</details>

## Summary

- A partial index contains only the rows that satisfy its `WHERE` condition. It is small, and can enforce rules for these rows.
- The query must contain the condition recognisably, and not as a parameter.
- An expression index stores the result of a calculation. The query must use the same expression.
- Only `IMMUTABLE` functions are allowed. Watch out for time zones.
- For `LIKE 'abc%'`, you usually need `text_pattern_ops`.

---

Previous: [Covering Indexes and Index-Only Scans](03-covering-indexes-and-index-only-scans.md) | [Module 19 contents](README.md) | Next: [GIN Indexes](05-gin-indexes.md)
