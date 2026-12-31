# NULL and Three-Valued Logic

Previous: [Schemas and the Search Path](02-schemas-and-search-path.md) | [Module 2 contents](README.md) | Next: [Relational Algebra](04-relational-algebra.md)

`NULL` marks a value that is missing. It looks harmless, and it is behind more wrong query results than any other feature of SQL. The queries do not fail. They return an answer that is quietly incomplete. This chapter explains the one rule from which all of this behaviour follows, and then the places where it catches people.

Most results in this chapter show `NULL` as `(null)`. To see the same, run this once in your session:

```sql
\pset null '(null)'
```

```text
Null display is "(null)".
```

**You will learn to:**

- predict the result of any comparison that involves `NULL`
- use the truth tables for `AND`, `OR` and `NOT`
- find and fix the `<>`, `NOT IN` and `count` traps
- decide whether a column should allow `NULL`

## What NULL means

`NULL` is not zero, not an empty string and not `false`. It is a marker saying that there is no value. The reason varies:

| Reason | Example in the bookstore |
|---|---|
| **Unknown**: a value exists, but we do not have it | `customers.city` for Elena |
| **Not applicable**: there is no value to have | `employees.manager_id` for the chief executive |
| **Not yet**: the value will exist later | `price_history.valid_to` for a current price |

The database cannot tell these apart. The column's design and documentation have to.

## The one rule

Read `NULL` as "I don't know". Is an unknown number equal to 5? I don't know. Are two unknown numbers equal to each other? I don't know that either.

```sql
\pset null '(null)'
SELECT NULL = 5     AS equal_to_5,
       NULL <> 5    AS not_equal_to_5,
       NULL = NULL  AS equal_to_null,
       NULL + 1     AS plus_one,
       'a' || NULL  AS joined_text;
```

```text
Null display is "(null)".
 equal_to_5 | not_equal_to_5 | equal_to_null | plus_one | joined_text
------------+----------------+---------------+----------+-------------
 (null)     | (null)         | (null)        |   (null) | (null)
(1 row)
```

Any ordinary comparison or calculation with `NULL` gives `NULL`. A condition can therefore have *three* outcomes: true, false and **unknown**. (PostgreSQL shows an unknown condition as `NULL`.)

To ask whether a value is missing, use the operator made for it:

```sql
SELECT first_name FROM customers WHERE city = NULL;
SELECT first_name FROM customers WHERE city IS NULL ORDER BY first_name;
```

```text
 first_name
------------
(0 rows)

 first_name
------------
 Elena
 Jack
(2 rows)
```

The first query can never return a row, whatever the table contains.

## Three-valued logic

![Truth tables. AND is false if either side is false. OR is true if either side is true. NOT unknown is unknown.](images/three-valued-logic.svg)

*Figure 1. `AND`, `OR` and `NOT` with three values.*

You do not need to memorise the tables. Ask whether the unknown side could change the answer:

- `false AND unknown` is **false**, because `false AND` anything is false.
- `true AND unknown` is **unknown**, because it depends on the missing value.
- `true OR unknown` is **true**, because `true OR` anything is true.
- `NOT unknown` is **unknown**. The opposite of "I don't know" is still "I don't know".

What happens to an unknown result depends on where it occurs:

| Where | True | False | Unknown |
|---|---|---|---|
| `WHERE`, `HAVING`, `ON` | Kept | Dropped | **Dropped** |
| `CHECK` constraint | Accepted | Rejected | **Accepted** |
| `CASE WHEN` | Branch taken | Next branch | **Next branch** |

The first two rows point in opposite directions. `WHERE` needs a condition to be *true*, while `CHECK` only needs it *not to be false*. So `CHECK (price >= 0)` allows a `NULL` price. Add `NOT NULL` if that is not what you want.

## Trap 1: "not equal" leaves rows out

How many customers are there in London, and how many are not?

```sql
SELECT count(*) FILTER (WHERE city = 'London')  AS in_london,
       count(*) FILTER (WHERE city <> 'London') AS not_in_london,
       count(*) AS everyone
FROM customers;
```

```text
 in_london | not_in_london | everyone
-----------+---------------+----------
         2 |             6 |       10
(1 row)
```

Two and six do not make ten. Elena and Jack have no city, so both conditions are unknown for them, and both filters leave them out. A row can fail a condition *and* its opposite.

`IS DISTINCT FROM` compares values and treats `NULL` as an ordinary, comparable thing. It always gives true or false. (This result uses the default display, so the missing cities of Elena and Jack are empty spaces.)

```sql
SELECT first_name, city
FROM customers
WHERE city IS DISTINCT FROM 'London'
ORDER BY customer_id;
```

