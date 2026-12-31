# CASE Expressions

Previous: [Date and Time Functions](03-date-and-time-functions.md) | [Module 5 contents](README.md) | Next: [Casting and NULL Functions](05-casting-and-null-functions.md)

`CASE` is SQL's "if ... then ... else". Unlike the `if` statement of most languages, it is an **expression**: it produces a value, and can be used wherever a value can. That makes it far more useful than it first appears, in sorting, in totals, in updates and in constraints.

**You will learn to:**

- write both forms of `CASE`
- order the conditions correctly
- use `CASE` in `ORDER BY`, aggregates and `UPDATE`
- recognise the cases it does not protect you from

## The searched form

Each `WHEN` has its own condition. The first one that is true decides the result:

```sql
SELECT title, price,
       CASE
           WHEN price < 15 THEN 'budget'
           WHEN price < 30 THEN 'standard'
           ELSE 'premium'
       END AS price_band
FROM books
WHERE book_id <= 5
ORDER BY price;
```

```text
          title          | price | price_band
-------------------------+-------+------------
 The Silent Harbour      | 12.99 | budget
 The Last Cartographer   | 14.50 | budget
 A Winter in Kyoto       | 18.00 | standard
 Queries in Practice     | 34.50 | premium
 Designing Small Systems | 42.00 | premium
(5 rows)
```

```mermaid
flowchart LR
    A{"price &lt; 15 ?"} -->|true| B["budget"]
    A -->|false or unknown| C{"price &lt; 30 ?"}
    C -->|true| D["standard"]
    C -->|false or unknown| E["premium"]
```

The conditions are tested from top to bottom, and testing stops at the first match. The second condition need not say `price >= 15 AND price < 30`, because cheaper books have already been dealt with.

It follows that **order matters**. With `price < 30` first, no book could ever be "budget". Put the most specific condition first.

### Without ELSE

If nothing matches and there is no `ELSE`, the result is `NULL`:

```sql
\pset null '(null)'
SELECT order_id, status,
       CASE
           WHEN status = 'pending' THEN 'waiting for payment'
           WHEN status = 'shipped' THEN 'on its way'
       END AS message
FROM orders
WHERE order_id IN (5, 10, 13)
ORDER BY order_id;
```

```text
Null display is "(null)".
 order_id |  status   |       message
----------+-----------+---------------------
        5 | cancelled | (null)
       10 | shipped   | on its way
       13 | pending   | waiting for payment
(3 rows)
```

Order 5 was cancelled, which nobody thought of. Always write an `ELSE`, even if it only says `'unknown'` or `status`, unless `NULL` is what you want.

### NULL reaches ELSE

A condition that is unknown counts as not matching. Book 11 has no publication year:

```sql
SELECT title,
       CASE WHEN published_year < 2020 THEN 'older' ELSE 'recent' END AS careless,
       CASE
           WHEN published_year IS NULL THEN 'unknown'
           WHEN published_year < 2020 THEN 'older'
           ELSE 'recent'
       END AS careful
FROM books
WHERE book_id IN (1, 6, 11)
ORDER BY book_id;
```

```text
        title         | careless | careful
----------------------+----------+---------
 The Silent Harbour   | older    | older
 Bread and Salt       | recent   | recent
 Collected Folk Tales | recent   | unknown
(3 rows)
```

The careless version calls a book "recent" although nobody knows its age. If a column can be `NULL`, test for that first.

## The simple form

When every condition compares the same expression for equality, there is a shorter form:

```sql
SELECT order_id,
       CASE status
           WHEN 'pending' THEN 1
           WHEN 'shipped' THEN 2
           WHEN 'delivered' THEN 3
           ELSE 9
       END AS step
FROM orders
WHERE order_id IN (5, 10, 13)
ORDER BY order_id;
```

```text
 order_id | step
----------+------
        5 |    9
       10 |    2
       13 |    1
(3 rows)
```

It uses `=`, so `WHEN NULL` never matches anything, not even `NULL`:

```sql
SELECT first_name,
       CASE city WHEN NULL THEN 'no city' ELSE 'has a city' END AS simple_form,
       CASE WHEN city IS NULL THEN 'no city' ELSE 'has a city' END AS searched_form
FROM customers
WHERE customer_id = 5;
```

```text
 first_name | simple_form | searched_form
------------+-------------+---------------
 Elena      | has a city  | no city
(1 row)
```

## One type for all results

A column has one type, so all branches must agree:

```sql
SELECT title, CASE WHEN stock = 0 THEN 'none' ELSE stock END AS available
FROM books;
```

```text
ERROR:  invalid input syntax for type integer: "none"
LINE 1: SELECT title, CASE WHEN stock = 0 THEN 'none' ELSE stock END...
                                               ^
```

PostgreSQL chose `integer` because of `stock`, and then could not read `'none'` as one. Convert the number: `ELSE stock::text`. Consider whether you should, though. The column is now text, and sorts as text. It is often better to return the number and let the application decide how to show a zero.

