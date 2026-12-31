# Triggers

Previous: [Stored Procedures](03-stored-procedures.md) | [Module 16 contents](README.md) | Next: [Where to Put Business Logic](05-where-to-put-business-logic.md)

A trigger is a function that the database calls by itself when something changes in a table. Nobody can forget it, and no program can bypass it. This is what makes triggers so valuable for audit logs and derived values. It is also what makes them unpopular: an innocent `UPDATE` sets something in motion that can be seen nowhere in the code.

**You will learn to:**

- write triggers before and after a change, per row and per statement
- build an audit log for any table
- keep a derived value in step with its source
- estimate the cost of triggers, and avoid the usual traps

## A first trigger

A trigger consists of two parts: a function with the return type `trigger`, and the trigger itself, which connects the function to a table and an event. This is the classic case, the time of the last change:

```sql
BEGIN;
CREATE TEMP TABLE articles (
    article_id int PRIMARY KEY,
    title      text NOT NULL,
    updated_at timestamptz NOT NULL DEFAULT '2025-01-01 00:00+00'
);
INSERT INTO articles (article_id, title) VALUES (1, 'Indexes'), (2, 'Views');

CREATE FUNCTION pg_temp.set_updated_at() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    NEW.updated_at := now();
    RETURN NEW;
END;
$$;

CREATE TRIGGER articles_set_updated_at
BEFORE UPDATE ON articles
FOR EACH ROW
WHEN (OLD.* IS DISTINCT FROM NEW.*)
EXECUTE FUNCTION pg_temp.set_updated_at();

UPDATE articles SET title = 'B-tree indexes' WHERE article_id = 1;
UPDATE articles SET title = title WHERE article_id = 2;
SELECT article_id, title, updated_at = now() AS just_updated FROM articles ORDER BY article_id;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 2
CREATE FUNCTION
CREATE TRIGGER
UPDATE 1
UPDATE 1
 article_id |     title      | just_updated
------------+----------------+--------------
          1 | B-tree indexes | t
          2 | Views          | f
(2 rows)

ROLLBACK
```

`NEW` is the row as it will be written, and `OLD` the row before. The condition after `WHEN` ensures that the trigger does not fire if nothing has really changed.

The function knows nothing about the table, so you can use it for all tables with a column `updated_at`.

## Before, after, row, statement

![First BEFORE triggers, then checks and writing for each row, and finally AFTER triggers.](images/trigger-order.svg)

*Figure 1. The sequence for an `UPDATE` that changes two rows.*

