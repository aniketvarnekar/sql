# Where to Put Business Logic

Previous: [Triggers](04-triggers.md) | [Module 16 contents](README.md) | Next: [Querying JSONB](../17-json-and-text-search/01-querying-jsonb.md)

You can now program in the database. Should you? Some teams put everything into procedures, others forbid even foreign keys. Both extremes cause problems. This chapter offers a way of deciding for each rule individually, using a few questions.

**You will learn to:**

- assign rules to constraints, statements, functions or the application
- weigh the advantages and disadvantages of logic in the database
- recognise which rules an application cannot guarantee on its own
- version, test and deploy functions like other code

## Two extremes

**Everything in the application.** The database is only a store. Then a second service arrives, an import script, and a colleague with psql. None of them knows the rules. After two years, there are orders without customers and negative stock.

**Everything in the database.** Prices, emails, discounts and screen texts are in 400 procedures. Every change needs a migration. Few people can test it, and the database server, the most expensive and least scalable part of the system, does the work.

In between lies a simple principle:

> [!IMPORTANT]
> The database protects the **correctness of the data**. The application implements the **processes**. Work on large amounts of data takes place where the data is.

## Four levels

```mermaid
flowchart TD
    A["A rule"] --> B{"Must it hold for every row,<br/>whoever writes it?"}
    B -->|yes| C{"Can it be expressed<br/>as a constraint?"}
    C -->|yes| K["Constraint"]
    C -->|no| T["Trigger or procedure,<br/>with locks if necessary"]
    B -->|no| D{"Does it process<br/>many rows?"}
    D -->|yes| S["SQL statement or view,<br/>sent by the application"]
    D -->|no| P["Application"]
```

| Level | Examples |
|---|---|
| **Constraint** | Stock is never negative. An email is unique. An order belongs to an existing customer |
| **Trigger or procedure** | Audit log. Changes to several tables that must never occur separately |
| **SQL from the application** | Monthly revenue. Marking all overdue invoices |
| **Application** | Discount rules, permissions of the user interface, texts, emails, calls to other services |

## What the application cannot guarantee

The application checks whether an email address is still free, and then inserts it. Between these two steps, someone else can do the same:

```mermaid
sequenceDiagram
    participant A as Request A
    participant D as Database
    participant B as Request B
    A->>D: Does ivy@example.com exist?
    D-->>A: No
    B->>D: Does ivy@example.com exist?
    D-->>B: No
    A->>D: INSERT ivy@example.com
    B->>D: INSERT ivy@example.com
    Note over D: With UNIQUE: the second INSERT fails<br/>Without: two accounts
```

No amount of care in the code helps against this, as each request works correctly on its own. This applies to everything that concerns **several rows** or **several requests**: uniqueness, references, the last copy in stock, overlapping bookings.

The check in the application remains useful all the same. It gives the user a friendly message while typing. The constraint is the guarantee behind it. That is not duplicate work, but two different tasks.

## One rule, three places

An order may only be `shipped` if it was `pending` before. Where does this rule belong?

**In the application** as `if (order.getStatus().equals("pending"))` after a `SELECT`. Two employees can do this at the same time. The rule is not safe.

**In the statement**, which the application sends:

```sql
BEGIN;
UPDATE orders SET status = 'shipped' WHERE order_id = 14 AND status = 'pending' RETURNING order_id, status;
UPDATE orders SET status = 'shipped' WHERE order_id = 14 AND status = 'pending' RETURNING order_id, status;
ROLLBACK;
```

```text
BEGIN
 order_id | status
----------+---------
       14 | shipped
(1 row)

UPDATE 1
 order_id | status
----------+--------
(0 rows)

UPDATE 0
ROLLBACK
```

The second call changes nothing, and the application recognises this from the number of rows. This is safe, simple, and sufficient for most systems.

**In a trigger**, if several programs change the status and nobody may ever get around the rule. The permitted changes can then be data themselves:

