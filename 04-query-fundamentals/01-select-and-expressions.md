# SELECT and Expressions

Previous: [Range Types](../03-data-types/07-range-types.md) | [Module 4 contents](README.md) | Next: [Filtering with WHERE](02-filtering-with-where.md)

`SELECT` is the statement you will write most often. In its simplest form it copies columns out of a table, but each item in its list can be any expression: a calculation, a function call, a piece of text built from several columns. This chapter covers what can go in that list, and how to name and present the result.

**You will learn to:**

- choose columns and calculate new ones
- name columns with aliases, and avoid the missing-comma trap
- decide when `SELECT *` is acceptable
- use `SELECT` without a table

## Choosing columns

List the columns you want, in the order you want them:

```sql
SELECT title, price
FROM books
WHERE book_id <= 3
ORDER BY book_id;
```

```text
        title        | price
---------------------+-------
 The Silent Harbour  | 12.99
 Queries in Practice | 34.50
 A Winter in Kyoto   | 18.00
(3 rows)
```

The database does not send you the table. It builds a new result, with exactly the columns you asked for.

`*` stands for every column, in the order in which they were created:

```sql
SELECT *
FROM authors
WHERE author_id <= 2
ORDER BY author_id;
```

```text
 author_id |    name     |    country
-----------+-------------+----------------
         1 | Meera Nair  | India
         2 | Thomas Reed | United Kingdom
(2 rows)
```

### When to avoid SELECT *

`*` is ideal for exploring a table by hand. In code that will be kept, name the columns, for four reasons:

