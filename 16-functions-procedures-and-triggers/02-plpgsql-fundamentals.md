# PL/pgSQL Fundamentals

Previous: [SQL Functions](01-sql-functions.md) | [Module 16 contents](README.md) | Next: [Stored Procedures](03-stored-procedures.md)

SQL says *what* you want. Sometimes you need *steps*: first check something, then decide, then repeat, and react to an error. For this, PostgreSQL has **PL/pgSQL**, a small programming language built around SQL. If you know any other language, you will learn it in an hour. The difficult part is to know when you do not need it.

**You will learn to:**

- write functions with variables, conditions and loops
- take query results into variables without missing an error
- raise and handle errors
- build SQL dynamically and safely
- recognise loops that should be a single statement

## The structure

![A PL/pgSQL function has a header, declarations, a body and optional error handling.](images/plpgsql-block.svg)

*Figure 1. Only `BEGIN` and `END` are required. `BEGIN` here does not start a transaction.*

This is the function from the figure:

```sql
BEGIN;
CREATE FUNCTION stock_level(p_book_id int) RETURNS text
LANGUAGE plpgsql STABLE AS $$
DECLARE
    v_stock int;
BEGIN
    SELECT stock INTO STRICT v_stock
    FROM books WHERE book_id = p_book_id;
    IF v_stock = 0 THEN RETURN 'sold out'; END IF;
    RETURN 'available';
EXCEPTION
    WHEN no_data_found THEN
        RETURN 'unknown book';
END $$;

SELECT stock_level(1), stock_level(5), stock_level(999);
ROLLBACK;
```

```text
BEGIN
CREATE FUNCTION
 stock_level | stock_level | stock_level
-------------+-------------+--------------
 available   | sold out    | unknown book
(1 row)

ROLLBACK
```

For trying things out, there is `DO`. It runs a block once, without creating a function. It cannot return a result, but can print messages with `RAISE NOTICE`:

```sql
DO $$
DECLARE
    v_title books.title%TYPE;
    v_book  books%ROWTYPE;
    v_count int := 0;
BEGIN
    SELECT title INTO v_title FROM books WHERE book_id = 2;
    SELECT * INTO v_book FROM books WHERE book_id = 4;
    v_count := v_count + 1;
    RAISE NOTICE '%, then % for %, count %', v_title, v_book.title, v_book.price, v_count;
END;
$$;
```

```text
NOTICE:  Queries in Practice, then Designing Small Systems for 42.00, count 1
DO
```

`books.title%TYPE` takes over the type of the column, and `books%ROWTYPE` holds a whole row. A variable of type `record` accepts any row. Values are assigned with `:=`.

## Query results

| You want | Write |
|---|---|
| One row in variables | `SELECT ... INTO v_a, v_b FROM ...` |
| Exactly one row, otherwise an error | `SELECT ... INTO STRICT ...` |
| The result of a change | `UPDATE ... RETURNING ... INTO ...` |
| To run a query and ignore the result | `PERFORM some_function(...)` |
| To know whether something was found or changed | The variable `FOUND` |
| The number of rows affected | `GET DIAGNOSTICS v_rows = ROW_COUNT` |

Without `STRICT`, `INTO` is very tolerant. If there is no row, the variable becomes `NULL`. If there are several, it takes any one of them:

```sql
DO $$
DECLARE
    v_id int;
BEGIN
    SELECT customer_id INTO v_id FROM customers WHERE city = 'Atlantis';
    RAISE NOTICE 'no row: %, found: %', v_id, FOUND;

    SELECT customer_id INTO STRICT v_id FROM customers WHERE city = 'London';
END;
$$;
```

```text
NOTICE:  no row: <NULL>, found: f
ERROR:  query returned more than one row
HINT:  Make sure the query returns a single row, or use LIMIT 1.
CONTEXT:  PL/pgSQL function inline_code_block line 8 at SQL statement
```

There are two customers in London. Without `STRICT`, the block would have continued with one of them. Use `STRICT` whenever you expect exactly one row.

## Conditions and loops