```sql
BEGIN;
CREATE TABLE status_changes (from_status text, to_status text, PRIMARY KEY (from_status, to_status));
INSERT INTO status_changes VALUES
    ('pending', 'shipped'), ('pending', 'cancelled'), ('shipped', 'delivered');

CREATE FUNCTION check_status_change() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM status_changes WHERE from_status = OLD.status AND to_status = NEW.status
    ) THEN
        RAISE EXCEPTION 'order %: % to % is not allowed', NEW.order_id, OLD.status, NEW.status;
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER orders_check_status
BEFORE UPDATE OF status ON orders
FOR EACH ROW WHEN (OLD.status <> NEW.status)
EXECUTE FUNCTION check_status_change();

UPDATE orders SET status = 'shipped' WHERE order_id = 14;
UPDATE orders SET status = 'pending' WHERE order_id = 1;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 3
CREATE FUNCTION
CREATE TRIGGER
UPDATE 1
ERROR:  order 1: delivered to pending is not allowed
CONTEXT:  PL/pgSQL function check_status_change() line 6 at RAISE
ROLLBACK
```

Start with the statement. Move the rule down only if there is a reason for it.

## Advantages and disadvantages

| Logic in the database | |
|---|---|
| **For** | |
| Applies to every program | Imports, scripts and administrators too |
| Fewer round trips | An operation of 20 statements with 1 ms of network each spends 20 ms waiting |
| Close to the data | No need to transfer millions of rows |
| Fewer rights needed | The application can call `place_order`, but not change `books` |
| **Against** | |
| Harder to test and debug | Fewer tools than for Java, Python or TypeScript |
| Deployment | Every change is a migration, and old and new code must work with it |
| Scaling | Application servers are easy to add, a primary database is not |
| Knowledge | Fewer people in the team know PL/pgSQL |
| Dependence | Procedures can hardly be transferred to another database system |

The last point is often overrated. Hardly any project changes its database system. The first point *against* is the one felt every day.

### The network argument

Several statements can often be saved without a procedure. A [CTE with `RETURNING`](../08-subqueries-ctes-and-set-operations/05-common-table-expressions.md) writes to several tables at once, an array parameter replaces 100 single queries, and many drivers can send several statements together (*pipelining*). Check this first.

## Functions are code

If you have functions in the database, treat them like the rest of your code.

**Version.** The definition belongs in the repository. Never edit it only on the server. For [migrations](../14-schema-migrations/01-versioned-migrations.md), many tools have *repeatable* files. They contain `CREATE OR REPLACE FUNCTION`, and run again whenever they change. So Git shows the difference between two versions of a function, and not two complete copies in two files.

**Deploy compatibly.** During a deployment, old and new code call the same function. A new parameter with a default is not enough, because this creates a second function, and calls can become ambiguous. For larger changes, create `place_order_v2`, and remove the old one later, as in [expand and contract](../14-schema-migrations/03-expand-and-contract.md).

**Test.** The simplest form is a transaction that is undone at the end:

```sql
BEGIN;
CREATE FUNCTION shipping_cost(p_total numeric) RETURNS numeric
LANGUAGE sql IMMUTABLE
RETURN CASE WHEN p_total >= 50 THEN 0 ELSE 4.90 END;

DO $$
BEGIN
    ASSERT shipping_cost(49.99) = 4.90, 'below the limit';
    ASSERT shipping_cost(50) = 0, 'exactly at the limit';
    ASSERT shipping_cost(0) = 4.90, 'empty order';
    RAISE NOTICE 'all tests passed';
END;
$$;
ROLLBACK;
```

```text
BEGIN
CREATE FUNCTION
NOTICE:  all tests passed
DO
ROLLBACK
```

For larger collections, there is the extension pgTAP. The tests of the application should also run against a real PostgreSQL, and not against a substitute such as H2 or SQLite, which knows neither these functions nor many of the constraints.

**Monitor.** With `track_functions = 'pl'`, the view `pg_stat_user_functions` shows how often each function is called, and how long it takes.

## Typical decisions

| Rule or task | Place | Reason |
|---|---|---|
| Price is not negative | `CHECK` | Must always hold |
| No overlapping room bookings | [Exclusion constraint](../11-tables-and-constraints/05-exclusion-constraints.md) | Concerns several rows |
| Reducing stock | `UPDATE ... WHERE stock >= n` and `CHECK` | Safe against simultaneous orders |
| 10% discount in the first week of December | Application | Changes often, no danger to the data |
| Order total | View or function | One definition for everyone |
| Confirmation by email | Application, after the commit | External service |
| Recording changes to salaries | Trigger | Nobody may bypass it |
| Deleting old sessions | Procedure or scheduled statement | Work on many rows |
| Format of a phone number | Application, and a simple `CHECK` | Friendly message, rough protection |

## Differences in other databases

In the world of **Oracle** and **SQL Server**, extensive logic in procedures is traditional, and there are good tools for it. In the world of **MySQL** and of web frameworks, logic is usually kept in the application. **PostgreSQL** is well suited to both. The habits of your team matter more than the capabilities of the system.