```text
 first_name |  city
------------+--------
 Asha       | Mumbai
 Chloe      | Paris
 Daniel     | Seoul
 Elena      |
 Farid      | Dubai
 Hiro       | Tokyo
 Isabel     | Lisbon
 Jack       |
(8 rows)
```

| `a` | `b` | `a = b` | `a IS NOT DISTINCT FROM b` |
|---|---|---|---|
| 1 | 1 | true | true |
| 1 | 2 | false | false |
| 1 | `NULL` | unknown | false |
| `NULL` | `NULL` | unknown | true |

> [!TIP]
> `IS DISTINCT FROM` is the right way to detect changes, for example in a trigger or a data import, where a value may change to or from `NULL`.

## Trap 2: `NOT IN` returns nothing

Which customers have never placed an order? This looks right:

```sql
SELECT first_name
FROM customers
WHERE customer_id NOT IN (SELECT customer_id FROM orders);
```

```text
 first_name
------------
(0 rows)
```

No rows, although Isabel and Jack have never ordered. The guest orders are the cause: their `customer_id` is `NULL`. For Isabel, customer 9, the condition expands to:

```text
9 <> 1  AND  9 <> 2  AND  ...  AND  9 <> NULL
 true         true                    unknown      =>  unknown
```

Isabel cannot be "not in" a list that contains an unknown value, because that value might be 9. A single `NULL` in the subquery makes the whole result empty.

`NOT EXISTS` asks a different question, whether there is a matching row, and has no such problem:

```sql
SELECT c.first_name
FROM customers AS c
WHERE NOT EXISTS (
    SELECT 1 FROM orders AS o WHERE o.customer_id = c.customer_id
)
ORDER BY c.first_name;
```

```text
 first_name
------------
 Isabel
 Jack
(2 rows)
```

Prefer `NOT EXISTS` to `NOT IN` with a subquery, always. The query with `NOT IN` may pass every test and then break in production on the day the first `NULL` arrives.

Plain `IN` is safer. A `NULL` in the list cannot hide a real match, since `true OR unknown` is true.

## Trap 3: aggregates skip NULL

`count(*)` counts rows. `count(column)` counts rows in which that column has a value:

```sql
SELECT count(*) AS customers,
       count(city) AS with_a_city,
       count(DISTINCT city) AS different_cities
FROM customers;
```

```text
 customers | with_a_city | different_cities
-----------+-------------+------------------
        10 |           8 |                7
(1 row)
```

`sum`, `avg`, `min` and `max` skip `NULL` too. For an average this changes the meaning, because skipped rows are not counted in the divisor. (`VALUES` makes a small table on the spot, here called `t` with one column, `score`.)

```sql
SELECT avg(score) AS missing_skipped,
       avg(coalesce(score, 0)) AS missing_as_zero
FROM (VALUES (10), (20), (NULL)) AS t (score);
```

```text
   missing_skipped   |   missing_as_zero
---------------------+---------------------
 15.0000000000000000 | 10.0000000000000000
(1 row)
```

Neither answer is wrong. They answer different questions: "average of the scores we have" and "average if a missing score counts as zero". Decide which one you mean.

One more surprise: over *no rows at all*, `count` returns 0 but `sum` returns `NULL`.

```sql
\pset null '(null)'
SELECT count(*) AS orders, sum(amount) AS total
FROM payments
WHERE method = 'card' AND amount > 1000;
```

```text
Null display is "(null)".
 orders | total
--------+--------
      0 | (null)
(1 row)
```

If a report should show 0, write `coalesce(sum(amount), 0)`.

## Where NULLs count as the same

`=` never treats two `NULL`s as equal, but some operations must put them somewhere, and they treat them as one group:

| Operation | Treatment of `NULL` |
|---|---|
| `GROUP BY` | All in one group |
| `DISTINCT`, `UNION`, `INTERSECT`, `EXCEPT` | Duplicates of each other |
| `ORDER BY` | Together, last in ascending order by default |
| `UNIQUE` constraint | **Different** from each other by default |

```sql
\pset null '(null)'
SELECT city, count(*) AS customers
FROM customers
GROUP BY city
ORDER BY customers DESC, city NULLS LAST;
```

```text
Null display is "(null)".
  city  | customers
--------+-----------
 London |         2
 (null) |         2
 Dubai  |         1
 Lisbon |         1
 Mumbai |         1
 Paris  |         1
 Seoul  |         1
 Tokyo  |         1
(8 rows)
```

**Sorting.** PostgreSQL treats `NULL` as larger than every value. It comes last in ascending order and, less conveniently, *first* in descending order. State what you want with `NULLS FIRST` or `NULLS LAST`. MySQL, SQL Server and SQLite treat `NULL` as smaller, so their defaults are the reverse.