```sql
DO $$
DECLARE
    v_book record;
    v_word text;
BEGIN
    FOR v_book IN
        SELECT title, stock FROM books WHERE stock < 13 ORDER BY stock
    LOOP
        IF v_book.stock = 0 THEN
            RAISE NOTICE '%: order now', v_book.title;
        ELSIF v_book.stock < 10 THEN
            RAISE NOTICE '%: only % left', v_book.title, v_book.stock;
        ELSE
            RAISE NOTICE '%: enough', v_book.title;
        END IF;
    END LOOP;

    FOR i IN 1..5 LOOP
        CONTINUE WHEN i = 2;
        EXIT WHEN i = 4;
        RAISE NOTICE 'i = %', i;
    END LOOP;

    FOREACH v_word IN ARRAY ARRAY['a', 'b'] LOOP
        RAISE NOTICE 'word %', v_word;
    END LOOP;
END;
$$;
```

```text
NOTICE:  The Last Cartographer: order now
NOTICE:  Rivers of Lagos: only 9 left
NOTICE:  A Winter in Kyoto: enough
NOTICE:  i = 1
NOTICE:  i = 3
NOTICE:  word a
NOTICE:  word b
DO
```

`WHILE condition LOOP` and an endless `LOOP` with `EXIT WHEN` exist too.

### Do you need the loop?

Loops tempt people to program as in Java: fetch a row, calculate, write a row. In SQL, a single statement can almost always do that. I copied 200,000 rows and doubled a value in each:

| | Time |
|---|---|
| `FOR ... LOOP INSERT ... END LOOP` | 420 ms |
| `INSERT INTO ... SELECT ...` | 106 ms |

This is with a trivial calculation, and the advantage is even greater from an application, with a network in between. The single statement is also shorter and easier to test. A loop is right if the steps depend on each other, if each part should be [committed separately](03-stored-procedures.md), or if different statements have to be run for each row, such as creating a partition per month.

## Returning several rows

`RETURN QUERY` adds the rows of a query to the result, and does not end the function:

```sql
BEGIN;
CREATE FUNCTION reorder_list(p_threshold int)
RETURNS TABLE (book text, copies int, note text)
LANGUAGE plpgsql STABLE AS $$
BEGIN
    RETURN QUERY
        SELECT b.title, 50, 'sold out' FROM books AS b WHERE b.stock = 0;
    RETURN QUERY
        SELECT b.title, p_threshold - b.stock, 'low'
        FROM books AS b
        WHERE b.stock > 0 AND b.stock < p_threshold
        ORDER BY b.stock;
    IF NOT FOUND THEN
        RAISE NOTICE 'no book is low on stock';
    END IF;
END;
$$;
SELECT * FROM reorder_list(15);
ROLLBACK;
```

```text
BEGIN
CREATE FUNCTION
         book          | copies |   note
-----------------------+--------+----------
 The Last Cartographer |     50 | sold out
 Rivers of Lagos       |      6 | low
 A Winter in Kyoto     |      3 | low
(3 rows)

ROLLBACK
```

The complete result is collected before it is returned. For millions of rows, an SQL function or a view is therefore better.

## Raising errors

`RAISE EXCEPTION` stops the function and undoes the statement. Provide everything that the caller needs:

```sql
DO $$
BEGIN
    RAISE EXCEPTION 'only % copies left', 3
        USING ERRCODE = 'BK001',
              DETAIL = 'Book 5 was requested 10 times.',
              HINT = 'Reduce the quantity.';
END;
$$;
```

```text
ERROR:  only 3 copies left
DETAIL:  Book 5 was requested 10 times.
HINT:  Reduce the quantity.
CONTEXT:  PL/pgSQL function inline_code_block line 3 at RAISE
```

The application should react to the **error code**, not to the text. You can choose your own codes of five characters, such as `BK001` here. psql does not show the code, but every driver passes it on. The other levels, `DEBUG`, `LOG`, `INFO`, `NOTICE` and `WARNING`, only write a message, and the work continues.

## Handling errors

```sql
BEGIN;
CREATE TEMP TABLE payments_in (payment_id int PRIMARY KEY, amount numeric CHECK (amount > 0));

DO $$
DECLARE
    v_amount numeric;
    v_constraint text;
BEGIN
    FOREACH v_amount IN ARRAY ARRAY[10, -5, 20] LOOP
        BEGIN
            INSERT INTO payments_in VALUES ((v_amount + 100)::int, v_amount);
        EXCEPTION
            WHEN check_violation THEN
                GET STACKED DIAGNOSTICS v_constraint = CONSTRAINT_NAME;
                RAISE NOTICE 'skipped %, constraint %', v_amount, v_constraint;
            WHEN unique_violation THEN
                RAISE NOTICE 'payment exists already';
        END;
    END LOOP;
END;
$$;
SELECT amount FROM payments_in ORDER BY amount;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
NOTICE:  skipped -5, constraint payments_in_amount_check
DO
 amount
--------
     10
     20
(2 rows)

ROLLBACK
```

