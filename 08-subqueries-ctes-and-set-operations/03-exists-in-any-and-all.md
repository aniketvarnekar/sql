# EXISTS, IN, ANY and ALL

Previous: [Correlated Subqueries](02-correlated-subqueries.md) | [Module 8 contents](README.md) | Next: [UNION, INTERSECT and EXCEPT](04-union-intersect-and-except.md)

These four keywords compare a row with a whole set of others. [Semi and Anti Joins](../07-joins/05-semi-and-anti-joins.md) used `EXISTS` and `IN` to test for matching rows. This chapter covers the complete family: comparisons other than equality, lists that come from an application, and the behaviour with empty sets and `NULL`, where most of the mistakes are made.

**You will learn to:**

- compare a value with a list, an array or a subquery
- use `ANY` and `ALL` with any comparison operator
- pass a list of values from an application safely
- predict the result for an empty set and for `NULL`

## The family

| Expression | True if |
|---|---|
| `EXISTS (subquery)` | The subquery returns at least one row |
| `x IN (...)` | `x` equals at least one value |
| `x > ANY (...)` | The comparison is true for at least one value |
| `x > ALL (...)` | The comparison is true for every value |

`ANY` and `ALL` work with every comparison operator. `IN` is the special case for equality: `x IN (...)` means `x = ANY (...)`, and `x NOT IN (...)` means `x <> ALL (...)`. The standard also allows `SOME` as another word for `ANY`.

## IN with a list

With fixed values, `IN` replaces a chain of `OR`s:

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

`IN` also compares several columns at once, which is handy for composite keys:

```sql
SELECT order_id, book_id, quantity
FROM order_items
WHERE (order_id, book_id) IN ((1, 2), (6, 11), (9, 9));
```

```text
 order_id | book_id | quantity
----------+---------+----------
        1 |       2 |        1
        6 |      11 |        2
(2 rows)
```

The pair (9, 9) does not exist, so there are two rows. Two separate conditions, `order_id IN (1, 6, 9) AND book_id IN (2, 11, 9)`, would mean something else: they accept *any* combination, such as order 6 with book 9.

## = ANY with an array

`ANY` also accepts an array. This is the best way to pass a list from an application. With `IN`, the number of placeholders depends on the number of values, so the program has to build the SQL text each time. With `ANY`, there is always one parameter:

```sql
PREPARE books_by_id (bigint[]) AS
    SELECT book_id, title
    FROM books
    WHERE book_id = ANY ($1)
    ORDER BY book_id;

EXECUTE books_by_id (ARRAY[2, 5, 9]);
EXECUTE books_by_id (ARRAY[7]);
```

```text
PREPARE
 book_id |            title
---------+-----------------------------
       2 | Queries in Practice
       5 | The Last Cartographer
       9 | Data Structures Illustrated
(3 rows)

 book_id |      title
---------+-----------------
       7 | Rivers of Lagos
(1 row)
```