**Unique constraints.** By default a `UNIQUE` column accepts any number of `NULL`s, since none equals another. PostgreSQL 15 added `UNIQUE NULLS NOT DISTINCT`, which allows only one:

```sql
BEGIN;
CREATE TEMP TABLE coupons (code text UNIQUE NULLS NOT DISTINCT);
INSERT INTO coupons VALUES (NULL);
INSERT INTO coupons VALUES (NULL);
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 1
ERROR:  duplicate key value violates unique constraint "coupons_code_key"
DETAIL:  Key (code)=(null) already exists.
ROLLBACK
```

## Working with NULL

| Tool | Does | Example |
|---|---|---|
| `coalesce(a, b, ...)` | Returns the first value that is not `NULL` | `coalesce(city, 'Unknown')` |
| `nullif(a, b)` | Returns `NULL` if the two are equal, otherwise `a` | `nullif(stock, 0)` |
| `concat(a, b, ...)` | Joins text, ignoring `NULL` | `concat(first_name, ' ', city)` |
| `IS [NOT] DISTINCT FROM` | Compares, treating `NULL` as a value | `old IS DISTINCT FROM new` |

`nullif` neatly avoids division by zero, because dividing by `NULL` gives `NULL` instead of an error:

```sql
\pset null '(null)'
SELECT title, stock, round(price / nullif(stock, 0), 2) AS price_per_copy
FROM books
WHERE book_id IN (5, 7)
ORDER BY book_id;
```

```text
Null display is "(null)".
         title         | stock | price_per_copy
-----------------------+-------+----------------
 The Last Cartographer |     0 |         (null)
 Rivers of Lagos       |     9 |           2.00
(2 rows)
```

Use `coalesce` for display and for deliberate calculations. Avoid placing it around a column in `WHERE` out of habit: `WHERE coalesce(city, '') = 'London'` prevents PostgreSQL from using an ordinary index on `city`.

### NULL and the empty string

In PostgreSQL, `''` is a real value: text of length zero. `''` and `NULL` are different, and mixing them in one column means that every query must check for both. Choose one, and enforce it. For example, `CHECK (city <> '')` rejects empty strings but allows `NULL`.

Oracle treats an empty string as `NULL`, which often surprises people moving between the two.

## Should a column allow NULL?

Columns allow `NULL` unless you say otherwise. A better habit is the reverse: write `NOT NULL` on every column, and leave it off only when you can say what a missing value would mean.

- **Allow it** when absence is normal and has one clear meaning, such as `manager_id` for the head of the company.
- **Do not allow it** when the application always supplies a value. A missing one is then a bug, and the constraint reports it at once.
- **Avoid replacement values** such as `-1`, `'N/A'` or `1900-01-01`. They pass every check and corrupt every average. `NULL` is at least honest.
- **Consider a separate table** when a group of columns is always `NULL` together. That usually means they describe a different thing.
- **Take care with booleans.** A nullable boolean has three states. If all three are meaningful, a text column with named states is clearer.

## Common mistakes

- **Writing `= NULL` or `<> NULL`.** Use `IS NULL` and `IS NOT NULL`.
- **Expecting a condition and its opposite to cover every row.**
- **Using `NOT IN` with a subquery.** Use `NOT EXISTS`.
- **Using `count(column)` to count rows.** Use `count(*)`.
- **Building text with `||` from nullable columns.** One `NULL` makes the whole result `NULL`.
- **Assuming that `CHECK` implies `NOT NULL`.**

## Interview questions

<details>
<summary><strong>1. Why does <code>NULL = NULL</code> not return true?</strong></summary>

`NULL` stands for an unknown value, and whether two unknown values are equal is itself unknown. The comparison therefore returns `NULL`. To test for a missing value, use `IS NULL`. To compare two values that may both be missing, use `IS NOT DISTINCT FROM`.

</details>

<details>
<summary><strong>2. What is wrong with <code>WHERE id NOT IN (SELECT parent_id FROM t)</code>?</strong></summary>

If any `parent_id` is `NULL`, the query returns no rows. `NOT IN` is a chain of `<>` comparisons joined by `AND`, and a comparison with `NULL` is unknown, so the whole condition can never be true. `NOT EXISTS` with a correlated condition gives the intended result, and PostgreSQL can usually plan it more efficiently as an anti join.

</details>

<details>
<summary><strong>3. What is the difference between <code>count(*)</code>, <code>count(1)</code> and <code>count(column)</code>?</strong></summary>

`count(*)` and `count(1)` both count rows and return the same result. `count(column)` counts only the rows where the column is not `NULL`. `count(DISTINCT column)` counts the different non-`NULL` values.