The inner block has its own error handling. If something fails in it, **all changes made in this block** are undone, and the work continues after it. Technically, this is a savepoint ([Module 22](../22-transactions-and-concurrency/02-transactions-and-savepoints.md#savepoints)).

> [!WARNING]
> Never write `EXCEPTION WHEN OTHERS THEN NULL`. This hides every error, including those you have not thought of. If you have to catch everything, record the error, and raise it again with a simple `RAISE;`.

Each entry into such a block costs a little time, and each one that writes also uses up a transaction id of its own ([Module 18](../18-storage-internals/03-vacuum-bloat-and-wraparound.md#transaction-id-wraparound)). Do not use it in a loop over a million rows. Often there is a direct way that needs no exceptions, such as [`ON CONFLICT`](../12-modifying-data/04-upsert-with-on-conflict.md).

## Dynamic SQL

The names of tables and columns cannot be variables. If you need this, build the statement as text and run it with `EXECUTE`:

```sql
BEGIN;
CREATE FUNCTION count_where(p_table text, p_column text, p_value text) RETURNS bigint
LANGUAGE plpgsql STABLE AS $$
DECLARE
    v_count bigint;
BEGIN
    EXECUTE format('SELECT count(*) FROM %I WHERE %I::text = $1', p_table, p_column)
        INTO v_count
        USING p_value;
    RETURN v_count;
END;
$$;

SELECT count_where('customers', 'city', 'London') AS customers,
       count_where('orders', 'status', 'pending') AS orders,
       count_where('orders', 'status', 'x'' OR true --') AS attack;
SELECT count_where('orders; DROP TABLE orders', 'status', 'x');
ROLLBACK;
```

```text
BEGIN
CREATE FUNCTION
 customers | orders | attack
-----------+--------+--------
         2 |      2 |      0
(1 row)

ERROR:  relation "orders; DROP TABLE orders" does not exist
LINE 1: SELECT count(*) FROM "orders; DROP TABLE orders" WHERE statu...
                             ^
QUERY:  SELECT count(*) FROM "orders; DROP TABLE orders" WHERE status::text = $1
CONTEXT:  PL/pgSQL function count_where(text,text,text) line 5 at EXECUTE
ROLLBACK
```

- **Values** are passed with `USING`, and are never part of the text.
- **Names** are inserted with `%I`, which quotes them if necessary.
- Never join input to the statement with `||`. This is how SQL injection arises, inside the database too ([Module 23](../23-application-integration/01-parameterised-queries-and-sql-injection.md#injection-inside-the-database)).

## Names of variables and columns

If a variable is called the same as a column, PL/pgSQL reports an error. This is better than in SQL functions, where the column is chosen silently:

```sql
DO $$
DECLARE
    book_id int := 3;
BEGIN
    PERFORM title FROM books WHERE book_id = book_id;
END;
$$;
```

```text
ERROR:  column reference "book_id" is ambiguous
LINE 1: SELECT title FROM books WHERE book_id = book_id
                                      ^
DETAIL:  It could refer to either a PL/pgSQL variable or a table column.
QUERY:  SELECT title FROM books WHERE book_id = book_id
CONTEXT:  PL/pgSQL function inline_code_block line 5 at PERFORM
```

Prefixes such as `v_` for variables and `p_` for parameters prevent this. The output columns of `RETURNS TABLE` are variables too, so always qualify columns with an alias there, as in `reorder_list`.

## Finding mistakes

When a function is created, PostgreSQL checks only its syntax. A wrong column name appears only when that line is executed, perhaps months later. Therefore:

- Test every branch of the function.
- Use the extension `plpgsql_check`, which finds wrong names and types in advance.
- Use `RAISE NOTICE` to follow the course of events.
- Look at the `CONTEXT` of an error message. It gives the function and the line.

## Differences in other databases

- **Oracle** has PL/SQL, on which PL/pgSQL is modelled. Much looks alike, but packages do not exist in PostgreSQL.
- **SQL Server** uses T-SQL, with `DECLARE @x int` and `TRY ... CATCH`.
- **MySQL** has its own language, with `DECLARE HANDLER` for errors.
- **PostgreSQL** also allows other languages, such as PL/Python and PL/Perl.

## Common mistakes

- **Loops in place of a statement on the whole set.**
- **`SELECT INTO` without `STRICT`**, so that missing rows go unnoticed.
- **`WHEN OTHERS THEN NULL`.**
- **Dynamic SQL with `||`.**
- **Variables with the names of columns.**
- **PL/pgSQL for a function that would be a single SQL expression.** It cannot be inlined, and took [about four times as long](01-sql-functions.md#what-does-a-function-cost).

## Interview questions

<details>
<summary><strong>1. When do you use PL/pgSQL rather than an SQL function?</strong></summary>

When control flow is needed: conditions between statements, loops with dependent steps, variables, error handling or dynamic SQL, and for triggers. For a single query or expression, an SQL function is simpler, and can be inlined.

</details>

<details>
<summary><strong>2. What happens to changes when an error is caught in an <code>EXCEPTION</code> block?</strong></summary>

All changes since the `BEGIN` of this block are undone. The variables keep their values, and changes before the block remain. The block works like a savepoint, which costs some time for each entry.

</details>

<details>
<summary><strong>3. How do you write dynamic SQL safely?</strong></summary>

With `EXECUTE format(...)`, `%I` for names, and `USING` for values. In addition, check names against a list of allowed ones, or use the type `regclass`, which accepts only existing tables. Input is never joined to the statement with `||`.

</details>

<details>
<summary><strong>4. Why are loops over rows a bad sign in the database?</strong></summary>

Each pass runs a separate statement with its own overhead, and the planner cannot optimise the work as a whole. A single `INSERT ... SELECT` or `UPDATE ... FROM` is usually several times faster, and shorter.

</details>

## Exercises

**1.** Write a function `to_int(p_text text)` that returns the number, or `NULL` if the text is not a whole number.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE FUNCTION to_int(p_text text) RETURNS int
LANGUAGE plpgsql IMMUTABLE AS $$
BEGIN
    RETURN p_text::int;
EXCEPTION
    WHEN invalid_text_representation OR numeric_value_out_of_range THEN
        RETURN NULL;
END;
$$;
\pset null '(null)'
SELECT to_int('42') AS a, to_int('4x') AS b, to_int('99999999999') AS c;
SELECT input, CASE WHEN pg_input_is_valid(input, 'int') THEN input::int END AS without_function
FROM (VALUES ('42'), ('4x')) AS v (input);
ROLLBACK;
```

```text
BEGIN
CREATE FUNCTION
Null display is "(null)".
 a  |   b    |   c
----+--------+--------
 42 | (null) | (null)
(1 row)

 input | without_function
-------+------------------
 42    |               42
 4x    |           (null)
(2 rows)

ROLLBACK
```

From version 16, `pg_input_is_valid` does the job without catching an error.

</details>

**2.** A block goes through all categories in a loop. For category 9 it raises the prices of the books by 10%, and for every other category by 5%, with one `UPDATE` each. Rewrite it as a single statement.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
UPDATE books
SET price = round(price * CASE WHEN category_id = 9 THEN 1.10 ELSE 1.05 END, 2);
SELECT book_id, price FROM books WHERE book_id IN (1, 2) ORDER BY book_id;
ROLLBACK;
```

```text
BEGIN
UPDATE 12
 book_id | price
---------+-------
       1 | 13.64
       2 | 37.95
(2 rows)

ROLLBACK
```

</details>

**3.** Write a block that prints the number of rows of each table in the schema `public` whose name begins with `b`.

<details>
<summary>Show answer</summary>

```sql
DO $$
DECLARE
    v_table text;
    v_count bigint;
BEGIN
    FOR v_table IN
        SELECT table_name
        FROM information_schema.tables
        WHERE table_schema = 'public' AND table_type = 'BASE TABLE' AND table_name LIKE 'b%'
        ORDER BY table_name
    LOOP
        EXECUTE format('SELECT count(*) FROM public.%I', v_table) INTO v_count;
        RAISE NOTICE '%: %', v_table, v_count;
    END LOOP;
END;
$$;
```

```text
NOTICE:  book_authors: 13
NOTICE:  books: 12
DO
```

Here a loop is justified. Each pass needs a different statement.

</details>

## Summary

- A PL/pgSQL function consists of declarations, a body, and optional error handling.
- Use `INTO STRICT` if exactly one row is expected.
- Replace loops over rows with a single statement wherever possible.
- Catch only specific errors. A caught error undoes the changes of its block.
- Dynamic SQL needs `format` with `%I` for names, and `USING` for values.

---

Previous: [SQL Functions](01-sql-functions.md) | [Module 16 contents](README.md) | Next: [Stored Procedures](03-stored-procedures.md)