## Common mistakes

- **Relying only on checks in the application** for uniqueness or references.
- **Fetching all rows** to add them up in the application.
- **Frequently changing business rules in triggers.**
- **Functions that exist only on the server**, and not in the repository.
- **The same rule in three places**, with three slightly different versions.
- **Principle in place of consideration**: "never logic in the database", or "always".

## Interview questions

<details>
<summary><strong>1. Should business logic be in the database or in the application?</strong></summary>

That depends on the rule. Rules for the correctness of the data belong in the database, preferably as constraints, because only there do they apply to all programs and simultaneous requests. Processes, frequently changing rules and external services belong in the application. Calculations on many rows are done by SQL, which the application sends.

</details>

<details>
<summary><strong>2. The application already validates all input. Why are constraints still necessary?</strong></summary>

Because there are other ways to the data, because code has bugs, and because two simultaneous requests can each pass the check, and together violate the rule. The constraint is the only check that cannot be bypassed. The validation in the application is there for good error messages.

</details>

<details>
<summary><strong>3. What are arguments for a stored procedure?</strong></summary>

Many statements with network round trips in between, long jobs with commits in portions, one operation used by several programs, or an application that should have few rights. Arguments against are testing, deployment, knowledge in the team, and load on the database server.

</details>

<details>
<summary><strong>4. How do you version and test functions in the database?</strong></summary>

As files in the repository, applied by the migration tool, ideally as repeatable migrations. Tests run against a real PostgreSQL in a transaction that is rolled back, with `ASSERT`, pgTAP or the test framework of the application. For incompatible changes, a second version exists for a while.

</details>

## Exercises

**1.** Assign each rule to a place: (a) a review has between 1 and 5 stars, (b) only customers who have bought the book may review it, (c) offensive words are replaced, (d) the average rating is shown on the page of the book.

<details>
<summary>Show answer</summary>

- (a) `CHECK (rating BETWEEN 1 AND 5)`.
- (b) In the application or in the statement, such as `INSERT ... SELECT ... WHERE EXISTS (...)`. If it must be guaranteed, a trigger. A purchase does not disappear, so concurrency is not a great danger here.
- (c) Application. The rules change often.
- (d) A query or a view, and for a large shop a [materialised view](../15-views/03-materialised-views.md).

</details>

**2.** Write rule (b) as a single `INSERT` for customer 1 and book 3, and for customer 1 and book 9. How does the application recognise a refusal?

<details>
<summary>Show answer</summary>

```sql
BEGIN;
DELETE FROM reviews WHERE customer_id = 1 AND book_id IN (3, 9);

PREPARE add_review (int, int, int) AS
INSERT INTO reviews (customer_id, book_id, rating, created_on)
SELECT $1, $2, $3, date '2025-08-01'
WHERE EXISTS (
    SELECT 1
    FROM orders AS o
    JOIN order_items AS oi ON oi.order_id = o.order_id
    WHERE o.customer_id = $1 AND oi.book_id = $2 AND o.status <> 'cancelled'
);
EXECUTE add_review (1, 3, 5);
EXECUTE add_review (1, 9, 5);
ROLLBACK;
```

```text
BEGIN
DELETE 0
PREPARE
INSERT 0 1
INSERT 0 0
ROLLBACK
```

`INSERT 0 1` means that one row was inserted, and `INSERT 0 0` that none was. Drivers return this number.

</details>

**3.** An application loads all orders of the year to calculate the revenue per month. This takes 40 seconds. A colleague suggests a stored procedure. What do you suggest?

<details>
<summary>Show answer</summary>

A single query with `GROUP BY`, sent by the application. The time is lost in transferring and creating millions of objects, and not in the location of the code. A procedure would bring no further advantage. If the query itself is too slow, check indexes, and then a materialised view.

</details>

## Summary

- The database protects the correctness of the data, and the application implements the processes.
- Use the simplest level that is sufficient: constraint, statement, function or trigger.
- Uniqueness, references and simultaneous changes cannot be guaranteed by the application alone.
- Work on many rows belongs in SQL, but not necessarily in a procedure.
- Functions are code: in the repository, tested, and deployed compatibly.

---

Previous: [Triggers](04-triggers.md) | [Module 16 contents](README.md) | Next: [Querying JSONB](../17-json-and-text-search/01-querying-jsonb.md)
