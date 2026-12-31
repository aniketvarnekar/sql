# Filtering with WHERE

Previous: [SELECT and Expressions](01-select-and-expressions.md) | [Module 4 contents](README.md) | Next: [Pattern Matching and Regex](03-pattern-matching-and-regex.md)

`WHERE` decides which rows a query works on. The conditions look like those in any programming language, which is exactly why the differences catch people out. `AND` and `OR` combine in a way you may not intend, `NULL` drops rows without a word, and conditions do not run in the order you wrote them.

**You will learn to:**

- write conditions with comparisons, `IN` and `BETWEEN`
- combine them safely with `AND`, `OR` and `NOT`
- filter correctly when values may be missing
- write filters that can use an index
- handle optional search filters

## Comparisons

| Operator | Meaning |
|---|---|
| `=` | Equal. A single sign, not `==` |
| `<>` or `!=` | Not equal. `<>` is the standard form |
| `<`, `<=`, `>`, `>=` | Less than, greater than, and so on |

```sql
SELECT title, price
FROM books
WHERE price >= 30
ORDER BY price;
```

```text
            title            | price
-----------------------------+-------
 Queries in Practice         | 34.50
 Data Structures Illustrated | 38.00
 Designing Small Systems     | 42.00
(3 rows)
```

They work on text and dates as well as numbers:

```sql
SELECT first_name, joined_on
FROM customers
WHERE joined_on >= '2025-05-01'
ORDER BY joined_on;
```

```text
 first_name | joined_on
------------+------------
 Isabel     | 2025-05-09
 Jack       | 2025-06-30
(2 rows)
```

Comparisons cannot be chained. `10 < price < 20` is an error in PostgreSQL. Write `price > 10 AND price < 20`.

## Combining conditions

`AND` requires both sides to be true, `OR` at least one, and `NOT` reverses a condition. When they are mixed, `NOT` is applied first, then `AND`, then `OR`.

Suppose you want books from the Literary (4) or Travel (6) category that cost less than 15:

```sql
SELECT title, category_id, price
FROM books
WHERE category_id = 4 OR category_id = 6 AND price < 15
ORDER BY book_id;
```

```text
         title         | category_id | price
-----------------------+-------------+-------
 The Last Cartographer |           4 | 14.50
 The Glass Orchard     |           4 | 12.99
(2 rows)
```

This happens to look right. Now ask for the same with the categories the other way round:

```sql
SELECT title, category_id, price
FROM books
WHERE category_id = 6 OR category_id = 4 AND price < 15
ORDER BY book_id;
```

```text
         title          | category_id | price
------------------------+-------------+-------
 A Winter in Kyoto      |           6 | 18.00
 The Last Cartographer  |           4 | 14.50
 The Glass Orchard      |           4 | 12.99
 Mountains Without Maps |           6 | 16.75
(4 rows)
```

Two books that cost more than 15 appear. `AND` binds more tightly, so the price condition belongs only to the category next to it:

```mermaid
flowchart TD
    subgraph written["As PostgreSQL reads it"]
        o1["OR"] --> a1["category_id = 6"]
        o1 --> n1["AND"]
        n1 --> b1["category_id = 4"]
        n1 --> c1["price < 15"]
    end
    subgraph meant["As it was meant"]
        n2["AND"] --> o2["OR"]
        n2 --> c2["price < 15"]
        o2 --> a2["category_id = 6"]
        o2 --> b2["category_id = 4"]
    end
```

The first query had the same fault. The data simply did not reveal it, which is what makes this mistake dangerous. Use parentheses whenever `AND` and `OR` meet:

```sql
SELECT title, category_id, price
FROM books
WHERE (category_id = 6 OR category_id = 4) AND price < 15
ORDER BY book_id;
```

```text
         title         | category_id | price
-----------------------+-------------+-------
 The Last Cartographer |           4 | 14.50
 The Glass Orchard     |           4 | 12.99
(2 rows)
```

## Lists with IN

`IN` tests a value against a list, and replaces a chain of `OR`:

```sql
SELECT order_id, status
FROM orders
WHERE status IN ('pending', 'cancelled')
ORDER BY order_id;
```

```text
 order_id |  status
----------+-----------
        5 | cancelled
       13 | pending
       14 | pending
(3 rows)
```

