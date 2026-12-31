# Aggregate Functions

Previous: [Casting and NULL Functions](../05-functions-and-expressions/05-casting-and-null-functions.md) | [Module 6 contents](README.md) | Next: [GROUP BY](02-group-by.md)

The functions in Module 5 take one row and return one value. An **aggregate function** takes *many* rows and returns one value: how many, how much, the highest, the average. This chapter applies them to a whole table, so that you can concentrate on how they behave. The next one applies them to groups.

**You will learn to:**

- use the common aggregates, including those that collect values into lists
- predict what happens with `NULL` and with no rows at all
- count different values
- avoid averaging averages

## The essential five

```sql
SELECT count(*) AS books,
       sum(stock) AS copies,
       round(avg(price), 2) AS average_price,
       min(price) AS lowest_price,
       max(price) AS highest_price
FROM books;
```

```text
 books | copies | average_price | lowest_price | highest_price
-------+--------+---------------+--------------+---------------
    12 |    276 |         22.39 |         9.99 |         42.00
(1 row)
```

Twelve rows went in, and one came out. `min` and `max` also work for text, dates and any other type that can be sorted. `sum` and `avg` need numbers or intervals.

Once you use an aggregate, the result describes all the rows together. You cannot also ask for a value from a single row:

```sql
SELECT title, max(price) FROM books;
```

```text
ERROR:  column "books.title" must appear in the GROUP BY clause or be used in an aggregate function
LINE 1: SELECT title, max(price) FROM books;
               ^
```

"The title of the most expensive book" is a different kind of question. `ORDER BY price DESC LIMIT 1` answers it, or [DISTINCT ON](../04-query-fundamentals/05-distinct-and-distinct-on.md) for one per group.

## NULL is ignored

![A column with 5, 4, NULL and 3: count(*) is 4, count(rating) is 3, the sum is 12 and the average is 4.](images/aggregates-and-null.svg)

*Figure 1. These aggregates skip `NULL`. Only `count(*)` counts every row.*

`count(*)` counts rows. `count(column)` counts the rows in which that column has a value:

```sql
SELECT count(*) AS customers,
       count(city) AS with_a_city,
       count(*) - count(city) AS without_a_city
FROM customers;
```

```text
 customers | with_a_city | without_a_city
-----------+-------------+----------------
        10 |           8 |              2
(1 row)
```

Averages divide by the number of *known* values. That is usually right, but be clear about what the figure says: "the average of those who answered", not "of everyone".

## No rows

What is the total of nothing? For `count` it is 0. For the other aggregates in this chapter it is `NULL`:

```sql
\pset null '(null)'
SELECT count(*) AS count,
       sum(price) AS sum,
       avg(price) AS avg,
       max(price) AS max
FROM books
WHERE price > 1000;
```

```text
Null display is "(null)".
 count |  sum   |  avg   |  max
-------+--------+--------+--------
     0 | (null) | (null) | (null)
(1 row)
```

There is still one result row, even though no book matched. A program that expects a number for `sum` will receive `NULL` the first time a filter matches nothing, so write `coalesce(sum(price), 0)` where zero is the right answer.

## Counting different values

`DISTINCT` inside an aggregate removes duplicates first:

```sql
SELECT count(customer_id) AS orders_by_customers,
       count(DISTINCT customer_id) AS different_customers
FROM orders;
```

```text
 orders_by_customers | different_customers
---------------------+---------------------
                  12 |                   8
(1 row)
```

Twelve orders were placed by eight different people. For combinations of columns, wrap them in parentheses: `count(DISTINCT (customer_id, status))`.

> [!NOTE]
> `count(DISTINCT ...)` must remember or sort every value, so it is much slower than a plain count on large tables. When an estimate is good enough, such as for website visitors, extensions like `hll` give a close answer with very little memory.

`sum(DISTINCT x)` exists too, and is nearly always a mistake. It adds each *amount* once, so two separate payments of 20 count as one. It is sometimes used to hide duplicates from a join, which only works by luck.

## Collecting values

Some aggregates keep the values instead of summarising them:

| Function | Result |
|---|---|
| `string_agg(text, separator)` | One piece of text |
| `array_agg(value)` | An array |
| `jsonb_agg(value)` | A JSON array |
| `jsonb_object_agg(key, value)` | A JSON object |

```sql
SELECT string_agg(name, ', ' ORDER BY name) AS as_text,
       jsonb_agg(author_id ORDER BY author_id) AS as_json
FROM authors
WHERE country IN ('United States', 'Japan');
```

```text
               as_text                |  as_json
--------------------------------------+-----------
 Kenji Mori, Olivia Grant, Ruth Adler | [6, 7, 9]
(1 row)
```

The `ORDER BY` *inside* the parentheses sets the order of the elements. An `ORDER BY` at the end of the query sorts result rows, of which there is only one here. Without the inner one, the order is not guaranteed.

`string_agg` skips `NULL`, while `array_agg` and `jsonb_agg` keep it as an element.

## Yes-or-no questions

`bool_and` is true if a condition holds for all rows, and `bool_or` if it holds for at least one:

```sql
SELECT bool_and(price > 5) AS all_above_5,
       bool_or(stock = 0) AS any_sold_out,
       bool_and(published_year > 2000) AS all_after_2000
FROM books;
```

```text
 all_above_5 | any_sold_out | all_after_2000
-------------+--------------+----------------
 t           | t            | t
(1 row)
```

Careful with the last one. Book 11 has no year, and was ignored. The answer means "all *known* years are after 2000".

## Types and precision

