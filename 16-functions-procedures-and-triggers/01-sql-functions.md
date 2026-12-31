# SQL Functions

Previous: [Materialised Views](../15-views/03-materialised-views.md) | [Module 16 contents](README.md) | Next: [PL/pgSQL Fundamentals](02-plpgsql-fundamentals.md)

You have used functions such as `round` and `coalesce` since the beginning. You can also write your own. The simplest kind consists of nothing but SQL: a query with a name and parameters. Think of it as a [view](../15-views/01-creating-and-using-views.md) to which you can pass values.

**You will learn to:**

- write functions that return a value, a row or a table
- describe a function correctly as immutable, stable or volatile
- recognise when a function makes a query slow
- grant rights through a function without opening a security hole

## A first function

```sql
BEGIN;
CREATE FUNCTION order_total(p_order_id int) RETURNS numeric
LANGUAGE sql STABLE
BEGIN ATOMIC
    SELECT sum(quantity * unit_price) FROM order_items WHERE order_id = p_order_id;
END;

SELECT order_total(6) AS one_order;

SELECT order_id, order_total(order_id) AS total
FROM orders
WHERE customer_id = 1
ORDER BY order_id;
ROLLBACK;
```

```text
BEGIN
CREATE FUNCTION
 one_order
-----------
     92.48
(1 row)

 order_id | total
----------+-------
        1 | 42.98
        3 | 25.98
       11 | 18.00
(3 rows)

ROLLBACK
```

The parts are the name with its parameters, the return type, the language and the body. The result is that of the last query in the body. If there are several rows, a function with a simple return type takes the first.

There are three ways to write the body:

| Form | Example | Characteristics |
|---|---|---|
| Expression | `RETURN round(p_net * 1.2, 2)` | Shortest form |
| `BEGIN ATOMIC ... END` | As above | Stored in analysed form. PostgreSQL knows which tables and columns it uses |
| Text | `AS $$ SELECT ... $$` | Older form, seen most often. Also checked when created, but stored as text and interpreted again when called |

`$$` is only another way to quote a string, so that apostrophes within it need not be doubled.

The second form protects you from surprises. If a function refers to a column, that column cannot be dropped by mistake:

```sql
BEGIN;
CREATE TABLE items (item_id int, price numeric);
CREATE FUNCTION checked() RETURNS numeric LANGUAGE sql
BEGIN ATOMIC
    SELECT sum(price) FROM items;
END;
SAVEPOINT s;
ALTER TABLE items DROP COLUMN price;
ROLLBACK TO s;

DROP FUNCTION checked();
CREATE FUNCTION unchecked() RETURNS numeric LANGUAGE sql
AS $$ SELECT sum(price) FROM items $$;
ALTER TABLE items DROP COLUMN price;
SELECT unchecked();
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
CREATE FUNCTION
SAVEPOINT
ERROR:  cannot drop column price of table items because other objects depend on it
DETAIL:  function checked() depends on column price of table items
HINT:  Use DROP ... CASCADE to drop the dependent objects too.
ROLLBACK
DROP FUNCTION
CREATE FUNCTION
ALTER TABLE
ERROR:  column "price" does not exist
LINE 1:  SELECT sum(price) FROM items
                    ^
QUERY:   SELECT sum(price) FROM items
CONTEXT:  SQL function "unchecked" during inlining
ROLLBACK
```

With the text form, PostgreSQL does not notice that a later change breaks the function. The error appears only at the next call.

## Parameters

Parameters can have defaults, and can be passed by name:

```sql
BEGIN;
CREATE FUNCTION gross_price(p_net numeric, p_rate numeric DEFAULT 20, p_discount numeric DEFAULT 0)
RETURNS numeric
LANGUAGE sql IMMUTABLE
RETURN round(p_net * (1 - p_discount / 100) * (1 + p_rate / 100), 2);

SELECT gross_price(10) AS defaults,
       gross_price(10, 5) AS by_position,
       gross_price(10, p_discount => 50) AS by_name,
       gross_price(NULL) IS NULL AS null_stays_null;
ROLLBACK;
```