- **The result changes when the table does.** Someone adds a `password_hash` column, and your API begins to return it.
- **It reads more than you need.** Large text or JSON values are stored separately, and fetching them costs extra work for each row ([Module 18](../18-storage-internals/05-toast-and-large-values.md#why-select--is-expensive)).
- **It rules out fast paths.** If an index contains all the columns you ask for, PostgreSQL may not need to read the table at all ([Module 19](../19-indexes/03-covering-indexes-and-index-only-scans.md)). With `*` that almost never applies.
- **It hides intent.** A reader cannot tell which columns matter.

`count(*)` is a different thing. There the star means "rows", and nothing is read unnecessarily.

## Calculating

Any item in the list can be an expression. Here is the value of the stock held for each of the most expensive books:

```sql
SELECT title,
       price,
       stock,
       price * stock AS stock_value,
       round(price * 0.9, 2) AS sale_price
FROM books
WHERE price > 30
ORDER BY book_id;
```

```text
            title            | price | stock | stock_value | sale_price
-----------------------------+-------+-------+-------------+------------
 Queries in Practice         | 34.50 |    25 |      862.50 |      31.05
 Designing Small Systems     | 42.00 |    18 |      756.00 |      37.80
 Data Structures Illustrated | 38.00 |    15 |      570.00 |      34.20
(3 rows)
```

Nothing is stored. The values are calculated each time the query runs.

The usual rules of arithmetic apply: `*`, `/` and `%` come before `+` and `-`. Use parentheses whenever a reader might hesitate.

A calculation with `NULL` gives `NULL`, and integer division discards the fraction. If either surprises you, see [NULL and three-valued logic](../02-relational-model/03-null-and-three-valued-logic.md) and [numeric types](../03-data-types/01-numeric-types.md#integer-division).

### Combining text

`||` joins pieces of text. `concat` and `concat_ws` do the same but skip `NULL`:

```sql
\pset null '(null)'
SELECT first_name || ' ' || last_name AS full_name,
       first_name || ', ' || city AS with_operator,
       concat_ws(', ', first_name, city) AS with_concat_ws
FROM customers
WHERE customer_id IN (1, 5)
ORDER BY customer_id;
```

```text
Null display is "(null)".
   full_name   | with_operator | with_concat_ws
---------------+---------------+----------------
 Asha Rao      | Asha, Mumbai  | Asha, Mumbai
 Elena Petrova | (null)        | Elena
(2 rows)
```

Elena has no city, so `||` makes the entire value `NULL`. `concat_ws` (*with separator*) leaves out both the missing value and its comma.

## Naming columns with aliases

An **alias**, introduced by `AS`, names a column in the result. Without one, PostgreSQL picks a name, often an unhelpful one:

```sql
SELECT price * 2, upper(title), price * 2 AS double_price
FROM books
WHERE book_id = 1;
```

```text
 ?column? |       upper        | double_price
----------+--------------------+--------------
    25.98 | THE SILENT HARBOUR |        25.98
(1 row)
```

`?column?` means that PostgreSQL had no name to suggest. Application code usually reads columns by name, so give every calculated column an alias.

An alias in lower case with underscores needs no quotes. To use spaces or capitals, put it in double quotes: `AS "Double price"`. That is reasonable in a report for people, and a nuisance anywhere else.

### The missing comma

`AS` is optional, and this creates a trap. Look closely at this query:

```sql
SELECT title price
FROM books
WHERE book_id <= 2
ORDER BY book_id;
```

```text
        price
---------------------
 The Silent Harbour
 Queries in Practice
(2 rows)
```

The comma between `title` and `price` is missing. PostgreSQL reads `price` as an alias for `title`, and returns one column with the wrong name and no error. Always writing `AS` makes such mistakes easy to see.

### Aliases for tables

Tables can have aliases too, which keeps longer queries readable:

```sql
SELECT b.title, b.price
FROM books AS b
WHERE b.book_id = 4;
```

```text
          title          | price
-------------------------+-------
 Designing Small Systems | 42.00
(1 row)
```

Once you have given a table an alias, the original name is no longer available in that query. `books.title` would be an error here.

When a query uses more than one table, put the alias in front of every column. This removes ambiguity, and protects the query from breaking when another table later gains a column of the same name.

## Conditions as values

A condition is an expression with a boolean value, so it can appear in the list:

```sql
SELECT title,
       stock = 0 AS sold_out,
       CASE
           WHEN stock = 0 THEN 'sold out'
           WHEN stock < 15 THEN 'low'
           ELSE 'available'
       END AS availability
FROM books
WHERE book_id IN (3, 4, 5)
ORDER BY book_id;
```

```text
          title          | sold_out | availability
-------------------------+----------+--------------
 A Winter in Kyoto       | f        | low
 Designing Small Systems | f        | available
 The Last Cartographer   | t        | sold out
(3 rows)
```

`CASE` returns the value for the first condition that is true. [Module 5](../05-functions-and-expressions/04-case-expressions.md) covers it in detail.

## SELECT without a table

`FROM` is optional. This makes `SELECT` a handy calculator, and a quick way to try out a function:

```sql
SELECT 19.99 * 3 AS total,
       length('PostgreSQL') AS letters,
       date '2025-12-25' - date '2025-07-22' AS days_until;
```

```text
 total | letters | days_until
-------+---------+------------
 59.97 |      10 |        156
(1 row)
```

`VALUES` produces rows without a table. It is useful for testing an expression against several inputs at once, and appears often in this course:

```sql
SELECT n, n % 2 = 0 AS is_even
FROM (VALUES (1), (2), (3)) AS t (n);
```

```text
 n | is_even
---+---------
 1 | f
 2 | t
 3 | f
(3 rows)
```

`AS t (n)` names both the table that `VALUES` produces, `t`, and its column, `n`.

There is also `TABLE authors`, a short form of `SELECT * FROM authors`, for use at the `psql` prompt.

## Formatting your queries

SQL ignores line breaks and extra spaces, so formatting is entirely for people. This course uses a common style:

- keywords in capitals, names in lower case
- each clause on its own line
- one column per line when the list is long or contains calculations
- `AS` for every alias
- a comment (`--`) where the *reason* for something is not obvious

Whatever style your team uses, let a formatter apply it.

## Differences in other databases

- **Oracle** required a table before version 23ai, so you will see `SELECT 1 FROM dual`, where `dual` is a table with one row. Oracle also does not allow `AS` before a *table* alias.
- **MySQL** uses `concat()` to join text. `||` means "or" there by default. MySQL also takes double quotes to mean text, and uses backticks for names.
- **SQL Server** uses `+` or `concat()` to join text, and square brackets around names with spaces.

## Common mistakes

- **Leaving out a comma**, and getting a wrongly named column.
- **Using `SELECT *` in application code.**
- **Joining text with `||` when a value may be `NULL`.**
- **Using single quotes for an alias.** `AS 'total'` is an error. Names go in double quotes, and text in single quotes.
- **Leaving calculated columns unnamed.**

## Interview questions

<details>
<summary><strong>1. Why is <code>SELECT *</code> discouraged in production code?</strong></summary>

The result depends on the table's current definition, so adding or reordering columns can break or slow the application, or expose sensitive data. It transfers and reads unneeded values, including large ones stored separately, and usually prevents index-only scans. Naming columns also documents what the code uses. It remains fine for exploring data by hand.

</details>

<details>
<summary><strong>2. Is there a performance difference between <code>count(*)</code> and <code>count(1)</code>?</strong></summary>

No meaningful one in PostgreSQL. Both count rows. The star in `count(*)` does not mean "read all columns". `count(*)` is the standard form and the clearest. `count(column)` is different, because it skips rows in which that column is `NULL`.

</details>

<details>
<summary><strong>3. What happens if you write <code>SELECT first_name last_name FROM customers</code>?</strong></summary>

You get one column, containing the first names, with the heading `last_name`. Because `AS` is optional, a missing comma turns the second name into an alias, and there is no error.

</details>

<details>
<summary><strong>4. How would you join a first name, an optional middle name and a last name?</strong></summary>

`concat_ws(' ', first_name, middle_name, last_name)`. It skips `NULL` arguments together with their separator. With `||`, one `NULL` would make the whole result `NULL`. An empty string is not skipped, though, so use `nullif(middle_name, '')` if the column can contain one.

</details>

## Exercises

**1.** List each employee's full name in one column and monthly salary, rounded to two decimal places, in another. Show only the Engineering department.

<details>
<summary>Show answer</summary>

```sql
SELECT first_name || ' ' || last_name AS employee,
       round(salary / 12, 2) AS monthly_salary
FROM employees
WHERE department = 'Engineering'
ORDER BY employee_id;
```

```text
   employee   | monthly_salary
--------------+----------------
 Marcus Bell  |       10000.00
 Tomas Rivera |        7916.67
 Yuki Sato    |        6500.00
 Amara Diallo |        6500.00
(4 rows)
```

</details>

**2.** Produce sentences such as "The Silent Harbour (2019) costs 12.99" for books 1 and 11. What goes wrong for book 11, and how can you fix it?

<details>
<summary>Show answer</summary>

Book 11 has no publication year, so joining with `||` alone would give `NULL` for the whole sentence. Make the part in parentheses optional:

```sql
SELECT concat(title, ' (' || published_year || ')', ' costs ', price) AS sentence
FROM books
WHERE book_id IN (1, 11)
ORDER BY book_id;
```

```text
               sentence
---------------------------------------
 The Silent Harbour (2019) costs 12.99
 Collected Folk Tales costs 9.99
(2 rows)
```

`' (' || published_year || ')'` is `NULL` when the year is missing, and `concat` skips it as one piece. This is a case where the behaviour of `||` is useful.

</details>

**3.** Find the fault without running it: `SELECT title AS 'Book title' FROM books;`

<details>
<summary>Show answer</summary>

Single quotes make a text literal, not a name, so this is a syntax error in PostgreSQL. Write `AS "Book title"`, or better, `AS book_title`.

</details>

## Summary

- `SELECT` builds a new result from columns and expressions. Nothing in the table changes.
- Name the columns you need. Keep `*` for exploring.
- Give every calculated column an alias, and always write `AS`.
- `concat_ws` handles missing values when you join text.
- `SELECT` works without a table, and `VALUES` supplies test rows.

---

Previous: [Range Types](../03-data-types/07-range-types.md) | [Module 4 contents](README.md) | Next: [Filtering with WHERE](02-filtering-with-where.md)