## CASE outside the SELECT list

### In ORDER BY

`CASE` can give a custom sort order, as shown in [Sorting](../04-query-fundamentals/04-sorting.md#custom-orders).

### In totals

Put a `CASE` inside an aggregate to count or add up only some rows. One pass over the table can then produce several figures:

```sql
SELECT sum(CASE WHEN status = 'paid' THEN amount ELSE 0 END) AS paid,
       sum(CASE WHEN status = 'refunded' THEN amount ELSE 0 END) AS refunded,
       count(CASE WHEN status = 'failed' THEN 1 END) AS failed_attempts
FROM payments;
```

```text
  paid  | refunded | failed_attempts
--------+----------+-----------------
 496.93 |    38.00 |               2
(1 row)
```

In the `count`, leaving out `ELSE` is deliberate: `count` ignores `NULL`. With `ELSE 0` it would count every row, since 0 is a value too. PostgreSQL also has a clearer notation for this, `count(*) FILTER (WHERE ...)`, covered in [Module 6](../06-aggregation/04-filter-and-conditional-aggregation.md). `CASE` works in every database.

### In UPDATE

A `CASE` can change different rows in different ways with one statement:

```sql
BEGIN;
UPDATE books
SET price = CASE
                WHEN price < 15 THEN price + 1
                WHEN price >= 35 THEN round(price * 0.95, 2)
                ELSE price
            END
WHERE book_id IN (1, 2, 4);
SELECT book_id, price FROM books WHERE book_id IN (1, 2, 4) ORDER BY book_id;
ROLLBACK;
```

```text
BEGIN
UPDATE 3
 book_id | price
---------+-------
       1 | 13.99
       2 | 34.50
       4 | 39.90
(3 rows)

ROLLBACK
```

Doing this in two statements is risky. After the first, some rows might satisfy the condition of the second, and be changed twice. Here, all conditions see the original values.

Without `ELSE price`, the new price of book 2 would be `NULL`. In this table the `NOT NULL` constraint would reject the whole statement. In a column without that constraint, the old value would be lost without a word. A `CASE` in an `UPDATE` always needs an `ELSE`.

### In CHECK constraints

`CASE` can express "if this, then that": a shipped order must have a tracking number, and others may have one:

```text
CHECK (CASE WHEN status = 'shipped' THEN tracking_number IS NOT NULL ELSE true END)
```

## Evaluation order, and its limits

[Filtering with WHERE](../04-query-fundamentals/02-filtering-with-where.md#the-order-of-conditions-is-not-guaranteed) explained that conditions joined by `AND` have no fixed order. `CASE` *does*: a branch is calculated only when it is needed. So this is safe, although book 5 has a stock of 0:

```sql
SELECT title,
       CASE WHEN stock > 0 THEN round(price / stock, 2) END AS ratio
FROM books
WHERE book_id IN (4, 5)
ORDER BY book_id;
```

```text
          title          | ratio
-------------------------+-------
 Designing Small Systems |  2.33
 The Last Cartographer   |
(2 rows)
```

There are two exceptions.

**Aggregates are calculated first.** An aggregate inside a `CASE` is worked out for the whole group before the `CASE` is looked at:

```sql
SELECT CASE WHEN min(stock) > 0 THEN sum(price / stock) END AS ratio
FROM books;
```

```text
ERROR:  division by zero
```

The guard has no effect. Put the protection *inside* the aggregate: `sum(price / nullif(stock, 0))`.

**Constant expressions may be calculated during planning.** `CASE WHEN stock > 0 THEN 1 ELSE 1 / 0 END` fails even if every book is in stock, because `1 / 0` does not depend on any row. You are unlikely to meet this outside of functions and generated code.

## When not to use CASE

A long `CASE` that translates codes into names is data disguised as code:

```text
CASE country_code WHEN 'IN' THEN 'India' WHEN 'JP' THEN 'Japan' ... END
```

It has to be copied to every query, and each copy will be updated at a different time. Put the pairs in a table and join to it ([Enums and Domains](../03-data-types/05-enums-and-domains.md#option-3-a-lookup-table)). `CASE` is right for *logic*, and tables are right for *facts*.

For two common situations there are shorter functions, described in the next chapter: `coalesce` replaces `NULL`, and `nullif` produces it.

## Differences in other databases

`CASE` is standard and works the same everywhere. Many systems also have shortcuts that PostgreSQL lacks: `IF()` in MySQL, `IIF()` in SQL Server and SQLite, and `DECODE()` in Oracle. `DECODE` treats two `NULL` values as equal, which the simple form of `CASE` does not.

## Common mistakes

- **Putting a general condition before a specific one.**
- **Leaving out `ELSE`**, especially in an `UPDATE`.
- **Writing `CASE x WHEN NULL`.**
- **Letting `NULL` fall into an `ELSE` that makes a claim about it.**
- **Writing `count(CASE WHEN ... THEN 1 ELSE 0 END)`**, which counts every row.
- **Repeating the same `CASE` in many queries.** Use a lookup table, a view ([Module 15](../15-views/01-creating-and-using-views.md)) or a generated column ([Module 11](../11-tables-and-constraints/06-identity-sequences-and-generated-columns.md#generated-columns)).

## Interview questions

<details>
<summary><strong>1. What is the difference between a simple and a searched <code>CASE</code>?</strong></summary>

The simple form, `CASE x WHEN value THEN ...`, compares one expression with several values using `=`. The searched form, `CASE WHEN condition THEN ...`, allows any condition in each branch, including ranges, different columns and `IS NULL`. The simple form cannot match `NULL`.

</details>

<details>
<summary><strong>2. How would you count paid and failed payments in a single query?</strong></summary>

`SELECT count(CASE WHEN status = 'paid' THEN 1 END), count(CASE WHEN status = 'failed' THEN 1 END) FROM payments`. In PostgreSQL, `count(*) FILTER (WHERE status = 'paid')` says the same more clearly. Both read the table once. Two separate queries would read it twice, and could see different data in between.

</details>

<details>
<summary><strong>3. Does <code>CASE</code> guarantee that only the matching branch is evaluated?</strong></summary>

Generally yes, for expressions that depend on the row, which makes it a valid guard against errors such as division by zero. The exceptions in PostgreSQL are aggregates, which are calculated before the surrounding `CASE`, and constant subexpressions, which may be evaluated during planning.

</details>

<details>
<summary><strong>4. How would you swap two values in a column, such as 'M' and 'F', with one statement?</strong></summary>

`UPDATE t SET code = CASE code WHEN 'M' THEN 'F' WHEN 'F' THEN 'M' ELSE code END`. Each row's expression is evaluated against its original value, so nothing is changed twice. With two updates, the second would also change the rows that the first had just changed.

</details>

## Exercises

**1.** Label each employee's length of service on 1 July 2025: "new" for under two years, "established" for two to five, and "veteran" for five or more. Show the people in Operations.

<details>
<summary>Show answer</summary>

```sql
SELECT last_name, hired_on,
       CASE
           WHEN hired_on <= date '2025-07-01' - interval '5 years' THEN 'veteran'
           WHEN hired_on <= date '2025-07-01' - interval '2 years' THEN 'established'
           ELSE 'new'
       END AS service
FROM employees
WHERE department = 'Operations'
ORDER BY hired_on;
```

```text
 last_name |  hired_on  |   service
-----------+------------+-------------
 Lindgren  | 2020-01-13 | veteran
 Kowalski  | 2020-04-20 | veteran
 Haddad    | 2022-08-22 | established
 Brandt    | 2023-11-06 | new
 Reid      | 2024-02-05 | new
(5 rows)
```

Going from the longest service down keeps each condition to a single comparison.

</details>

**2.** This query should count books that are sold out, but returns 12. Why? `SELECT count(CASE WHEN stock = 0 THEN 1 ELSE 0 END) FROM books;`

<details>
<summary>Show answer</summary>

`count` counts everything that is not `NULL`, and 0 is not `NULL`. Remove the `ELSE`, or use `sum` in place of `count`:

```sql
SELECT count(CASE WHEN stock = 0 THEN 1 END) AS with_count,
       sum(CASE WHEN stock = 0 THEN 1 ELSE 0 END) AS with_sum
FROM books;
```

```text
 with_count | with_sum
------------+----------
          1 |        1
(1 row)
```

They differ for an empty table, where `count` returns 0 and `sum` returns `NULL`.

</details>

**3.** List orders 9 to 14 with those needing action (pending) first, then shipped, then the rest, and the oldest first within each group.

<details>
<summary>Show answer</summary>

```sql
SELECT order_id, status, ordered_at::date AS day
FROM orders
WHERE order_id >= 9
ORDER BY CASE status
             WHEN 'pending' THEN 1
             WHEN 'shipped' THEN 2
             ELSE 3
         END,
         ordered_at;
```

```text
 order_id |  status   |    day
----------+-----------+------------
       13 | pending   | 2025-07-19
       14 | pending   | 2025-07-22
       10 | shipped   | 2025-06-21
       11 | shipped   | 2025-07-04
       12 | shipped   | 2025-07-15
        9 | delivered | 2025-06-09
(6 rows)
```

</details>

## Summary

- `CASE` is an expression that returns the value of the first true condition.
- Put specific conditions first, and always consider `ELSE` and `NULL`.
- The simple form compares with `=` and cannot match `NULL`.
- All branches must have a common type.
- `CASE` guards against errors, but not around aggregates.
- Use `CASE` for logic, and tables for facts.

---

Previous: [Date and Time Functions](03-date-and-time-functions.md) | [Module 5 contents](README.md) | Next: [Casting and NULL Functions](05-casting-and-null-functions.md)