```text
BEGIN
CREATE FUNCTION
 defaults | by_position | by_name | null_stays_null
----------+-------------+---------+-----------------
    12.00 |       10.50 |    6.00 | t
(1 row)

ROLLBACK
```

> [!WARNING]
> Give parameters a prefix such as `p_`. If a parameter has the same name as a column, the **column** wins in an SQL function, without any warning.

```sql
BEGIN;
CREATE FUNCTION books_below(price numeric) RETURNS bigint LANGUAGE sql STABLE
AS $$ SELECT count(*) FROM books WHERE price < price $$;
CREATE FUNCTION books_below_fixed(p_price numeric) RETURNS bigint LANGUAGE sql STABLE
AS $$ SELECT count(*) FROM books WHERE price < p_price $$;
SELECT books_below(15) AS wrong, books_below_fixed(15) AS right;
ROLLBACK;
```

```text
BEGIN
CREATE FUNCTION
CREATE FUNCTION
 wrong | right
-------+-------
     0 |     4
(1 row)

ROLLBACK
```

The first function compares each price with itself, and finds nothing.

`STRICT` after the return type means: if any argument is `NULL`, return `NULL` without running the body.

Two functions may have the same name if their parameters differ (*overloading*). Use this sparingly. In particular, adding a parameter with `CREATE OR REPLACE` does not change the old function, but creates a second one next to it. To change parameters or the return type, use `DROP FUNCTION` and `CREATE FUNCTION` in one transaction.

## Functions that return a table

This is the "view with parameters":

```sql
BEGIN;
CREATE FUNCTION customer_orders(p_customer_id int, p_limit int DEFAULT 10)
RETURNS TABLE (order_id int, day date, total numeric)
LANGUAGE sql STABLE
BEGIN ATOMIC
    SELECT o.order_id, (o.ordered_at AT TIME ZONE 'UTC')::date, sum(oi.quantity * oi.unit_price)
    FROM orders AS o
    JOIN order_items AS oi ON oi.order_id = o.order_id
    WHERE o.customer_id = p_customer_id
    GROUP BY o.order_id
    ORDER BY o.ordered_at DESC
    LIMIT p_limit;
END;

SELECT * FROM customer_orders(1);

SELECT c.first_name, latest.day, latest.total
FROM customers AS c
CROSS JOIN LATERAL customer_orders(c.customer_id, 1) AS latest
WHERE c.city IN ('Mumbai', 'London')
ORDER BY c.first_name;
ROLLBACK;
```

```text
BEGIN
CREATE FUNCTION
 order_id |    day     | total
----------+------------+-------
       11 | 2025-07-04 | 18.00
        3 | 2025-03-20 | 25.98
        1 | 2025-03-02 | 42.98
(3 rows)

 first_name |    day     | total
------------+------------+-------
 Asha       | 2025-07-04 | 18.00
 Ben        | 2025-05-06 | 92.48
 Grace      | 2025-06-21 | 76.50
(3 rows)

ROLLBACK
```

It belongs in `FROM`, and can be combined with [`LATERAL`](../07-joins/06-lateral-joins.md) to call it for each customer. If the columns are exactly those of a table, write `RETURNS SETOF books`.

## Immutable, stable, volatile

You tell PostgreSQL how much it may rely on the result:

| Category | Promise | Examples |
|---|---|---|
| `IMMUTABLE` | Same arguments, always the same result. Reads no tables | `gross_price`, `lower` |
| `STABLE` | Same result within one statement. May read, but not write | `order_total`, `now` |
| `VOLATILE` (default) | Nothing. May write, and may differ at each call | `random`, `nextval` |

This is not decoration. I looked up one row by primary key in a table with one million rows. The function simply returns its argument, `5`:

| Query | Plan | Time |
|---|---|---|
| `WHERE id = f(5)`, `f` is `VOLATILE` | Reads the whole table, and calls the function a million times | 225 ms |
| `WHERE id = f(5)`, `f` is `STABLE` | One call, then the index | 0.4 ms |