A common beginner's attempt is `WHERE status = 'pending' OR 'cancelled'`. Each side of `OR` must be a complete condition, and PostgreSQL rejects it:

```sql
SELECT order_id FROM orders WHERE status = 'pending' OR 'cancelled';
```

```text
ERROR:  invalid input syntax for type boolean: "cancelled"
LINE 1: ... order_id FROM orders WHERE status = 'pending' OR 'cancelled...
                                                             ^
```

The message is about booleans because PostgreSQL tries to read `'cancelled'` as true or false. MySQL accepts the statement and silently does something else.

## Ranges with BETWEEN

`BETWEEN` includes both ends:

```sql
SELECT title, price
FROM books
WHERE price BETWEEN 14.50 AND 18.00
ORDER BY price, book_id;
```

```text
         title          | price
------------------------+-------
 The Last Cartographer  | 14.50
 Mountains Without Maps | 16.75
 A Winter in Kyoto      | 18.00
 Rivers of Lagos        | 18.00
(4 rows)
```

The smaller value must come first. `BETWEEN 18 AND 14.50` matches nothing, without an error.

Do not use `BETWEEN` for timestamps, because it loses most of the last day. Use `>=` and `<`, as explained in [Dates, Times and Time Zones](../03-data-types/03-dates-times-and-time-zones.md#filtering-by-time).

## Missing values

`WHERE` keeps a row only if the condition is **true**. Rows for which it is false *or unknown* are dropped. A comparison with `NULL` is unknown, so this query does not return "everyone outside London":

```sql
SELECT count(*) FILTER (WHERE city = 'London') AS london,
       count(*) FILTER (WHERE city <> 'London') AS not_london,
       count(*) AS everyone
FROM customers;
```

```text
 london | not_london | everyone
--------+------------+----------
      2 |          6 |       10
(1 row)
```

Two and six do not make ten. The two customers without a city are in neither group. If you want them included, say so:

```sql
\pset null '(null)'
SELECT first_name, city
FROM customers
WHERE city IS DISTINCT FROM 'London'
ORDER BY customer_id;
```

```text
Null display is "(null)".
 first_name |  city
------------+--------
 Asha       | Mumbai
 Chloe      | Paris
 Daniel     | Seoul
 Elena      | (null)
 Farid      | Dubai
 Hiro       | Tokyo
 Isabel     | Lisbon
 Jack       | (null)
(8 rows)
```

| You want | Write |
|---|---|
| Rows with no value | `city IS NULL` |
| Rows with a value | `city IS NOT NULL` |
| Everything except London, including unknown | `city IS DISTINCT FROM 'London'` |
| Rows not in a list that might contain `NULL` | `NOT EXISTS`, not `NOT IN` ([Module 8](../08-subqueries-ctes-and-set-operations/03-exists-in-any-and-all.md#null-in-the-set)) |

For any `<>` or `NOT` filter, make a habit of asking: what should happen to the rows where this is `NULL`?

## The order of conditions is not guaranteed

In most languages, `a && b` skips `b` if `a` is false. Programmers rely on this to guard against errors, for example by checking for zero before dividing. **SQL makes no such promise.** PostgreSQL may test conditions in whichever order it expects to be cheapest.

So this query is unsafe, even if it works today:

```text
WHERE stock <> 0 AND price / stock > 1
```

Make the dangerous expression safe by itself:

```sql
SELECT title, price, stock
FROM books
WHERE price / nullif(stock, 0) > 1.5
ORDER BY book_id;
```

```text
            title            | price | stock
-----------------------------+-------+-------
 Designing Small Systems     | 42.00 |    18
 Rivers of Lagos             | 18.00 |     9
 Data Structures Illustrated | 38.00 |    15
(3 rows)
```

`nullif(stock, 0)` turns 0 into `NULL`. The division then gives `NULL` instead of an error, and the row is dropped. `CASE` also works, because it does evaluate its conditions in order, with [two exceptions](../05-functions-and-expressions/04-case-expressions.md#evaluation-order-and-its-limits) covered in Module 5.

## Filters that can use an index

An index on a column is like the index of a book: entries are sorted by the column's *values*. If you wrap the column in a function or calculation, the index no longer applies.

| Cannot use an index on the column | Can |
|---|---|
| `WHERE price * 1.2 > 30` | `WHERE price > 30 / 1.2` |
| `WHERE ordered_at::date = '2025-07-04'` | `WHERE ordered_at >= '2025-07-04' AND ordered_at < '2025-07-05'` |
| `WHERE extract(year FROM joined_on) = 2025` | `WHERE joined_on >= '2025-01-01' AND joined_on < '2026-01-01'` |
| `WHERE coalesce(city, '') = 'London'` | `WHERE city = 'London'` |

The rule is short: **keep the column alone on one side of the comparison.** Conditions that follow it are called *sargable*, from "search argument able". On a table of 12 books this makes no difference. On 12 million rows it can be the difference between milliseconds and minutes. [Module 19](../19-indexes/04-partial-and-expression-indexes.md#expression-indexes) covers indexes on expressions, for when the rule cannot be followed.

## Optional filters

Search pages have filters that the user may leave empty. One query can handle both cases:

```sql
PREPARE find_books (numeric, integer) AS
SELECT title, price, published_year
FROM books
WHERE ($1 IS NULL OR price <= $1)
  AND ($2 IS NULL OR published_year >= $2)
ORDER BY book_id;

EXECUTE find_books(15, NULL);
EXECUTE find_books(15, 2020);
```

```text
PREPARE
         title         | price | published_year
-----------------------+-------+----------------
 The Silent Harbour    | 12.99 |           2019
 The Last Cartographer | 14.50 |           2018
 The Glass Orchard     | 12.99 |           2021
 Collected Folk Tales  |  9.99 |
(4 rows)

       title       | price | published_year
-------------------+-------+----------------
 The Glass Orchard | 12.99 |           2021
(1 row)
```

`$1` and `$2` are parameters, values sent separately from the SQL text. When one is `NULL`, its condition is true for every row, so it has no effect.

This is neat for two or three filters. With many, the planner may have to choose one plan for very different searches. Then it is better for the application to build the `WHERE` clause from only the filters in use, still passing the *values* as parameters.

> [!WARNING]
> Never paste user input into the SQL text. Text such as `' OR true --` would change the meaning of the query. This attack is called *SQL injection*, and parameters prevent it ([Module 23](../23-application-integration/01-parameterised-queries-and-sql-injection.md)).

## Differences in other databases

- **Letter case:** `WHERE city = 'london'` finds London in MySQL and SQL Server with their usual settings, but not in PostgreSQL, Oracle or SQLite.
- **Oracle** treats an empty string as `NULL`, so `WHERE city = ''` never matches anything.
- **`IS DISTINCT FROM`** is standard, and available in SQL Server since 2022. MySQL has `<=>` for null-safe equality.

## Common mistakes

- **Mixing `AND` and `OR` without parentheses.**
- **Forgetting that `<>` drops `NULL`.**
- **Writing `= NULL`** instead of `IS NULL`.
- **Relying on one condition to protect the next.**
- **Applying a function to the column** when the value could be changed instead.
- **Using double quotes for text.** `WHERE city = "London"` looks for a *column* called London.

## Interview questions

<details>
<summary><strong>1. What is the order of precedence of <code>AND</code>, <code>OR</code> and <code>NOT</code>?</strong></summary>

`NOT`, then `AND`, then `OR`. So `a OR b AND c` means `a OR (b AND c)`. Use parentheses whenever they are mixed, even where the default is what you want.

</details>

<details>
<summary><strong>2. A table has 100 rows. <code>WHERE x = 1</code> returns 30 and <code>WHERE x &lt;&gt; 1</code> returns 60. Where are the other 10?</strong></summary>

In those rows `x` is `NULL`. Both comparisons are unknown for them, and `WHERE` keeps only rows for which the condition is true. `x IS DISTINCT FROM 1` would return 70.

</details>

<details>
<summary><strong>3. What does it mean for a condition to be sargable?</strong></summary>

That the database can use it to search an ordinary index on the column. It requires the bare column on one side, compared with a value that does not depend on the row. `created_at >= '2025-01-01'` is sargable, and `date_trunc('year', created_at) = '2025-01-01'` is not, unless there is an index on that expression.

</details>

<details>
<summary><strong>4. Does SQL evaluate <code>WHERE</code> conditions from left to right?</strong></summary>

No. The order is not defined, and the planner may reorder conditions by cost or push them to a different part of the plan. You cannot use one condition to protect another from an error such as division by zero. Use `nullif` or `CASE`.

</details>

<details>
<summary><strong>5. How do you implement a search with optional filters?</strong></summary>

Either with `($1 IS NULL OR column = $1)` for each filter, or by building the `WHERE` clause in the application from the filters provided, with values always passed as parameters. The first is a single, simple statement. The second gives the planner a precise query each time, which matters on large tables with many filters.

</details>

## Exercises

**1.** Find books that are in stock, cost at most 20, and were published in 2020 or later. Then explain why "Collected Folk Tales" is missing, although it is cheap and in stock.

<details>
<summary>Show answer</summary>

```sql
SELECT title, price, published_year
FROM books
WHERE stock > 0
  AND price <= 20
  AND published_year >= 2020
ORDER BY book_id;
```

```text
         title          | price | published_year
------------------------+-------+----------------
 A Winter in Kyoto      | 18.00 |           2020
 The Glass Orchard      | 12.99 |           2021
 Mountains Without Maps | 16.75 |           2024
(3 rows)
```

Its `published_year` is `NULL`, so the last condition is unknown. To include it, use `(published_year >= 2020 OR published_year IS NULL)`, with the parentheses.

</details>

**2.** Rewrite so that an index on `hired_on` could be used: `WHERE extract(year FROM hired_on) = 2020`. Check that both give the same employees.

<details>
<summary>Show answer</summary>

```sql
SELECT first_name, hired_on,
       extract(year FROM hired_on) = 2020 AS original_condition
FROM employees
WHERE hired_on >= '2020-01-01'
  AND hired_on <  '2021-01-01'
ORDER BY hired_on;
```

```text
 first_name |  hired_on  | original_condition
------------+------------+--------------------
 Sofia      | 2020-01-13 | t
 Nina       | 2020-04-20 | t
 Tomas      | 2020-09-01 | t
(3 rows)
```

To be thorough, also confirm that no row outside this result satisfies the original condition: `count(*)` with each condition gives 3.

</details>

**3.** Find delivered orders that were placed by a guest, or placed in March 2025 by anyone. Guests have no `customer_id`.

<details>
<summary>Show answer</summary>

```sql
\pset null '(null)'
SELECT order_id, customer_id, ordered_at
FROM orders
WHERE status = 'delivered'
  AND (customer_id IS NULL
       OR (ordered_at >= '2025-03-01 00:00+00' AND ordered_at < '2025-04-01 00:00+00'))
ORDER BY order_id;
```

```text
Null display is "(null)".
 order_id | customer_id |       ordered_at
----------+-------------+------------------------
        1 |           1 | 2025-03-02 10:15:00+00
        2 |           2 | 2025-03-05 18:40:00+00
        3 |           1 | 2025-03-20 09:05:00+00
        7 |      (null) | 2025-05-14 11:55:00+00
(4 rows)
```

Without the outer parentheses, `status = 'delivered'` would apply only to the guest orders.

</details>

**4.** Someone writes `WHERE NOT (city = 'London' OR city = 'Paris')`. Rewrite it with `<>`, and say which customers neither version returns.

<details>
<summary>Show answer</summary>

`WHERE city <> 'London' AND city <> 'Paris'`. Moving `NOT` inside parentheses turns `OR` into `AND`. Neither version returns the customers whose city is `NULL`, Elena and Jack. `NOT unknown` is still unknown.

</details>

## Summary

- `WHERE` keeps rows for which the condition is true, not those for which it is unknown.
- Use parentheses whenever `AND` and `OR` are mixed.
- `BETWEEN` includes both ends, and `IN` replaces a chain of `OR`.
- The order of evaluation is not guaranteed. Make each expression safe by itself.
- Keep the column alone on one side, so that an index can be used.

---

Previous: [SELECT and Expressions](01-select-and-expressions.md) | [Module 4 contents](README.md) | Next: [Pattern Matching and Regex](03-pattern-matching-and-regex.md)