| Input | `sum` returns | `avg` returns |
|---|---|---|
| `integer` | `bigint` | `numeric` |
| `bigint` | `numeric` | `numeric` |
| `numeric` | `numeric` | `numeric` |
| `double precision` | `double precision` | `double precision` |

The larger types prevent overflow. Totals of floats carry small errors, and can vary slightly between runs, one more reason not to use them for money.

Round at the end: `round(avg(price), 2)`, not `avg(round(price, 0))`.

## Do not average averages

Suppose you know the average salary of each department, and want the average for the company:

```sql
SELECT round(avg(department_average), 2) AS average_of_averages,
       (SELECT round(avg(salary), 2) FROM employees) AS real_average
FROM (
    SELECT avg(salary) AS department_average
    FROM employees
    GROUP BY department
) AS d;
```

```text
 average_of_averages | real_average
---------------------+--------------
           100150.00 |     80950.00
(1 row)
```

The first figure gives the one-person Executive department the same weight as the five people in Operations. To combine averages, you need the sums and counts: add up both, then divide. If you store daily summaries for reports, store the sum and the count, not the average.

## Aggregates cannot be nested

"The highest total of any order" is a maximum of sums. `max(sum(...))` is not allowed. Calculate the sums in a subquery first:

```sql
SELECT max(total) AS largest_order,
       round(avg(total), 2) AS average_order
FROM (
    SELECT order_id, sum(quantity * unit_price) AS total
    FROM order_items
    GROUP BY order_id
) AS t;
```

```text
 largest_order | average_order
---------------+---------------
         92.48 |         44.78
(1 row)
```

This two-step pattern is very common. Aggregate to the level you need, then aggregate again.

## Differences in other databases

- **`string_agg`** is `GROUP_CONCAT` in MySQL and SQLite, and `LISTAGG` in Oracle. MySQL cuts the result off at 1,024 bytes by default.
- **`avg` of integers** returns an integer in SQL Server, with the fraction discarded. PostgreSQL, MySQL and Oracle keep it.
- **`bool_and` and `bool_or`** are specific to PostgreSQL. `min` and `max` over a `CASE` that returns 0 or 1 do the same elsewhere.

## Common mistakes

- **Expecting `sum` to return 0 for no rows.**
- **Using `count(column)` when you mean rows**, or the reverse.
- **Averaging averages or percentages.**
- **Relying on the order of `string_agg` without an inner `ORDER BY`.**
- **Using `sum(DISTINCT ...)` to repair a join.**

## Interview questions

<details>
<summary><strong>1. What is the difference between <code>count(*)</code>, <code>count(column)</code> and <code>count(DISTINCT column)</code>?</strong></summary>

`count(*)` counts rows. `count(column)` counts rows in which the column is not `NULL`. `count(DISTINCT column)` counts how many different non-`NULL` values there are. For a `NOT NULL` column the first two agree.

</details>

<details>
<summary><strong>2. What do <code>sum</code> and <code>count</code> return when no rows match?</strong></summary>

`count` returns 0 and `sum` returns `NULL`. The query still returns one row, unless it has a `GROUP BY`, in which case there are no groups and no rows.

</details>

<details>
<summary><strong>3. Why is the average of group averages usually different from the overall average?</strong></summary>

It gives each group the same weight whatever its size. The overall average weights each row equally. They agree only if all groups have the same number of rows, or by coincidence. To combine groups correctly, add up the sums and the counts, and divide.

</details>

<details>
<summary><strong>4. How would you find the average number of items per order?</strong></summary>

In two steps: a subquery groups by order and calculates each order's total quantity, and the outer query averages the results. Alternatively, `sum(quantity)::numeric / count(DISTINCT order_id)`. Neither includes orders without any items. For that, start from `orders` with a left join.

</details>

## Exercises

**1.** How many reviews are there, how many have a comment, and what is the average rating, to two decimal places?

<details>
<summary>Show answer</summary>

```sql
SELECT count(*) AS reviews,
       count(comment) AS with_comment,
       round(avg(rating), 2) AS average_rating
FROM reviews;
```

```text
 reviews | with_comment | average_rating
---------+--------------+----------------
      12 |            9 |           4.00
(1 row)
```

</details>

**2.** Show the titles of all sold-out or nearly sold-out books (fewer than 10 copies) as a single line of text, in alphabetical order.

<details>
<summary>Show answer</summary>

```sql
SELECT string_agg(title, ', ' ORDER BY title) AS to_reorder
FROM books
WHERE stock < 10;
```

```text
               to_reorder
----------------------------------------
 Rivers of Lagos, The Last Cartographer
(1 row)
```

</details>

**3.** A colleague calculates the average customer age with `sum(age) / count(*)`. Some ages are missing. What is wrong, and what should they write?

<details>
<summary>Show answer</summary>

`sum` ignores the missing ages, but `count(*)` counts those customers, so the result is too low. If `age` is an integer, the fraction is lost as well. `avg(age)` handles both. Written by hand, it would be `sum(age)::numeric / count(age)`.

</details>

## Summary

- An aggregate turns many rows into one value.
- Aggregates ignore `NULL`, except `count(*)` and those that collect values into an array or JSON.
- With no rows, `count` is 0 and the others are `NULL`.
- `string_agg`, `array_agg` and `jsonb_agg` collect values. Put `ORDER BY` inside.
- Never average averages, and use a subquery for an aggregate of an aggregate.

---

Previous: [Casting and NULL Functions](../05-functions-and-expressions/05-casting-and-null-functions.md) | [Module 6 contents](README.md) | Next: [GROUP BY](02-group-by.md)