PostgreSQL must not use an index with a volatile function, because the function could return a different value for each row. As `VOLATILE` is the default, forgetting the word is enough to cause this.

The opposite mistake is worse. A function that reads a table and is called `IMMUTABLE` lies. PostgreSQL may calculate its result once and use it again later, or store it in an index. Then you get **wrong results**, without an error. Never mark a function as `IMMUTABLE` only to make it usable in an index.

## What does a function cost?

For simple SQL functions, PostgreSQL inserts the body into the query, as with a view. This is called *inlining*, and the function then costs almost nothing. For one million rows, I measured:

| Calculation of the gross price | Time |
|---|---|
| Expression directly in the query | 99 ms |
| SQL function | 103 ms |
| The same as a PL/pgSQL function ([next chapter](02-plpgsql-fundamentals.md)) | 388 ms |

More expensive is a query hidden in a function. `SELECT customer_id, customer_total(customer_id) FROM customers` looks harmless, but runs a separate query for each customer. For 1,000 customers with one million sales:

| | Time |
|---|---|
| Function call per customer | 385 ms |
| Join with `GROUP BY` | 100 ms |

> [!TIP]
> Functions such as `order_total(order_id)` are fine for single rows. For lists and reports, join the tables or use a view.

## Rights

Two rules apply that surprise many people:

1. **Everybody may execute a new function**, unless you revoke this right.
2. A function runs with the rights of the **caller**. With `SECURITY DEFINER`, it runs with those of its **owner**.

The second makes it possible to allow a precisely limited operation. In this example, a role may see average salaries, but no individual ones:

```sql
BEGIN;
CREATE FUNCTION average_salary(p_department text) RETURNS numeric
LANGUAGE sql STABLE SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
    SELECT round(avg(salary)) FROM employees
    WHERE department = p_department
    HAVING count(*) >= 3
$$;
REVOKE EXECUTE ON FUNCTION average_salary(text) FROM PUBLIC;

CREATE ROLE report_reader;
GRANT EXECUTE ON FUNCTION average_salary(text) TO report_reader;
SET LOCAL ROLE report_reader;

SELECT average_salary('Engineering');
SELECT salary FROM employees;
ROLLBACK;
```

```text
BEGIN
CREATE FUNCTION
REVOKE
CREATE ROLE
GRANT
SET
 average_salary
----------------
          92750
(1 row)

ERROR:  permission denied for table employees
ROLLBACK
```

> [!IMPORTANT]
> A `SECURITY DEFINER` function always needs a fixed `search_path`, with `pg_temp` at the end. Otherwise, a caller can create a table with the name `employees` in a schema of their own, and the function would use that one with the owner's rights ([Module 2](../02-relational-model/02-schemas-and-search-path.md#a-security-problem)).

## Differences in other databases

- **SQL Server** distinguishes scalar functions from table-valued functions. Scalar functions were traditionally slow, and have been inlined in many cases since 2019.
- **MySQL** has functions that return a single value, but none that return a table.
- **Oracle** writes functions in PL/SQL, and marks them `DETERMINISTIC` in place of `IMMUTABLE`.
- **SQLite** has no functions in SQL. They are registered by the application.

## Common mistakes

- **Forgetting `STABLE` or `IMMUTABLE`.**
- **Marking a function as `IMMUTABLE` although it reads tables** or depends on the time zone.
- **Parameters with the names of columns.**
- **A function with a query per row**, in a list with thousands of rows.
- **`SECURITY DEFINER` without `search_path`** and without `REVOKE ... FROM PUBLIC`.

## Interview questions

<details>
<summary><strong>1. What do <code>IMMUTABLE</code>, <code>STABLE</code> and <code>VOLATILE</code> mean?</strong></summary>

They tell the planner how dependable the result is. `IMMUTABLE`: always the same for the same arguments. `STABLE`: the same within a statement. `VOLATILE`: may change at each call, or have side effects. Only the first two can be used with an index search, and only `IMMUTABLE` in an index definition. A wrong promise leads to slow queries or wrong results.

</details>

