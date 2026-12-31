# Arrays and Composite Types

Previous: [Enums and Domains](05-enums-and-domains.md) | [Module 3 contents](README.md) | Next: [Range Types](07-range-types.md)

[Module 2](../02-relational-model/01-relations-tuples-and-keys.md) said that each cell should hold a single, atomic value. PostgreSQL lets you break that rule with arrays, which hold a list, and composite types, which hold a small record. Used well, they simplify queries. Used as a shortcut around proper tables, they cause lasting trouble. This chapter is as much about when as about how.

**You will learn to:**

- create, search and change arrays
- turn arrays into rows and rows into arrays
- decide between an array and a separate table
- recognise composite types, and use row comparisons

## Array basics

Any type can be made into an array by adding `[]`. There are two ways to write one:

```sql
SELECT ARRAY['sql', 'beginner'] AS constructor,
       '{sql,beginner}'::text[] AS literal;
```

```text
  constructor   |    literal
----------------+----------------
 {sql,beginner} | {sql,beginner}
(1 row)
```

`ARRAY[...]` is easier to read, and you avoid the quoting rules of the literal form.

Positions start at **1**, not 0:

```sql
\pset null '(null)'
SELECT tags[1] AS first,
       tags[0] AS position_zero,
       tags[2:3] AS slice,
       cardinality(tags) AS size
FROM (SELECT ARRAY['sql', 'beginner', 'reference'] AS tags) AS t;
```

```text
Null display is "(null)".
 first | position_zero |        slice         | size
-------+---------------+----------------------+------
 sql   | (null)        | {beginner,reference} |    3
(1 row)
```

Asking for a position that does not exist gives `NULL`, not an error, so an off-by-one mistake stays silent.

Use `cardinality(a)` for the number of elements. The similar `array_length(a, 1)` returns `NULL` for an empty array instead of 0, which breaks conditions such as `array_length(a, 1) = 0`:

```sql
\pset null '(null)'
SELECT cardinality('{}'::int[]) AS cardinality,
       array_length('{}'::int[], 1) AS array_length;
```

```text
Null display is "(null)".
 cardinality | array_length
-------------+--------------
           0 |       (null)
(1 row)
```

## Searching arrays

| Expression | True when |
|---|---|
| `'sql' = ANY (tags)` | Any element equals `'sql'` |
| `tags @> ARRAY['sql', 'beginner']` | `tags` contains both |
| `tags && ARRAY['sql', 'python']` | They have at least one element in common |
| `5 > ALL (scores)` | The comparison holds for every element |

```sql
BEGIN;
CREATE TEMP TABLE articles (title text, tags text[] NOT NULL);
INSERT INTO articles VALUES
    ('Joins explained',   '{sql,beginner}'),
    ('Tuning B-trees',    '{sql,performance}'),
    ('First steps',       '{python,beginner}');

SELECT title,
       'sql' = ANY (tags) AS has_sql,
       tags @> ARRAY['sql', 'beginner'] AS has_both,
       tags && ARRAY['python', 'performance'] AS has_either
FROM articles
ORDER BY title;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 3
      title      | has_sql | has_both | has_either
-----------------+---------+----------+------------
 First steps     | f       | f        | t
 Joins explained | t       | t        | f
 Tuning B-trees  | t       | f        | t
(3 rows)

ROLLBACK
```

On a large table, `@>` and `&&` can use a GIN index ([Module 19](../19-indexes/05-gin-indexes.md)), but `= ANY (tags)` cannot. For indexed searches, write `tags @> ARRAY['sql']`.

### Passing a list as one parameter

`= ANY` also solves an everyday problem. From application code, `IN (...)` needs one placeholder per value, so the SQL text changes with the number of values. An array is always a single parameter:

```sql
SELECT book_id, title
FROM books
WHERE book_id = ANY (ARRAY[2, 4, 9])
ORDER BY book_id;
```

```text
 book_id |            title
---------+-----------------------------
       2 | Queries in Practice
       4 | Designing Small Systems
       9 | Data Structures Illustrated
(3 rows)
```