| Kind | Suitable for |
|---|---|
| `BEFORE ... FOR EACH ROW` | Changing or completing the row itself |
| `AFTER ... FOR EACH ROW` | Changing other tables because of this row |
| `AFTER ... FOR EACH STATEMENT` | One action for the whole statement. Efficient for many rows |
| `BEFORE ... FOR EACH STATEMENT` | Rare, for example to forbid an operation at certain times |
| `INSTEAD OF` | [Views](../15-views/02-updatable-views.md#instead-of-triggers) |

The return value matters for `BEFORE ... FOR EACH ROW`:

- `RETURN NEW` writes the row, including changes made to it.
- `RETURN OLD` is what you need in a `DELETE` trigger, since `NEW` is empty there.
- `RETURN NULL` **skips the row silently**. If you forget this, rows will disappear without an error.

For `AFTER` triggers, the value is ignored. `RETURN NULL` is customary. In an `INSTEAD OF` trigger, `RETURN NEW` (or `OLD` for a `DELETE`) reports that the row was changed. With `RETURN NULL`, it is not counted.

If a table has several triggers of the same kind, they fire in the **alphabetical order of their names**.

The function receives information through special variables: `TG_OP` (`INSERT`, `UPDATE`, `DELETE`), `TG_TABLE_NAME`, `TG_WHEN`, and `TG_ARGV` for arguments given in `CREATE TRIGGER`. With `UPDATE OF price`, a trigger fires only if the statement sets this column.

## An audit log for any table

[Module 13](../13-data-modelling/07-history-auditing-and-soft-deletes.md#audit-logs) described a log of all changes. Here it is:

```sql
BEGIN;
CREATE TABLE audit_log (
    audit_id   bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    changed_at timestamptz NOT NULL DEFAULT now(),
    changed_by text NOT NULL,
    table_name text NOT NULL,
    action     text NOT NULL,
    old_row    jsonb,
    new_row    jsonb
);

CREATE FUNCTION log_change() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    INSERT INTO audit_log (changed_by, table_name, action, old_row, new_row)
    VALUES (
        coalesce(nullif(current_setting('app.user_name', true), ''), session_user),
        TG_TABLE_NAME, TG_OP, to_jsonb(OLD), to_jsonb(NEW)
    );
    RETURN NULL;
END;
$$;

CREATE TRIGGER customers_audit
AFTER INSERT OR UPDATE OR DELETE ON customers
FOR EACH ROW EXECUTE FUNCTION log_change();

SET LOCAL app.user_name = 'marcus';
UPDATE customers SET city = 'Leeds' WHERE customer_id = 2;
INSERT INTO customers VALUES (50, 'Ivy', 'Stone', 'ivy@example.com', 'York', '2025-08-01');
DELETE FROM customers WHERE customer_id = 50;

\pset null '(null)'
SELECT audit_id, changed_by, action, old_row ->> 'city' AS old_city, new_row ->> 'city' AS new_city
FROM audit_log
ORDER BY audit_id;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
CREATE FUNCTION
CREATE TRIGGER
SET
UPDATE 1
INSERT 0 1
DELETE 1
Null display is "(null)".
 audit_id | changed_by | action | old_city | new_city
----------+------------+--------+----------+----------
        1 | marcus     | UPDATE | London   | Leeds
        2 | marcus     | INSERT | (null)   | York
        3 | marcus     | DELETE | York     | (null)
(3 rows)

ROLLBACK
```

- `to_jsonb(OLD)` turns any row into JSON, so one function is enough for all tables. For an `INSERT`, `OLD` is `NULL`, and for a `DELETE`, `NEW` is.
- The database knows only the user of the connection. The application passes on the real person with `SET LOCAL app.user_name = ...`, at the beginning of each transaction. Anyone who can run SQL can set this value, so it is information, and not proof.
- The entry is written in the **same transaction**. If the change is undone, so is the entry. A failed attempt leaves no trace.

[Module 24](../24-security/04-encryption-and-auditing.md#a-log-that-the-application-cannot-alter) shows how to protect the log against changes, and which ready-made extensions exist.

## Keeping a copy in step

`books.stock` is the sum of all `stock_movements`. So far, every program has to maintain both. A trigger can do this:

```sql
BEGIN;
CREATE FUNCTION apply_stock_movement() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    UPDATE books SET stock = stock + NEW.change WHERE book_id = NEW.book_id;
    RETURN NULL;
END;
$$;
CREATE TRIGGER stock_movements_apply
AFTER INSERT ON stock_movements
FOR EACH ROW EXECUTE FUNCTION apply_stock_movement();

INSERT INTO stock_movements (book_id, change, reason, moved_at) VALUES (5, 20, 'purchase', now());
SELECT stock FROM books WHERE book_id = 5;

INSERT INTO stock_movements (book_id, change, reason, moved_at) VALUES (5, -25, 'sale', now());
ROLLBACK;
```

```text
BEGIN
CREATE FUNCTION
CREATE TRIGGER
INSERT 0 1
 stock
-------
    20
(1 row)

ERROR:  new row for relation "books" violates check constraint "books_stock_check"
DETAIL:  Failing row contains (5, The Last Cartographer, 4, 14.50, 2018, -5).
CONTEXT:  SQL statement "UPDATE books SET stock = stock + NEW.change WHERE book_id = NEW.book_id"
PL/pgSQL function apply_stock_movement() line 3 at SQL statement
ROLLBACK
```

The second movement would have led to a negative stock. The check on `books` refused this, and with it the movement itself was undone.

The solution has gaps, which you must close or rule out:

- What about `UPDATE` and `DELETE` on `stock_movements`? Either handle them too, or forbid them. For a list of events, forbidding is right.
- Does another program still change `books.stock` directly? Then the change is counted twice.
- Many sales of the same book at the same time have to wait for each other, as all of them change the same row ([Module 22](../22-transactions-and-concurrency/05-row-level-locks.md#a-hot-row)).

And run the [comparison with the source](../13-data-modelling/05-denormalisation.md#finding-deviations) regularly all the same.

## What triggers cost

A row trigger calls its function for every row. I changed 200,000 rows and logged the old and new value of each:

| | Time |
|---|---|
| `UPDATE` without a trigger | 187 ms |
| With an `AFTER` trigger per row | 742 ms |
| With an `AFTER` trigger per statement | 472 ms |

A statement trigger can access all changed rows at once, through **transition tables**:

```sql
BEGIN;
CREATE TEMP TABLE price_log (book_id int, old_price numeric, new_price numeric);

CREATE FUNCTION log_prices() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    INSERT INTO price_log (book_id, old_price, new_price)
    SELECT n.book_id, o.price, n.price
    FROM new_rows AS n
    JOIN old_rows AS o ON o.book_id = n.book_id
    WHERE o.price <> n.price;
    RETURN NULL;
END;
$$;
CREATE TRIGGER books_log_prices
AFTER UPDATE ON books
REFERENCING OLD TABLE AS old_rows NEW TABLE AS new_rows
FOR EACH STATEMENT EXECUTE FUNCTION log_prices();

UPDATE books SET price = 15.00 WHERE price < 15;
SELECT * FROM price_log ORDER BY book_id;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
CREATE FUNCTION
CREATE TRIGGER
UPDATE 4
 book_id | old_price | new_price
---------+-----------+-----------
       1 |     12.99 |     15.00
       5 |     14.50 |     15.00
       8 |     12.99 |     15.00
      11 |      9.99 |     15.00
(4 rows)

ROLLBACK
```

One `INSERT` for all rows in place of one each. Choose this form if statements regularly change many rows.

## Rules at the end of the transaction

Some rules can be checked only once everything is in place, for example that each order has at least one item. A **constraint trigger** can be deferred until `COMMIT`:

```sql
BEGIN;
CREATE TABLE carts (cart_id int PRIMARY KEY);
CREATE TABLE cart_items (cart_id int REFERENCES carts, book_id int);

CREATE FUNCTION require_item() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM cart_items WHERE cart_id = NEW.cart_id) THEN
        RAISE EXCEPTION 'cart % has no items', NEW.cart_id;
    END IF;
    RETURN NULL;
END;
$$;
CREATE CONSTRAINT TRIGGER carts_require_item
AFTER INSERT ON carts
DEFERRABLE INITIALLY DEFERRED
FOR EACH ROW EXECUTE FUNCTION require_item();

INSERT INTO carts VALUES (1);
INSERT INTO cart_items VALUES (1, 4);
INSERT INTO carts VALUES (2);
COMMIT;
```

```text
BEGIN
CREATE TABLE
CREATE TABLE
CREATE FUNCTION
CREATE TRIGGER
INSERT 0 1
INSERT 0 1
INSERT 0 1
ERROR:  cart 2 has no items
CONTEXT:  PL/pgSQL function require_item() line 4 at RAISE
```

`COMMIT` was refused, as cart 2 is empty, and the whole transaction was undone, including the tables. The example covers only new carts. Deleting the last item would need a second trigger.

> [!WARNING]
> A trigger that checks *other rows* is not safe against simultaneous transactions. "At most three bookings per day", checked with `SELECT count(*)`, fails if two transactions each see only two bookings, and both add one. Real constraints do not have this problem. [Module 22](../22-transactions-and-concurrency/08-job-queues-and-advisory-locks.md#example-at-most-two-bookings-per-day) shows a solution with locks.

## Traps

**Triggers that call each other.** A trigger on table A changes B, whose trigger changes A. In the worst case, this ends with a "stack depth limit exceeded" error. The best protection is a `WHEN` condition that fires only on real changes.

```mermaid
flowchart LR
    U["UPDATE orders"] --> T1["Trigger 1:<br/>changes customers"]
    T1 --> T2["Trigger 2:<br/>writes audit log"]
    T1 --> T3["Trigger 3:<br/>changes orders"]
    T3 -.->|"fires again"| T1
```

**Slow or external actions.** A trigger runs within the transaction. If it calls a web service, all locks are held until the answer arrives. If the transaction is undone, the email has nevertheless been sent. Write a row to a table instead, which another process works through ([Module 23](../23-application-integration/05-listen-notify-and-the-outbox-pattern.md#the-outbox-pattern)).

**Bulk operations.** `COPY` fires triggers too. For a large import, you can switch a trigger off with `ALTER TABLE ... DISABLE TRIGGER`. But then you have to do its work yourself, and switch it on again. `TRUNCATE` does not fire `DELETE` triggers, but has a kind of its own.

**`INSERT ... ON CONFLICT`.** `BEFORE INSERT` triggers fire even if the row ends up being updated. Their side effects then occur although nothing was inserted.

**Invisible logic.** List the triggers of a table before you look for a mysterious error:

```sql
BEGIN;
CREATE FUNCTION do_nothing() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RETURN NULL; END; $$;
CREATE TRIGGER reviews_example AFTER INSERT OR DELETE ON reviews
FOR EACH ROW EXECUTE FUNCTION do_nothing();

SELECT trigger_name, event_manipulation AS event, action_timing AS timing, action_orientation AS level
FROM information_schema.triggers
WHERE event_object_table = 'reviews'
ORDER BY trigger_name, event;
ROLLBACK;
```

```text
BEGIN
CREATE FUNCTION
CREATE TRIGGER
  trigger_name   | event  | timing | level
-----------------+--------+--------+-------
 reviews_example | DELETE | AFTER  | ROW
 reviews_example | INSERT | AFTER  | ROW
(2 rows)

ROLLBACK
```

In psql, `\d reviews` shows them as well.

## When is a trigger right?

| Task | Recommendation |
|---|---|
| `updated_at` | Trigger, or the application, consistently |
| Audit log | Trigger |
| Value from the same row | [Generated column](../11-tables-and-constraints/06-identity-sequences-and-generated-columns.md#generated-columns) |
| Simple rule for a row | `CHECK` |
| Copy from another table | Trigger, if it cannot be avoided |
| Bridge during a [migration](../14-schema-migrations/03-expand-and-contract.md) | Trigger, for a limited time |
| Business process such as "after payment, ship" | Application or procedure |
| Sending emails, calling services | Never directly |

**Event triggers** are something different. They react to DDL, such as `CREATE TABLE` or `DROP TABLE`, for the whole database, and are used for administration.

## Differences in other databases

- **MySQL** has only row triggers, without transition tables, and no `INSTEAD OF`. The body is part of the trigger, and not a separate function.
- **SQL Server** has only statement triggers, with the tables `inserted` and `deleted`. Code that expects exactly one row is a common mistake there.
- **Oracle** has both, and compound triggers.
- **SQLite** has row triggers with simple SQL statements.

## Common mistakes

- **`RETURN NULL` in a `BEFORE` row trigger** by mistake.
- **Changing `NEW` in an `AFTER` trigger**, which has no effect.
- **A row trigger with an expensive query**, for updates of many rows.
- **Business processes as a chain of triggers.**
- **Calling external services from a trigger.**
- **Checking rules on several rows without considering concurrency.**
- **Never documenting triggers.**

## Interview questions

<details>
<summary><strong>1. What is the difference between <code>BEFORE</code> and <code>AFTER</code> triggers?</strong></summary>

A `BEFORE` row trigger runs before writing, and can change `NEW` or skip the row. An `AFTER` trigger runs once the statement has written its rows, sees the final state, and is suitable for changes to other tables. Its return value has no effect.

</details>

<details>
<summary><strong>2. What are the disadvantages of triggers?</strong></summary>

They are invisible in the application code, slow down each write, extend transactions and locks, can call each other, and are more difficult to test. They are therefore suitable for technical, general tasks such as audit logs, and less so for business processes.

</details>

<details>
<summary><strong>3. How would you implement an audit log?</strong></summary>

With an `AFTER INSERT OR UPDATE OR DELETE` row trigger that writes the table name, action, user, time, and old and new row as `jsonb` to a log. One function serves all tables. The application passes on the real user with `SET LOCAL`. For mass changes, transition tables are faster. The log is partitioned and protected against changes.

</details>

<details>
<summary><strong>4. Can a trigger guarantee that a team has at most five members?</strong></summary>

Not with a simple count, because simultaneous transactions do not see each other's uncommitted rows. The trigger first has to lock the row of the team, so that changes to the same team run one after another. An alternative is a numbered place from 1 to 5 with a unique constraint.

</details>

## Exercises

**1.** Write a trigger that stores the email of new or changed customers in lower case and without surrounding spaces.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE FUNCTION normalise_email() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    NEW.email := lower(trim(NEW.email));
    RETURN NEW;
END;
$$;
CREATE TRIGGER customers_normalise_email
BEFORE INSERT OR UPDATE OF email ON customers
FOR EACH ROW EXECUTE FUNCTION normalise_email();

UPDATE customers SET email = '  Asha.RAO@Example.com ' WHERE customer_id = 1;
SELECT '[' || email || ']' AS email FROM customers WHERE customer_id = 1;
ROLLBACK;
```

```text
BEGIN
CREATE FUNCTION
CREATE TRIGGER
UPDATE 1
         email
------------------------
 [asha.rao@example.com]
(1 row)

ROLLBACK
```

It has to be a `BEFORE` trigger, as the row itself is changed.

</details>

**2.** Prevent changes and deletions in `stock_movements`, so that movements can only be added.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE FUNCTION forbid_change() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% on % is not allowed', TG_OP, TG_TABLE_NAME;
END;
$$;
CREATE TRIGGER stock_movements_append_only
BEFORE UPDATE OR DELETE ON stock_movements
FOR EACH STATEMENT EXECUTE FUNCTION forbid_change();

DELETE FROM stock_movements WHERE book_id = 1;
ROLLBACK;
```

```text
BEGIN
CREATE FUNCTION
CREATE TRIGGER
ERROR:  DELETE on stock_movements is not allowed
CONTEXT:  PL/pgSQL function forbid_change() line 3 at RAISE
ROLLBACK
```

Here a statement trigger is enough. It fires even if no row is affected. In addition, revoke the rights to `UPDATE`, `DELETE` and `TRUNCATE` ([Module 24](../24-security/02-privileges-and-least-privilege.md)).

</details>

**3.** Change the audit trigger so that for an `UPDATE` it stores only the columns that have changed.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE TEMP TABLE change_log (book_id int, changes jsonb);
CREATE FUNCTION log_differences() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    INSERT INTO change_log
    SELECT NEW.book_id, jsonb_object_agg(n.key, n.value)
    FROM jsonb_each(to_jsonb(NEW)) AS n
    JOIN jsonb_each(to_jsonb(OLD)) AS o ON o.key = n.key
    WHERE n.value IS DISTINCT FROM o.value;
    RETURN NULL;
END;
$$;
CREATE TRIGGER books_log_differences
AFTER UPDATE ON books
FOR EACH ROW WHEN (OLD.* IS DISTINCT FROM NEW.*)
EXECUTE FUNCTION log_differences();

UPDATE books SET price = 13.50, stock = 41, title = title WHERE book_id = 1;
SELECT * FROM change_log;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
CREATE FUNCTION
CREATE TRIGGER
UPDATE 1
 book_id |            changes
---------+-------------------------------
       1 | {"price": 13.50, "stock": 41}
(1 row)

ROLLBACK
```

`title` was set, but has not changed, and is therefore missing.

</details>

## Summary

- A trigger connects a function to an event on a table, and runs in the same transaction.
- `BEFORE ... FOR EACH ROW` changes the row itself, and `AFTER` acts on other tables.
- For many rows, use statement triggers with transition tables.
- Audit logs, `updated_at` and transitional copies are good uses. Business processes and external calls are not.
- Rules over several rows need locks or real constraints.

---

Previous: [Stored Procedures](03-stored-procedures.md) | [Module 16 contents](README.md) | Next: [Where to Put Business Logic](05-where-to-put-business-logic.md)