There are three benefits. The SQL text stays the same, so its plan can be reused. An empty array is valid and returns no rows, whereas `IN ()` is a syntax error. And the values never become part of the SQL text, which rules out SQL injection ([Module 23](../23-application-integration/01-parameterised-queries-and-sql-injection.md#lists-of-values)).

PostgreSQL itself treats a list in `IN` as an array:

```sql
EXPLAIN (COSTS OFF)
SELECT title FROM books WHERE book_id IN (2, 5, 9);
```

```text
                    QUERY PLAN
--------------------------------------------------
 Seq Scan on books
   Filter: (book_id = ANY ('{2,5,9}'::integer[]))
(2 rows)
```

## ANY and ALL with other operators

Which books cost more than *some* Literary book (category 4), and which cost more than *all* of them?

![Prices above 12.99 are greater than ANY, and prices above 14.50 are greater than ALL.](images/any-and-all.svg)

*Figure 1. The Literary books cost 12.99 and 14.50.*

```sql
SELECT count(*) FILTER (WHERE price > ANY (SELECT price FROM books WHERE category_id = 4)) AS above_any,
       count(*) FILTER (WHERE price > ALL (SELECT price FROM books WHERE category_id = 4)) AS above_all
FROM books;
```

```text
 above_any | above_all
-----------+-----------
         9 |         8
(1 row)
```

For sets that are not empty and contain no `NULL`, there is a simpler way to think about it:

| Expression | Same as |
|---|---|
| `x > ANY (...)` | `x >` the minimum |
| `x > ALL (...)` | `x >` the maximum |
| `x < ANY (...)` | `x <` the maximum |
| `x < ALL (...)` | `x <` the minimum |

Many people find `x > (SELECT max(...))` easier to read. The two behave differently for empty sets, as you will see next.

### The trap of <> ANY

`<>` with `ANY` almost never means what it seems to say:

```sql
SELECT count(*) AS all_payments,
       count(*) FILTER (WHERE status <> ANY (ARRAY['paid', 'failed'])) AS not_any,
       count(*) FILTER (WHERE status <> ALL (ARRAY['paid', 'failed'])) AS not_all
FROM payments;
```

```text
 all_payments | not_any | not_all
--------------+---------+---------
           15 |      15 |       1
(1 row)
```

`<> ANY` asks whether the status differs from *at least one* of the values. "paid" differs from "failed", so it is true for everything. The opposite of `= ANY` is `<> ALL`.

## Empty sets

What is the result if the subquery returns no rows?

```sql
SELECT 5 IN (SELECT 1 WHERE false) AS in_empty,
       5 > ANY (SELECT 1 WHERE false) AS any_empty,
       5 > ALL (SELECT 1 WHERE false) AS all_empty,
       EXISTS (SELECT 1 WHERE false) AS exists_empty;
```

```text
 in_empty | any_empty | all_empty | exists_empty
----------+-----------+-----------+--------------
 f        | f         | t         | f
(1 row)
```

`ALL` over nothing is **true**, since there is no value that contradicts it. This follows logic, but may surprise you. Which books are more expensive than all Poetry books (category 12)? There are none in that category:

```sql
SELECT count(*) FILTER (WHERE price > ALL (SELECT price FROM books WHERE category_id = 12)) AS with_all,
       count(*) FILTER (WHERE price > (SELECT max(price) FROM books WHERE category_id = 12)) AS with_max
FROM books;
```

```text
 with_all | with_max
----------+----------
       12 |        0
(1 row)
```

`ALL` accepts every book. `max` of nothing is `NULL`, so the comparison accepts none. Neither is wrong, but you should know which answer your question needs.

## NULL in the set

A `NULL` in the set is an unknown value, and it affects the two keywords differently:

```sql
\pset null '(null)'
SELECT 5 = ANY (ARRAY[5, NULL]) AS found,
       5 = ANY (ARRAY[1, NULL]) AS not_found,
       5 <> ALL (ARRAY[1, NULL]) AS not_in,
       5 > ALL (ARRAY[1, NULL]) AS above_all;
```

```text
Null display is "(null)".
 found | not_found | not_in | above_all
-------+-----------+--------+-----------
 t     | (null)    | (null) | (null)
(1 row)
```

- `ANY` is true as soon as one value matches, whatever else is in the set. If none matches, the answer is unknown.
- `ALL` can never be true, because the unknown value might be the exception.

The third column is the reason why [`NOT IN` returns nothing](../02-relational-model/03-null-and-three-valued-logic.md) when the subquery contains a `NULL`. It affects every use of `ALL`:

```sql
SELECT count(*) AS newer_than_all_fiction
FROM books
WHERE published_year > ALL (
    SELECT published_year
    FROM books
    WHERE category_id = 1
);
```

```text
 newer_than_all_fiction
------------------------
                      0
(1 row)
```

"Collected Folk Tales", the only book directly in Fiction, has no year. To ignore missing values, exclude them with `AND published_year IS NOT NULL` in the subquery. `max` ignores them by itself.

`EXISTS` is different. It only counts rows, so its answer is always true or false, never unknown. That is why it is the safest member of the family.

## Which one should I use?

| Question | Write |
|---|---|
| Is the value in this short, fixed list? | `IN (1, 2, 3)` |
| Is it in a list from the application? | `= ANY ($1)` |
| Is it in the result of a simple query? | `IN (SELECT ...)`, or `EXISTS` |
| Does a row exist that meets several conditions? | `EXISTS` |
| Is it *not* in a fixed list without `NULL`? | `NOT IN (1, 2, 3)` |
| Is it *not* in the result of a query? | `NOT EXISTS` |
| Is it above or below all of them? | `max` or `min`, or `ALL` |

## Differences in other databases

- `= ANY (array)` belongs to PostgreSQL. In other systems, lists are passed as several parameters, a table-valued parameter (SQL Server), or JSON.
- `ANY` and `ALL` with subqueries are standard. SQLite does not support them.
- Oracle allows at most 1,000 values in an `IN` list (65,535 from version 23ai).

## Common mistakes

- **`<> ANY`** where `<> ALL` or `NOT IN` is meant.
- **`NOT IN` with a subquery.** Use `NOT EXISTS`.
- **Two separate `IN` conditions** for a composite key.
- **Joining values into the text of an `IN` list** in application code.
- **Forgetting that `ALL` is true for an empty set.**

## Interview questions

<details>
<summary><strong>1. What is the difference between <code>ANY</code> and <code>ALL</code>?</strong></summary>

`x op ANY (set)` is true if the comparison holds for at least one element, and `x op ALL (set)` if it holds for every element. For an empty set, `ANY` is false and `ALL` is true. `IN` equals `= ANY`, and `NOT IN` equals `<> ALL`.

</details>

<details>
<summary><strong>2. How do you pass a variable number of ids to a query?</strong></summary>

In PostgreSQL, as one array parameter: `WHERE id = ANY ($1)`. The statement text stays constant, the values are bound safely, and an empty list works. Building the `IN` list by joining strings risks SQL injection and creates a new statement for every length. For many thousands of ids, join to `unnest($1)` or load them into a temporary table.

</details>

<details>
<summary><strong>3. What does <code>x NOT IN (1, 2, NULL)</code> return?</strong></summary>

False if `x` is 1 or 2, and otherwise unknown. It is never true, so in `WHERE` it returns no rows. It expands to `x <> 1 AND x <> 2 AND x <> NULL`, and the last part is always unknown.

</details>

<details>
<summary><strong>4. Is <code>x > ALL (SELECT v ...)</code> the same as <code>x > (SELECT max(v) ...)</code>?</strong></summary>

Only if the set has rows and contains no `NULL`. For an empty set, `ALL` is true and the version with `max` is unknown. If there is a `NULL`, `ALL` is never true, while `max` ignores it.

</details>

## Exercises

**1.** Which books were published after every book of category 6 (Travel)? Think about `NULL` before you write the query.

<details>
<summary>Show answer</summary>

```sql
SELECT title, published_year
FROM books
WHERE published_year > ALL (
    SELECT published_year
    FROM books
    WHERE category_id = 6
      AND published_year IS NOT NULL
);
```

```text
        title        | published_year
---------------------+----------------
 The Quiet Algorithm |           2025
(1 row)
```

The Travel books are from 2020 and 2024. The condition `IS NOT NULL` has no effect today, but protects the query against a missing year in future.

</details>

**2.** Find customers who have only ever placed orders that were delivered. Customers without orders should not appear.

<details>
<summary>Show answer</summary>

```sql
SELECT c.first_name
FROM customers AS c
WHERE 'delivered' = ALL (SELECT o.status FROM orders AS o WHERE o.customer_id = c.customer_id)
  AND EXISTS (SELECT 1 FROM orders AS o WHERE o.customer_id = c.customer_id)
ORDER BY c.first_name;
```

```text
 first_name
------------
 Ben
 Chloe
 Elena
 Farid
(4 rows)
```

Without `EXISTS`, customers with no orders would be included, because `ALL` over an empty set is true.

</details>

**3.** A colleague writes `WHERE status <> 'paid' OR status <> 'refunded'` to exclude both. Which keyword from this chapter describes the mistake, and what is the correct condition?

<details>
<summary>Show answer</summary>

It is the same as `status <> ANY (ARRAY['paid', 'refunded'])`, which is true for every status. The correct form is `status NOT IN ('paid', 'refunded')`, or `<> ALL`, which joins the two comparisons with `AND`.

</details>

## Summary

- `IN` is `= ANY`, and `NOT IN` is `<> ALL`. Beware of `<> ANY`.
- Pass lists from an application as one array, with `= ANY ($1)`.
- For an empty set, `ANY` is false and `ALL` is true.
- A `NULL` in the set prevents `ALL` from ever being true. `EXISTS` is not affected.

---

Previous: [Correlated Subqueries](02-correlated-subqueries.md) | [Module 8 contents](README.md) | Next: [UNION, INTERSECT and EXCEPT](04-union-intersect-and-except.md)