In your code this becomes `WHERE book_id = ANY ($1)`, with the whole list passed as `$1`. In Java, the placeholder is `?` instead of `$1` ([Module 23](../23-application-integration/01-parameterised-queries-and-sql-injection.md#lists-of-values)).

## Between arrays and rows

`array_agg` collects rows into an array, and `unnest` does the reverse. These two make arrays useful even when no table stores one.

```sql
SELECT b.title, array_agg(a.name ORDER BY a.name) AS authors
FROM books AS b
JOIN book_authors AS ba ON ba.book_id = b.book_id
JOIN authors AS a ON a.author_id = ba.author_id
WHERE b.book_id IN (2, 4, 9)
GROUP BY b.book_id, b.title
ORDER BY b.title;
```

```text
            title            |            authors
-----------------------------+--------------------------------
 Data Structures Illustrated | {"Hannah Weiss","Kenji Mori"}
 Designing Small Systems     | {"Olivia Grant","Thomas Reed"}
 Queries in Practice         | {"Thomas Reed"}
(3 rows)
```

The data stays in proper tables, and the array exists only in the result. This is often the best way to use one.

```sql
SELECT position, tag
FROM unnest(ARRAY['sql', 'beginner', 'reference'])
     WITH ORDINALITY AS t (tag, position)
ORDER BY position;
```

```text
 position |    tag
----------+-----------
        1 | sql
        2 | beginner
        3 | reference
(3 rows)
```

`WITH ORDINALITY` adds the position of each element, which you need if the order matters.

`unnest` can also take several arrays and pair them up, which is an efficient way to insert many rows with a fixed number of parameters:

```sql
SELECT *
FROM unnest(ARRAY[1, 2, 3], ARRAY['one', 'two', 'three']) AS t (n, word);
```

```text
 n | word
---+-------
 1 | one
 2 | two
 3 | three
(3 rows)
```

## Changing arrays

```sql
SELECT ARRAY[1, 2] || 3 AS appended,
       ARRAY[1, 2] || ARRAY[3, 4] AS joined,
       array_remove(ARRAY[1, 2, 1], 1) AS removed,
       array_replace(ARRAY[1, 2, 1], 1, 9) AS replaced,
       array_position(ARRAY['a', 'b', 'c'], 'b') AS position_of_b;
```

```text
 appended |  joined   | removed | replaced | position_of_b
----------+-----------+---------+----------+---------------
 {1,2,3}  | {1,2,3,4} | {2}     | {9,2,9}  |             2
(1 row)
```

Changing one element of a stored array writes a new version of the entire row. Two sessions that append to the same array must also wait for each other, which they would not if each added its own row to a table.

## Array or separate table?

This is the design question that matters. Suppose books need tags.

| | Array column `tags text[]` | Junction table `book_tags` |
|---|---|---|
| **Read a book with its tags** | One row, no join | Needs a join |
| **Prevent invalid tags** | Not possible with a foreign key | Foreign key to `tags` |
| **Prevent duplicates** | Extra work | Primary key |
| **Rename a tag everywhere** | Update every row that contains it | Update one row in `tags` |
| **Count books per tag** | `unnest`, then group | Group directly |
| **Store details, such as who added it** | No | Yes |
| **Change one element** | Rewrites the row | Touches one small row |

**An array fits** when all of these hold:

- the values are simple and mean nothing outside their row
- you nearly always read and write the list as a whole
- the list is short, with a natural limit

Examples are the days on which a shop is open, a set of recent scores, or labels copied from another system.

**A table fits** when any element refers to something else, needs its own details, or is searched, counted and changed individually. An array of identifiers such as `author_ids integer[]` is almost always a mistake: PostgreSQL cannot enforce a foreign key on array elements, so deleted authors leave references that lead nowhere.

> [!TIP]
> If you find yourself wanting a second array that lines up with the first, such as `item_names` and `item_prices`, you need a table.

## Composite types

A **composite type** groups several named fields into one value:

```sql
BEGIN;
CREATE TYPE money_amount AS (amount numeric(12, 2), currency text);
CREATE TEMP TABLE quotes (id integer, total money_amount);
INSERT INTO quotes VALUES (1, (250.00, 'EUR')), (2, (90.00, 'GBP'));

SELECT id, (total).amount, (total).currency
FROM quotes
WHERE (total).currency = 'EUR';
ROLLBACK;
```

```text
BEGIN
CREATE TYPE
CREATE TABLE
INSERT 0 2
 id | amount | currency
----+--------+----------
  1 | 250.00 | EUR
(1 row)

ROLLBACK
```

The parentheses in `(total).amount` are required. Without them, PostgreSQL would look for a table called `total`.

As column types, composites are rarely worth it. Fields cannot have their own constraints unless you wrap them in domains, many tools handle them badly, and two ordinary columns do the same job. They are more useful as the arguments and results of functions ([Module 16](../16-functions-procedures-and-triggers/01-sql-functions.md)).

Every table also defines a composite type of the same name automatically, representing one of its rows.

### Row values

You can use rows in comparisons without defining a type, and this is something you will use often:

```sql
SELECT order_id, book_id, quantity
FROM order_items
WHERE (order_id, book_id) IN ((1, 2), (6, 9), (6, 11))
ORDER BY order_id, book_id;
```

```text
 order_id | book_id | quantity
----------+---------+----------
        1 |       2 |        1
        6 |       9 |        1
        6 |      11 |        2
(3 rows)
```

Rows are compared from left to right, like words in a dictionary. That gives a compact way to continue from a known position in a sorted list:

```sql
SELECT order_id, book_id
FROM order_items
WHERE (order_id, book_id) > (6, 9)
ORDER BY order_id, book_id
LIMIT 3;
```

```text
 order_id | book_id
----------+---------
        6 |      11
        7 |       6
        8 |       1
(3 rows)
```

This finds the items after book 9 of order 6. The same technique, *keyset pagination*, keeps deep pages of results fast ([Module 4](../04-query-fundamentals/06-limit-offset-and-keyset-pagination.md#keyset-pagination)).

## Differences in other databases

Arrays as columns are mostly a PostgreSQL feature. MySQL, SQL Server and SQLite have no array type, and use JSON or a separate table. BigQuery and Snowflake have arrays with a different syntax, and in both positions start at 0. Row comparisons with `IN` work in MySQL as well, and in SQLite (older versions accept only a subquery or `VALUES` on the right side), but not in SQL Server.

## Common mistakes

- **Counting from 0.**
- **Testing for an empty array with `array_length(a, 1) = 0`.** It is `NULL`. Use `cardinality(a) = 0`.
- **Storing identifiers in an array instead of a junction table.**
- **Letting an array grow without limit**, such as a log of events on a user row.
- **Writing `total.amount` instead of `(total).amount`.**

## Interview questions

<details>
<summary><strong>1. When would you use an array column instead of a separate table?</strong></summary>

When the elements are simple values with no meaning outside the row, the list is short, and it is read and written as a whole. If elements refer to other tables, need attributes, or must be searched, counted or updated individually, use a table, because arrays cannot have foreign keys and any change rewrites the whole row.

</details>

<details>
<summary><strong>2. How do you convert an array to rows and back?</strong></summary>

`unnest(array)` returns one row per element, with `WITH ORDINALITY` to include positions. `array_agg(value ORDER BY ...)` collects rows into an array. Without `ORDER BY` inside `array_agg`, the order of elements is not guaranteed.

</details>

<details>
<summary><strong>3. What is the difference between <code>IN</code> and <code>= ANY</code>?</strong></summary>

`IN` takes a written list of values or a subquery. `= ANY` takes an array or a subquery. For the same values they mean the same, and PostgreSQL usually plans them in the same way. `= ANY ($1)` has the practical advantage that a list of any length is one parameter, so one prepared statement serves every length.

</details>

<details>
<summary><strong>4. Do arrays violate first normal form?</strong></summary>

By the traditional definition, yes, because a cell should hold one atomic value. In practice it depends on use. If the list is treated as a single unit, little is lost. If queries look inside it, the problems that first normal form is meant to prevent appear: no foreign keys, awkward updates and harder queries.

</details>

## Exercises

**1.** For each customer who has reviewed something, collect the ratings they gave into an array, in order of review date. Show only customers with more than one review.

<details>
<summary>Show answer</summary>

```sql
SELECT c.first_name,
       array_agg(r.rating ORDER BY r.created_on, r.review_id) AS ratings
FROM customers AS c
JOIN reviews AS r ON r.customer_id = c.customer_id
GROUP BY c.customer_id, c.first_name
HAVING count(*) > 1
ORDER BY c.first_name;
```

```text
 first_name | ratings
------------+---------
 Asha       | {5,4}
 Ben        | {5,5,4}
 Chloe      | {4,3}
 Farid      | {5,4}
(4 rows)
```

</details>

**2.** Split the text `'red;green;blue'` into three rows.

<details>
<summary>Show answer</summary>

```sql
SELECT unnest(string_to_array('red;green;blue', ';')) AS colour;
```

```text
 colour
--------
 red
 green
 blue
(3 rows)
```

`string_to_table('red;green;blue', ';')` does the same in one step.

</details>

**3.** A table stores `friend_ids integer[]` for each user. List three problems, and describe a better design.

<details>
<summary>Show answer</summary>

Deleted users remain in other people's arrays, because there is no foreign key. "Who has me as a friend?" means searching inside every array. Two requests that add a friend at the same time must wait for each other, and may lose a change if the application reads, modifies and writes back the array. There is also nowhere to record when a friendship began.

Better: a table `friendships (user_id, friend_id, created_at)` with a primary key on `(user_id, friend_id)` and a foreign key to `users` on each column.

</details>

**4.** Which array comparison finds books having *at least one* of a list of tags, and which finds books having *all* of them?

<details>
<summary>Show answer</summary>

`tags && ARRAY['sql', 'python']` finds at least one, because the arrays overlap. `tags @> ARRAY['sql', 'python']` finds all, because `tags` contains the whole list. Both can use a GIN index.

</details>

## Summary

- Arrays count from 1, and a missing position gives `NULL`. Use `cardinality` for the size.
- `@>` tests for all, `&&` for any, and `= ANY ($1)` passes a list as one parameter.
- `array_agg` and `unnest` convert between rows and arrays, which is useful without storing arrays.
- Use an array column for short, simple lists handled as a whole. Otherwise use a table.
- Row values such as `(a, b) > (1, 2)` compare from left to right.

---

Previous: [Enums and Domains](05-enums-and-domains.md) | [Module 3 contents](README.md) | Next: [Range Types](07-range-types.md)