</details>

<details>
<summary><strong>4. Can a <code>UNIQUE</code> column contain several <code>NULL</code>s?</strong></summary>

In PostgreSQL, yes, by default, because `NULL`s are not considered equal. Since version 15 you can declare `UNIQUE NULLS NOT DISTINCT` to allow only one. MySQL and SQLite also allow several. SQL Server allows only one.

</details>

<details>
<summary><strong>5. How do <code>WHERE</code> and <code>CHECK</code> treat an unknown result?</strong></summary>

In opposite ways. `WHERE` keeps a row only if the condition is true, so unknown rows are dropped. `CHECK` rejects a row only if the condition is false, so unknown rows are accepted. That is why `CHECK (price > 0)` does not prevent a `NULL` price.

</details>

## Exercises

**1.** Predict the result of each expression, then run the query: `NULL OR true`, `NULL AND false`, `NOT (NULL = 1)`, `NULL IS NULL`, `1 IN (1, NULL)`, `2 IN (1, NULL)`.

<details>
<summary>Show answer</summary>

```sql
\pset null '(null)'
SELECT NULL OR true    AS a,
       NULL AND false  AS b,
       NOT (NULL = 1)  AS c,
       NULL IS NULL    AS d,
       1 IN (1, NULL)  AS e,
       2 IN (1, NULL)  AS f;
```

```text
Null display is "(null)".
 a | b |   c    | d | e |   f
---+---+--------+---+---+--------
 t | f | (null) | t | t | (null)
(1 row)
```

In `e`, a match was found, so the `NULL` does not matter. In `f`, the missing value might have been 2, so the answer is unknown.

</details>

**2.** List the reviews that are not rated 5 *and* have no comment. Then explain why `WHERE comment <> 'Good diagrams.'` would leave those reviews out.

<details>
<summary>Show answer</summary>

```sql
SELECT review_id, book_id, rating
FROM reviews
WHERE rating <> 5 AND comment IS NULL
ORDER BY review_id;
```

```text
 review_id | book_id | rating
-----------+---------+--------
         5 |      10 |      3
        10 |       7 |      4
(2 rows)
```

When `comment` is `NULL`, `comment <> 'Good diagrams.'` is unknown, so `WHERE` drops the row, even though the comment is plainly not that text.

</details>

**3.** Show each author's name and country, with "Unknown" where the country is missing, and the unknown ones listed first.

<details>
<summary>Show answer</summary>

```sql
SELECT name, coalesce(country, 'Unknown') AS country
FROM authors AS a
ORDER BY a.country NULLS FIRST, name;
```

```text
     name     |    country
--------------+----------------
 Pavel Novak  | Unknown
 Hannah Weiss | Germany
 Meera Nair   | India
 Lucia Romano | Italy
 Kenji Mori   | Japan
 Samuel Okoro | Nigeria
 Thomas Reed  | United Kingdom
 Olivia Grant | United States
 Ruth Adler   | United States
(9 rows)
```

`ORDER BY a.country` sorts by the original column, in which Pavel's country is `NULL`. Plain `ORDER BY country` would sort by the output column of the same name, where "Unknown" is ordinary text and would be placed alphabetically.

</details>

**4.** A colleague runs `SELECT sum(amount) FROM payments WHERE status = 'failed' AND method = 'wallet'`, gets an empty cell, and concludes that some failed wallet payments were saved without an amount. Is that the right conclusion? How would you check?

<details>
<summary>Show answer</summary>

Probably not. `sum` returns `NULL` in two situations: rows matched but every amount was `NULL`, or no rows matched at all. Counting separates them:

```sql
SELECT count(*) AS matching_payments,
       count(amount) AS with_an_amount
FROM payments
WHERE status = 'failed' AND method = 'wallet';
```

```text
 matching_payments | with_an_amount
-------------------+----------------
                 0 |              0
(1 row)
```

There are no failed wallet payments. The table definition would have settled it too: `amount` is `NOT NULL`, so a payment can never be saved without one.

</details>

## Summary

- `NULL` means "no value". Comparing or calculating with it gives unknown.
- `WHERE` keeps only rows for which the condition is true. `CHECK` rejects only those for which it is false.
- `<>` misses `NULL`s, and `NOT IN` fails completely if the subquery returns one. Use `IS DISTINCT FROM` and `NOT EXISTS`.
- `count(*)` counts rows, and `count(column)` counts values. Other aggregates skip `NULL`.
- Make columns `NOT NULL` by default, and allow `NULL` only where you can say what it means.

---

Previous: [Schemas and the Search Path](02-schemas-and-search-path.md) | [Module 2 contents](README.md) | Next: [Relational Algebra](04-relational-algebra.md)
