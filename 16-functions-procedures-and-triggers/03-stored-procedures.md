# Stored Procedures

Previous: [PL/pgSQL Fundamentals](02-plpgsql-fundamentals.md) | [Module 16 contents](README.md) | Next: [Triggers](04-triggers.md)

A procedure looks almost like a function. It is called with `CALL`, and does something in place of calculating something. The important difference is less obvious: a procedure may end transactions. This makes it the right tool for long jobs that work in portions. Many programs also use procedures to offer a complete operation, such as "place an order", as a single call.

**You will learn to:**

- distinguish between procedures and functions
- combine several changes into one operation that succeeds or fails as a whole
- commit after each portion of a long job
- know the situations in which `COMMIT` is not allowed

## Function or procedure?

| | Function | Procedure |
|---|---|---|
| Call | `SELECT f(...)`, anywhere in a query | `CALL p(...)`, on its own |
| Result | Required: value, row or table | Optional, through `OUT` parameters |
| Transaction control | Not allowed | `COMMIT` and `ROLLBACK` possible |
| Available since | Always | Version 11 |
| Purpose | Calculating and reading | Carrying out operations and jobs |

In older projects, you will find functions with `RETURNS void` for operations. This works, too, as long as no `COMMIT` is needed.

## One operation, one call

An order concerns four tables: check and reduce the stock, create the order and its item, and record the movement. As a procedure:

```sql
BEGIN;
CREATE PROCEDURE place_order(p_customer_id int, p_book_id int, p_quantity int, OUT p_total numeric)
LANGUAGE plpgsql AS $$
DECLARE
    v_price    numeric;
    v_order_id int;
BEGIN
    UPDATE books
    SET stock = stock - p_quantity
    WHERE book_id = p_book_id AND stock >= p_quantity
    RETURNING price INTO v_price;

    IF NOT FOUND THEN
        RAISE EXCEPTION 'book % does not exist, or there are fewer than % copies', p_book_id, p_quantity
            USING ERRCODE = 'BK002';
    END IF;

    INSERT INTO orders (customer_id, ordered_at, status)
    VALUES (p_customer_id, now(), 'pending')
    RETURNING order_id INTO v_order_id;

    INSERT INTO order_items (order_id, book_id, quantity, unit_price)
    VALUES (v_order_id, p_book_id, p_quantity, v_price);

    INSERT INTO stock_movements (book_id, order_id, change, reason, moved_at)
    VALUES (p_book_id, v_order_id, -p_quantity, 'sale', now());

    p_total := v_price * p_quantity;
END;
$$;

CALL place_order(1, 2, 3, NULL);
SELECT stock FROM books WHERE book_id = 2;
SELECT count(*) AS orders FROM orders WHERE customer_id = 1;

CALL place_order(1, 5, 1, NULL);
ROLLBACK;
```

```text
BEGIN
CREATE PROCEDURE
 p_total
---------
  103.50
(1 row)

 stock
-------
    22
(1 row)

 orders
--------
      4
(1 row)

ERROR:  book 5 does not exist, or there are fewer than 1 copies
CONTEXT:  PL/pgSQL function place_order(integer,integer,integer) line 12 at RAISE
ROLLBACK
```

Three points are worth copying:

