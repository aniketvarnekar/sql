# Casting and NULL Functions

Previous: [CASE Expressions](04-case-expressions.md) | [Module 5 contents](README.md) | Next: [Aggregate Functions](../06-aggregation/01-aggregate-functions.md)

Two small jobs come up in almost every query: changing a value from one type to another, and deciding what to do when there is no value. PostgreSQL is stricter about types than many databases, and will refuse rather than guess. That feels inconvenient at first, and saves you from wrong results later.

**You will learn to:**

- convert values explicitly, and predict automatic conversions
- check text before converting it
- keep a type mismatch from disabling an index
- replace, create and compare missing values with `coalesce`, `nullif` and `greatest`

## Casting

A **cast** converts a value to another type. The two notations mean the same:

```sql
SELECT CAST('2025-07-04' AS date) AS standard,
       '2025-07-04'::date AS short_form,
       '42'::integer + 1 AS number,
       12.7::integer AS rounded;
```

```text
  standard  | short_form | number | rounded
------------+------------+--------+---------
 2025-07-04 | 2025-07-04 |     43 |      13
(1 row)
```

`CAST` is standard SQL and works everywhere. `::` is specific to PostgreSQL, shorter, and used throughout this course.

Casting a decimal to `integer` **rounds**. In C, Java and Python it cuts the fraction off. Use `trunc(x)::integer` if that is what you want.

If the conversion is impossible, you get an error, not a `NULL` or a zero:

```sql
SELECT '12.7'::integer;
```

```text
ERROR:  invalid input syntax for type integer: "12.7"
LINE 1: SELECT '12.7'::integer;
               ^
```

Note that `12.7::integer` worked and `'12.7'::integer` did not. The first converts a number. The second asks for *text* to be read as an integer, and `12.7` is not how an integer is written. `'12.7'::numeric::integer` does it in two steps.

## Automatic conversion

PostgreSQL converts some values by itself. It depends on the context:

| Kind | When | Example |
|---|---|---|
| **Implicit** | Anywhere in an expression, when normally nothing is lost | `integer` to `numeric` in `stock * price` |
| **Assignment** | When storing into a column | A `numeric` value into an `integer` column, rounded |
| **Explicit** | Only when you write a cast | `text` to `integer` |

A quoted literal is a special case. It has no type until PostgreSQL works out what is needed, so `'5'` can become a number:

```sql
SELECT '5' + 3 AS literal,
       '5' || 3 AS joined;
```

```text
 literal | joined
---------+--------
       8 | 53
(1 row)
```

A value that is already `text` does not get this treatment:

```sql
SELECT '5'::text + 3;
```

```text
ERROR:  operator does not exist: text + integer
LINE 1: SELECT '5'::text + 3;
                         ^
HINT:  No operator matches the given name and argument types. You might need to add explicit type casts.
```

The hint suggests what to do. Errors of this form, *operator does not exist*, almost always mean that two types do not match.

### A mismatch can cost you an index

Comparing a column with a value of a "larger" type can force a conversion of the *column*, and then the index does not apply:

```sql
BEGIN;
CREATE TEMP TABLE visits AS SELECT n AS id FROM generate_series(1, 50000) AS n;
CREATE INDEX visits_id ON visits (id);
ANALYZE visits;
EXPLAIN (COSTS OFF) SELECT * FROM visits WHERE id = 42;
EXPLAIN (COSTS OFF) SELECT * FROM visits WHERE id = 42.0;
ROLLBACK;
```

```text
BEGIN
SELECT 50000
CREATE INDEX
ANALYZE
                QUERY PLAN
-------------------------------------------
 Index Only Scan using visits_id on visits
   Index Cond: (id = 42)
(2 rows)

            QUERY PLAN
----------------------------------
 Seq Scan on visits
   Filter: ((id)::numeric = 42.0)
(2 rows)

ROLLBACK
```