<details>
<summary><strong>2. What is the difference between a view and a function that returns a table?</strong></summary>

A function takes parameters. A view does not, but can be filtered. Both can be merged with the surrounding query, but for a function this works only under certain conditions. A view is therefore the first choice, unless parameters have to act deep inside, for example with a `LIMIT` per customer.

</details>

<details>
<summary><strong>3. What does <code>SECURITY DEFINER</code> do, and what are its risks?</strong></summary>

The function runs with the rights of its owner. This allows limited access to data that the caller may not read directly. Risks: a manipulated `search_path`, execution rights for everybody by default, and dynamic SQL with unchecked input. The path must be fixed, and the right to execute revoked from `PUBLIC`.

</details>

<details>
<summary><strong>4. Why can a query with a function be slow, although the function itself takes only one millisecond?</strong></summary>

It is called for each row. With 100,000 rows, that is 100 seconds. If it contains a query, this is the *N+1 problem*, one query for the list and one more for each of its N rows, inside the database ([Module 23](../23-application-integration/03-orms-and-the-n-plus-one-problem.md#the-n1-problem)). In addition, a volatile function in `WHERE` prevents the use of an index.

</details>

## Exercises

**1.** Write a function `full_name(p_customer_id int)` that returns first and last name. Which category is right?

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE FUNCTION full_name(p_customer_id int) RETURNS text
LANGUAGE sql STABLE
BEGIN ATOMIC
    SELECT first_name || ' ' || last_name FROM customers WHERE customer_id = p_customer_id;
END;
SELECT full_name(3) AS found, full_name(999) IS NULL AS unknown_is_null;
ROLLBACK;
```

```text
BEGIN
CREATE FUNCTION
    found     | unknown_is_null
--------------+-----------------
 Chloe Martin | t
(1 row)

ROLLBACK
```

`STABLE`, as it reads a table. For a list of customers, a direct expression would be better.

</details>

**2.** Write a function `search_books(p_text text, p_max_price numeric DEFAULT NULL)` that returns title and price. If no maximum is given, all prices are allowed.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE FUNCTION search_books(p_text text, p_max_price numeric DEFAULT NULL)
RETURNS TABLE (title text, price numeric)
LANGUAGE sql STABLE
BEGIN ATOMIC
    SELECT b.title, b.price
    FROM books AS b
    WHERE b.title ILIKE '%' || p_text || '%'
      AND (p_max_price IS NULL OR b.price <= p_max_price)
    ORDER BY b.title;
END;
SELECT * FROM search_books('the', 14);
SELECT count(*) AS without_limit FROM search_books('the');
ROLLBACK;
```

```text
BEGIN
CREATE FUNCTION
       title        | price
--------------------+-------
 The Glass Orchard  | 12.99
 The Silent Harbour | 12.99
(2 rows)

 without_limit
---------------
             4
(1 row)

ROLLBACK
```

</details>

**3.** A colleague creates `CREATE FUNCTION current_price(p_id int) RETURNS numeric LANGUAGE sql IMMUTABLE AS $$ SELECT price FROM books WHERE book_id = p_id $$`. What can go wrong?

<details>
<summary>Show answer</summary>

The price can change, so the promise is false. PostgreSQL may calculate `current_price(1)` with a constant argument already when planning. A prepared statement with a stored plan would then continue to return the old price. `STABLE` is right.

</details>

## Summary

- An SQL function is a query with a name and parameters. It returns a value, or rows for use in `FROM`.
- Prefer `BEGIN ATOMIC` or `RETURN`, because PostgreSQL then knows what the function depends on, and refuses changes that would break it.
- State the category. The default `VOLATILE` prevents the use of indexes, and a false `IMMUTABLE` leads to wrong results.
- Simple SQL functions are nearly free. A query per row is not.
- Fix the `search_path` of `SECURITY DEFINER` functions, and revoke the right to execute from `PUBLIC`.

---

Previous: [Materialised Views](../15-views/03-materialised-views.md) | [Module 16 contents](README.md) | Next: [PL/pgSQL Fundamentals](02-plpgsql-fundamentals.md)