- **The check is part of the change.** `UPDATE ... WHERE stock >= p_quantity` checks and reduces in one step. If you read the stock first and change it afterwards, two simultaneous orders could both get the last copy ([Module 22](../22-transactions-and-concurrency/04-read-anomalies-and-write-skew.md#lost-update)).
- **An error undoes everything.** If the last `INSERT` fails, the stock is restored as well.
- **There is no `COMMIT`.** The caller decides when the transaction ends. So the call can be part of something larger.

For an `OUT` parameter, pass any value in the call, usually `NULL`. The result is returned as a row.

## Transactions in procedures

![A function always runs in one transaction. A procedure can commit after each batch.](images/procedure-transactions.svg)

*Figure 1. After an error, a procedure with `COMMIT` loses only the current batch.*

`COMMIT` ends the current transaction, and a new one begins immediately. (`SHOW_CONTEXT never` only shortens the error messages in psql. The prefix `pg_temp` makes the procedure temporary.)

```sql
\set SHOW_CONTEXT never
CREATE TEMP TABLE events (event_id int PRIMARY KEY, amount text, cents int);
INSERT INTO events (event_id, amount)
SELECT n, CASE WHEN n = 2500 THEN 'broken' ELSE '1.50' END FROM generate_series(1, 3000) AS n;

CREATE PROCEDURE pg_temp.fill_cents(p_batch_size int)
LANGUAGE plpgsql AS $$
DECLARE
    v_from int := 0;
    v_max  int := (SELECT max(event_id) FROM events);
BEGIN
    WHILE v_from < v_max LOOP
        UPDATE events
        SET cents = (amount::numeric * 100)::int
        WHERE event_id > v_from AND event_id <= v_from + p_batch_size AND cents IS NULL;
        COMMIT;
        v_from := v_from + p_batch_size;
        RAISE NOTICE 'finished up to %', v_from;
    END LOOP;
END;
$$;

CALL pg_temp.fill_cents(1000);
SELECT count(cents) AS filled, count(*) AS total FROM events;

UPDATE events SET amount = '0' WHERE amount = 'broken';
CALL pg_temp.fill_cents(1000);
SELECT count(cents) AS filled, count(*) AS total FROM events;
```

```text
CREATE TABLE
INSERT 0 3000
CREATE PROCEDURE
NOTICE:  finished up to 1000
NOTICE:  finished up to 2000
ERROR:  invalid input syntax for type numeric: "broken"
 filled | total
--------+-------
   2000 |  3000
(1 row)

UPDATE 1
NOTICE:  finished up to 1000
NOTICE:  finished up to 2000
NOTICE:  finished up to 3000
CALL
 filled | total
--------+-------
   3000 |  3000
(1 row)
```

The first two batches survived the error. After the correction, the second call continued with the rest, thanks to `cents IS NULL`. A function would have lost everything. The chapter [Backfilling Large Tables](../14-schema-migrations/04-backfilling-large-tables.md) describes this approach in detail.

`ROLLBACK` in a procedure works in the same way. It discards the changes since the last `COMMIT`.

### When COMMIT is not allowed

```sql
\set SHOW_CONTEXT never
CREATE PROCEDURE pg_temp.with_commit() LANGUAGE plpgsql AS $$ BEGIN COMMIT; END; $$;
CREATE FUNCTION pg_temp.as_function() RETURNS void LANGUAGE plpgsql AS $$ BEGIN COMMIT; END; $$;
CREATE PROCEDURE pg_temp.with_handler() LANGUAGE plpgsql AS $$
BEGIN
    COMMIT;
EXCEPTION
    WHEN division_by_zero THEN NULL;
END;
$$;

CALL pg_temp.with_commit();
SELECT pg_temp.as_function();
CALL pg_temp.with_handler();
BEGIN;
CALL pg_temp.with_commit();
ROLLBACK;
```

```text
CREATE PROCEDURE
CREATE FUNCTION
CREATE PROCEDURE
CALL
ERROR:  invalid transaction termination
ERROR:  cannot commit while a subtransaction is active
BEGIN
ERROR:  invalid transaction termination
ROLLBACK
```

| Situation | Reason |
|---|---|
| In a function | It is part of a running statement |
| In a block with `EXCEPTION` | The block is a savepoint, which cannot be ended from the inside |
| The caller has started a transaction with `BEGIN` | Only they may end it |
| The procedure has `SECURITY DEFINER` or a `SET` clause | These settings are tied to the call |

> [!IMPORTANT]
> The third case is common in practice. Many frameworks open a transaction automatically, such as Spring with `@Transactional`. A `CALL` of a procedure with `COMMIT` then fails. Call it on a connection in autocommit mode, which is the default in JDBC.

## A dependable job

Jobs that run at night and unattended need a little more than a loop:

```mermaid
flowchart TD
    A["CALL nightly_job"] --> B{"Got the advisory lock?"}
    B -->|no| X["End: already running"]
    B -->|yes| C["Process one batch"]
    C --> D["COMMIT"]
    D --> E{"Anything left?"}
    E -->|yes| C
    E -->|no| F["Record the success,<br/>release the lock"]
```

- **Only once at a time.** `pg_try_advisory_lock` prevents two runs from overlapping. The lock belongs to the session, and survives a `COMMIT`. If the connection breaks, it is released.
- **Repeatable.** A second call after a failure must do no harm.
- **Observable.** Write the start, end and number of rows to a table.
- **Limited.** A `lock_timeout` prevents the job from getting stuck.

PostgreSQL has no scheduler of its own. Use cron, the scheduler of your platform, or the extension `pg_cron`.

## Procedures as an interface

Some teams give the application no direct access to tables. It can only call functions and procedures. The advantages are clear rules and few rights. The disadvantage is that every change to the application requires a change to the database, too. The chapter [Where to Put Business Logic](05-where-to-put-business-logic.md) weighs this up.

## Differences in other databases

- **SQL Server** and **Oracle** use procedures heavily. In SQL Server, a procedure can return the results of several queries directly.
- **MySQL** can also return results from a `SELECT` in a procedure.
- **PostgreSQL** cannot do that. Use a function with `RETURNS TABLE`, or an `OUT` parameter for single values.
- **SQLite** has no procedures.

## Common mistakes

- **`COMMIT` in a procedure that belongs to a larger operation.** The caller can then no longer undo everything.
- **Calling a procedure with `COMMIT` through a driver without autocommit.**
- **Check and change in two separate steps**, with room for others in between.
- **Expecting `CALL` to return a table.**
- **A procedure for a single query.**

## Interview questions

<details>
<summary><strong>1. What is the difference between a function and a procedure in PostgreSQL?</strong></summary>

A function returns a value and can be used in queries, but runs entirely within the calling transaction. A procedure is executed with `CALL`, does not need to return anything, and may contain `COMMIT` and `ROLLBACK`. Functions are for calculations, and procedures for operations and long jobs.

</details>

<details>
<summary><strong>2. Why does a procedure with <code>COMMIT</code> fail when an application calls it, although it works in psql?</strong></summary>

psql runs each statement in a transaction of its own. The application's framework or driver has probably started a transaction, in which a procedure must not commit. The connection has to be in autocommit mode for this call.

</details>

<details>
<summary><strong>3. What advantages can a procedure such as <code>place_order</code> have over code in the application?</strong></summary>

One round trip instead of several, the same rules for all programs, short locks, and fewer rights for the application. In return, the logic is harder to test, version and debug, and tied to one database system.

</details>

<details>
<summary><strong>4. How would you delete 100 million old rows every night?</strong></summary>

With partitions that can simply be dropped, if possible. Otherwise with a procedure that deletes a few thousand rows in each batch and commits after it, with an advisory lock against parallel runs, a `lock_timeout`, a log, and repeatable conditions.

</details>

## Exercises

**1.** Write a procedure `cancel_order(p_order_id int)` that sets an order to `cancelled`, but only if it is `pending`. Otherwise it should raise an error.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE PROCEDURE cancel_order(p_order_id int)
LANGUAGE plpgsql AS $$
BEGIN
    UPDATE orders SET status = 'cancelled'
    WHERE order_id = p_order_id AND status = 'pending';
    IF NOT FOUND THEN
        RAISE EXCEPTION 'order % is not pending', p_order_id;
    END IF;
END;
$$;
CALL cancel_order(14);
SELECT status FROM orders WHERE order_id = 14;
CALL cancel_order(1);
ROLLBACK;
```

```text
BEGIN
CREATE PROCEDURE
CALL
  status
-----------
 cancelled
(1 row)

ERROR:  order 1 is not pending
CONTEXT:  PL/pgSQL function cancel_order(integer) line 6 at RAISE
ROLLBACK
```

A complete solution would also return the copies to the stock.

</details>

**2.** Extend `place_order` in your mind so that it accepts several books. How would you pass them?

<details>
<summary>Show answer</summary>

As a `jsonb` array such as `[{"book_id": 2, "quantity": 1}, ...]`, or as two arrays of the same length, which are combined with `unnest(p_book_ids, p_quantities)`. The stock is then reduced with a single `UPDATE ... FROM`. If the number of changed rows is smaller than the number of books, at least one was not available, and an error is raised. To avoid deadlocks between two orders with the same books, first lock the books in the order of their ids ([Module 22](../22-transactions-and-concurrency/07-deadlocks.md#one-statement-many-rows)).

</details>

**3.** A procedure processes 10 batches with a `COMMIT` after each. In batch 7, an error occurs. What is in the table afterwards, and what does the caller see?

<details>
<summary>Show answer</summary>

The changes of batches 1 to 6 are stored permanently, and batch 7 is undone. Batches 8 to 10 did not run. The caller sees the error message. Whether the job can simply be started again depends on whether it recognises finished rows.

</details>

## Summary

- Functions calculate, and procedures carry out operations. Only procedures may commit.
- Combine a complete operation in one call, and check conditions within the change itself.
- Leave out `COMMIT` in operations that may be part of something larger. Use it in long jobs.
- `COMMIT` fails in functions, in blocks with `EXCEPTION`, and if the caller has opened a transaction.
- Jobs should be protected against parallel runs, be repeatable, and write a log.

---

Previous: [PL/pgSQL Fundamentals](02-plpgsql-fundamentals.md) | [Module 16 contents](README.md) | Next: [Triggers](04-triggers.md)