`42.0` is `numeric`, so every `id` was converted for the comparison, and the whole table was read. Nobody writes `42.0` by hand, but a program that sends the number as a decimal or float does exactly this. In Java, calling `setBigDecimal` or `setDouble` for an `integer` column is enough ([Module 23](../23-application-integration/01-parameterised-queries-and-sql-injection.md#data-types-between-java-and-postgresql)). If a simple lookup is unexpectedly slow, compare the types of the column and the parameter.

## Checking before converting

Imported data is often text that *should* contain numbers or dates. One bad value makes the entire query fail. `pg_input_is_valid` (since PostgreSQL 16) tests a value without raising an error:

```sql
\pset null '(null)'
SELECT raw,
       pg_input_is_valid(raw, 'numeric') AS valid,
       CASE WHEN pg_input_is_valid(raw, 'numeric') THEN raw::numeric END AS price
FROM (VALUES ('12.50'), (' 8 '), ('12,50'), ('n/a'), ('')) AS import (raw);
```

```text
Null display is "(null)".
  raw  | valid | price
-------+-------+--------
 12.50 | t     |  12.50
  8    | t     |      8
 12,50 | f     | (null)
 n/a   | f     | (null)
       | f     | (null)
(5 rows)
```

`CASE` ensures that only valid text is converted. A cast allows spaces around a number, which is why `' 8 '` is valid.

```mermaid
flowchart LR
    A["Imported file"] --> B["Staging table<br/>every column is text"]
    B --> C{"Valid for<br/>the target type?"}
    C -->|Yes| D["Convert and insert<br/>into the real table"]
    C -->|No| E["Set aside for review,<br/>with the reason"]
```

This is the usual approach to imports: load everything as text, check it with queries, then convert. `pg_input_error_info(raw, 'numeric')` returns the message that the cast would have raised, which is helpful for the review list. Do not turn bad values into `NULL` without recording it, or nobody will know that data was lost.

## coalesce: replacing NULL

`coalesce` returns its first argument that is not `NULL`:

```sql
SELECT first_name,
       coalesce(city, 'not given') AS city
FROM customers
WHERE customer_id IN (4, 5)
ORDER BY customer_id;
```

```text
 first_name |   city
------------+-----------
 Daniel     | Seoul
 Elena      | not given
(2 rows)
```

It takes any number of arguments, so it can express a chain of preferences: `coalesce(mobile, home_phone, office_phone, 'no number')`. It stops at the first value it finds, and does not evaluate the rest.

All arguments must have a common type, as in `CASE`. For a number with a text fallback, convert it: `coalesce(published_year::text, 'unknown')`.

### Zero is not the same as unknown

`coalesce(x, 0)` is so convenient that people add it without thinking. It is right where nothing really means zero, such as the total of no sales:

```sql
\pset null '(null)'
SELECT sum(quantity) AS total,
       coalesce(sum(quantity), 0) AS total_or_zero
FROM order_items
WHERE book_id = 12;
```

```text
Null display is "(null)".
 total  | total_or_zero
--------+---------------
 (null) |             0
(1 row)
```

Inside an average, it changes the answer. Suppose three people were asked for a rating and one did not reply:

```sql
SELECT round(avg(rating), 2) AS of_those_who_answered,
       round(avg(coalesce(rating, 0)), 2) AS missing_counted_as_zero
FROM (VALUES (5), (4), (NULL)) AS answers (rating);
```

```text
 of_those_who_answered | missing_counted_as_zero
-----------------------+-------------------------
                  4.50 |                    3.00
(1 row)
```

The second figure treats silence as the worst possible rating. Before replacing `NULL`, ask what it means in this column.

## nullif: creating NULL

`nullif(a, b)` returns `NULL` if the two are equal, and `a` otherwise. It has two main uses.

**Preventing division by zero**, as in [Numeric Functions](02-numeric-functions.md#percentages): `total / nullif(count, 0)`.

**Turning placeholders into real missing values.** Web forms often send an empty string for a field left blank:

```sql
\pset null '(null)'
SELECT raw,
       coalesce(raw, 'none') AS coalesce_only,
       coalesce(nullif(trim(raw), ''), 'none') AS cleaned
FROM (VALUES ('Paris'), (''), ('   '), (NULL)) AS form (raw);
```

```text
Null display is "(null)".
  raw   | coalesce_only | cleaned
--------+---------------+---------
 Paris  | Paris         | Paris
        |               | none
        |               | none
 (null) | none          | none
(4 rows)
```

`coalesce` alone lets empty strings through, because they are values. The combination `coalesce(nullif(trim(x), ''), ...)` treats empty, blank and missing the same. It is better still to store `NULL` in the first place.

## greatest and least with NULL

In PostgreSQL these ignore `NULL`, and return it only if every argument is `NULL`:

```sql
SELECT greatest(date '2025-03-01', NULL, date '2025-05-01') AS latest,
       greatest(NULL::date, NULL) IS NULL AS all_missing;
```

```text
   latest   | all_missing
------------+-------------
 2025-05-01 | t
(1 row)
```

This suits questions such as "the most recent of these three dates". It differs from ordinary operators, for which `NULL` is contagious, and from several other databases.

Two related functions, `num_nulls(a, b, c)` and `num_nonnulls(a, b, c)`, count missing values. They make neat constraints, such as "exactly one of these must be filled in":

```text
CHECK (num_nonnulls(customer_id, supplier_id) = 1)
```

## Choosing the right tool

| Situation | Use |
|---|---|
| Show something in place of `NULL` | `coalesce(x, value)` |
| Treat a certain value as missing | `nullif(x, value)` |
| Compare two values, either of which may be `NULL` | `x IS DISTINCT FROM y` |
| Convert, and fail if the text is bad | `x::type` |
| Convert, and handle bad text | `pg_input_is_valid` with `CASE` |
| Read a date in a particular format | `to_date(x, pattern)` |

## Differences in other databases

- **Casting:** `::` works in PostgreSQL and a few related systems. `CAST` works everywhere. SQL Server has `TRY_CAST`, which returns `NULL` on failure.
- **Automatic conversion:** MySQL and SQL Server convert text to numbers when comparing. In MySQL, `'abc' = 0` is true. PostgreSQL raises an error.
- **`coalesce`** is standard. `IFNULL` in MySQL, `ISNULL` in SQL Server and `NVL` in Oracle are older versions with two arguments.

## Common mistakes

- **Expecting a cast to `integer` to cut off decimals.** It rounds.
- **Casting a whole column of imported text without checking it.**
- **Replacing `NULL` with 0 before averaging.**
- **Using `coalesce` on empty strings.** They are not `NULL`.
- **Putting `coalesce` around a column in `WHERE`**, which prevents the use of an index: `coalesce(city, '') = 'London'` should be `city = 'London'`.

## Interview questions

<details>
<summary><strong>1. What is the difference between <code>coalesce</code> and <code>nullif</code>?</strong></summary>

They work in opposite directions. `coalesce(a, b, ...)` returns the first argument that is not `NULL`, so it replaces missing values. `nullif(a, b)` returns `NULL` when `a = b`, so it turns a particular value into a missing one. They are often combined: `coalesce(nullif(x, ''), 'none')`.

</details>

<details>
<summary><strong>2. A query on an indexed <code>integer</code> column is slow when run from the application, but fast in <code>psql</code>. What might explain this?</strong></summary>

The application may send the parameter as another type, such as `numeric` or `double precision`. The column is then converted for each row, and the index cannot be used. Check the types with the driver's logs or with `auto_explain`, which writes the plans of slow queries to the server log ([Module 20](../20-query-planner/02-reading-explain-analyze.md#plans-from-production)), and send an integer, or cast the *parameter* in the query. Another possible cause is a [generic plan](../20-query-planner/01-how-the-planner-works.md#custom-and-generic-plans) for a prepared statement, made without knowing the values.

</details>

<details>
<summary><strong>3. How would you import a CSV file in which some numbers are invalid?</strong></summary>

Load it into a staging table with `text` columns. Find invalid values with `pg_input_is_valid`, or a regular expression on older versions, and record them with the reason. Insert the valid rows into the real table with explicit casts, all in one transaction. The original values remain available for correction.

</details>

<details>
<summary><strong>4. Is <code>avg(coalesce(x, 0))</code> the same as <code>coalesce(avg(x), 0)</code>?</strong></summary>

No. The first counts missing values as zeros, which lowers the average. The second calculates the average of the known values, and uses 0 only if there are none at all. They agree only when no value is missing, when every value is, or when the average of the known values is zero. For a table without rows they differ too: the first gives `NULL`, and the second 0.

</details>

## Exercises

**1.** Without running them, predict which of these fail: (a) `'7' + 1`, (b) `7 || 'up'`, (c) `'seven'::integer`, (d) `7.5::integer`, (e) `'7.5'::integer`, (f) `'yes'::boolean`.

<details>
<summary>Show answer</summary>

(c) and (e) fail.

```sql
SELECT '7' + 1 AS a, 7 || 'up' AS b, 7.5::integer AS d, 'yes'::boolean AS f;
```

```text
 a |  b  | d | f
---+-----+---+---
 8 | 7up | 8 | t
(1 row)
```

In (d), a number is rounded. In (e), text is read as an integer, and a decimal point is not allowed there.

</details>

**2.** List books 10 to 12 with their publication year, showing "undated" where it is missing.

<details>
<summary>Show answer</summary>

```sql
SELECT title, coalesce(published_year::text, 'undated') AS published
FROM books
WHERE book_id >= 10
ORDER BY book_id;
```

```text
         title          | published
------------------------+-----------
 Mountains Without Maps | 2024
 Collected Folk Tales   | undated
 The Quiet Algorithm    | 2025
(3 rows)
```

Without `::text`, PostgreSQL would try to read `'undated'` as an integer and fail.

</details>

**3.** From the texts `'2025-07-04'`, `'2025-02-30'`, `'tomorrow'` and `'soon'`, convert the valid dates and show `NULL` for the others. One of the results may surprise you.

<details>
<summary>Show answer</summary>

```sql
SELECT raw,
       pg_input_is_valid(raw, 'date') AS valid
FROM (VALUES ('2025-07-04'), ('2025-02-30'), ('tomorrow'), ('soon')) AS t (raw);
```

```text
    raw     | valid
------------+-------
 2025-07-04 | t
 2025-02-30 | f
 tomorrow   | t
 soon       | f
(4 rows)
```

To convert, use `CASE WHEN pg_input_is_valid(raw, 'date') THEN raw::date END`. PostgreSQL accepts a few special words as dates, among them `today`, `tomorrow` and `infinity`. If your data should contain only ISO dates, also test the format: `raw ~ '^\d{4}-\d{2}-\d{2}$'`.

</details>

## Summary

- `::` and `CAST` convert explicitly, and fail if they cannot. Casting to `integer` rounds.
- PostgreSQL converts automatically only when it is safe. A mismatched parameter type can disable an index.
- Check imported text with `pg_input_is_valid` before converting it.
- `coalesce` replaces `NULL`, and `nullif` creates it.
- Before you replace `NULL` with zero, ask what it means.

---

Previous: [CASE Expressions](04-case-expressions.md) | [Module 5 contents](README.md) | Next: [Aggregate Functions](../06-aggregation/01-aggregate-functions.md)
