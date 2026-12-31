# Numeric Functions

Previous: [String Functions](01-string-functions.md) | [Module 5 contents](README.md) | Next: [Date and Time Functions](03-date-and-time-functions.md)

Most calculations in SQL need nothing beyond `+`, `-`, `*` and `/`. The functions in this chapter handle what surrounds them: rounding in the right direction, sorting values into bands, calculating percentages without dividing by zero, and presenting a number the way a person expects to read it.

**You will learn to:**

- choose between `round`, `trunc`, `ceil` and `floor`
- calculate percentages and changes safely
- group numbers into bands
- format numbers for display
- generate sequences and random values

The types themselves, and the traps of integer division and floats, are in [Numeric Types](../03-data-types/01-numeric-types.md).

## Rounding

![On a number line, floor goes down, ceil goes up, trunc goes towards zero and round goes to the nearest.](images/rounding-functions.svg)

*Figure 1. Four ways to reach a whole number.*

The functions differ most for negative numbers:

```sql
SELECT n,
       floor(n) AS floor,
       ceil(n) AS ceil,
       trunc(n) AS trunc,
       round(n) AS round
FROM (VALUES (2.5), (-2.5), (2.1), (-2.1)) AS t (n);
```

```text
  n   | floor | ceil | trunc | round
------+-------+------+-------+-------
  2.5 |     2 |    3 |     2 |     3
 -2.5 |    -3 |   -2 |    -2 |    -3
  2.1 |     2 |    3 |     2 |     2
 -2.1 |    -3 |   -2 |    -2 |    -2
(4 rows)
```

For a value exactly halfway, such as 2.5, `round` on a `numeric` moves away from zero. On a float it moves to the nearest *even* number, so `round(2.5::double precision)` is 2 ([Numeric Types](../03-data-types/01-numeric-types.md#rounding-differs-by-type)).

| Need | Function |
|---|---|
| The usual rounding of a price or average | `round` |
| How many boxes for 25 items, 10 to a box | `ceil(25 / 10.0)` |
| How many *full* boxes | `floor(25 / 10.0)` |
| Cut off digits without rounding | `trunc` |

`round` and `trunc` take an optional number of decimal places. A negative number rounds to tens, hundreds and so on:

```sql
SELECT round(1234.567, 2) AS cents,
       trunc(1234.567, 2) AS cut_off,
       round(1234.567, -2) AS hundreds;
```

```text
  cents  | cut_off | hundreds
---------+---------+----------
 1234.57 | 1234.56 |     1200
(1 row)
```

### round with decimals needs numeric

This version of `round` exists only for `numeric`. With a float it fails, and the message puzzles many people:

```sql
SELECT round(sqrt(2), 2);
```

```text
ERROR:  function round(double precision, integer) does not exist
LINE 1: SELECT round(sqrt(2), 2);
               ^
HINT:  No function matches the given name and argument types. You might need to add explicit type casts.
```

`sqrt(2)` returns `double precision`. Convert the value first:

```sql
SELECT round(sqrt(2)::numeric, 2) AS rounded;
```

```text
 rounded
---------
    1.41
(1 row)
```

## Other everyday functions

| Function | Result | Example |
|---|---|---|
| `abs(x)` | The distance from zero | `abs(-3)` is 3 |
| `sign(x)` | -1, 0 or 1 | `sign(-3)` is -1 |
| `div(a, b)` | Whole-number quotient | `div(7, 2)` is 3 |
| `mod(a, b)`, `a % b` | Remainder | `7 % 2` is 1 |
| `power(a, b)`, `a ^ b` | `a` to the power of `b` | `2 ^ 10` is 1024 |
| `sqrt(x)` | Square root | `sqrt(16)` is 4 |
| `ln(x)`, `log(x)` | Natural and base-10 logarithm | `log(1000)` is 3 |
| `greatest(a, b, ...)` | The largest argument | `greatest(3, 9, 5)` is 9 |
| `least(a, b, ...)` | The smallest argument | `least(3, 9, 5)` is 3 |

The remainder takes the sign of the first number: `-7 % 3` is -1. Java does the same, while Python returns 2.

`greatest` and `least` compare values *within a row*. `max` and `min` compare *rows*. They are handy for setting limits:

```sql
SELECT title, price,
       least(price * 0.8, price - 5) AS lowest_price,
       greatest(price * 0.8, 12) AS never_below_12
FROM books
WHERE book_id IN (1, 2, 4)
ORDER BY book_id;
```

```text
          title          | price | lowest_price | never_below_12
-------------------------+-------+--------------+----------------
 The Silent Harbour      | 12.99 |         7.99 |             12
 Queries in Practice     | 34.50 |       27.600 |         27.600
 Designing Small Systems | 42.00 |       33.600 |         33.600
(3 rows)
```

It is easy to choose the wrong one of the pair. To keep a value from going *below* a minimum, you need `greatest`.

## Percentages

A percentage has two hazards: integer division, and a total of zero. This pattern handles both:

```text
round(100.0 * part / nullif(total, 0), 1)
```

`100.0` makes the calculation decimal, and `nullif` turns a zero total into `NULL`, so the result is `NULL` and not an error. How much did each price change?

```sql
SELECT b.title,
       p.price AS old_price,
       b.price AS new_price,
       round(100.0 * (b.price - p.price) / nullif(p.price, 0), 1) AS change_percent
FROM books AS b
JOIN price_history AS p ON p.book_id = b.book_id
WHERE p.valid_to IS NOT NULL
ORDER BY b.title;
```

```text
        title        | old_price | new_price | change_percent
---------------------+-----------+-----------+----------------
 Bread and Salt      |     24.00 |     22.00 |           -8.3
 Queries in Practice |     29.99 |     34.50 |           15.0
 The Glass Orchard   |     14.99 |     12.99 |          -13.3
(3 rows)
```

The change is divided by the *old* value. Dividing by the new one is a frequent mistake.

Two more points about percentages:

- **They do not reverse.** A price that rises by 10% and falls by 10% ends 1% lower than it began.
- **Do not average them.** The average of 50% of 2 and 10% of 1,000 is not 30% of anything. Add up the parts and the totals, and divide once.

## Bands

To count values by range, turn each value into a band. For equal widths, arithmetic is enough:

```sql
SELECT floor(price / 10) * 10 AS from_price,
       count(*) AS books
FROM books
GROUP BY from_price
ORDER BY from_price;
```

```text
 from_price | books
------------+-------
          0 |     1
         10 |     6
         20 |     2
         30 |     2
         40 |     1
(5 rows)
```

`width_bucket(value, low, high, count)` does this for a fixed interval. It returns 0 for values below it, and `count + 1` for values at or above the top. For uneven bands it takes a list of lower limits:

```sql
SELECT title, price,
       width_bucket(price, ARRAY[0, 15, 30]) AS band
FROM books
WHERE book_id <= 5
ORDER BY price;
```

```text
          title          | price | band
-------------------------+-------+------
 The Silent Harbour      | 12.99 |    1
 The Last Cartographer   | 14.50 |    1
 A Winter in Kyoto       | 18.00 |    2
 Queries in Practice     | 34.50 |    3
 Designing Small Systems | 42.00 |    3
(5 rows)
```

Band 1 starts at 0, band 2 at 15, and band 3 at 30. If the bands have names, `CASE` is clearer ([chapter 4](04-case-expressions.md)).

## Formatting for display

`to_char` turns a number into text, following a pattern:

| In the pattern | Means |
|---|---|
| `9` | A digit, left out if it is a leading zero |
| `0` | A digit, always shown |
| `,` and `.` | Separators, always as written |
| `G` and `D` | Separators according to the server's locale |
| `FM` at the start | No padding |

```sql
SELECT '[' || to_char(1234567.5, '9,999,999.00') || ']' AS padded,
       '[' || to_char(1234567.5, 'FM9,999,999.00') || ']' AS trimmed,
       to_char(7, 'FM000') AS leading_zeros,
       to_char(0.5, 'FM9.00') AS no_zero,
       to_char(0.5, 'FM0.00') AS with_zero,
       to_char(12345, 'FM999') AS too_small;
```

```text
     padded      |    trimmed     | leading_zeros | no_zero | with_zero | too_small
-----------------+----------------+---------------+---------+-----------+-----------
 [ 1,234,567.50] | [1,234,567.50] | 007           | .50     | 0.50      | ###
(1 row)
```

Three things to notice. Without `FM` there is a leading space, reserved for a minus sign. Use `0` for the last digit before the point, or half becomes `.50`. A pattern that is too short gives `###` and no error.

> [!TIP]
> Format at the last moment, and preferably in the application, which knows the reader's language. A formatted number is text: it sorts as text, and cannot be added up.

## Generating numbers

`generate_series(start, stop, step)` produces rows. It fills gaps in reports and creates test data:

```sql
SELECT n, n * n AS square
FROM generate_series(1, 10, 3) AS n;
```

```text
 n  | square
----+--------
  1 |      1
  4 |     16
  7 |     49
 10 |    100
(4 rows)
```

The end is included only if a step lands on it exactly.

### Random values

`random()` returns a number from 0 up to, but not including, 1. `random(1, 6)` returns a whole number in the range, both ends included (since PostgreSQL 17):

```sql
SELECT count(*) AS throws,
       min(dice) AS lowest,
       max(dice) AS highest,
       count(DISTINCT dice) AS different_values
FROM (SELECT random(1, 6) AS dice FROM generate_series(1, 1000)) AS t;
```

```text
 throws | lowest | highest | different_values
--------+--------+---------+------------------
   1000 |      1 |       6 |                6
(1 row)
```

`random()` is calculated again for every row. `setseed(0.5)` makes the following values repeatable within a session, which is useful for test data.

To pick random rows, `ORDER BY random() LIMIT 5` is fine for small tables. It has to read and sort everything, so for large ones consider `TABLESAMPLE`, which reads a random selection of the table's pages ([Module 21](../21-query-tuning/03-common-anti-patterns.md#random-rows)).

> [!WARNING]
> `random()` is not suitable for passwords, tokens or anything else that must not be guessed. Use `gen_random_uuid()`, or `gen_random_bytes()` from the `pgcrypto` extension.

## Differences in other databases

- **`trunc`** is `TRUNCATE(x, d)` in MySQL. SQL Server uses `ROUND(x, d, 1)`.
- **`^`** means power in PostgreSQL. In MySQL and SQL Server it is a bitwise operator, so use `POWER`.
- **`greatest` and `least`** ignore `NULL` in PostgreSQL. In MySQL and Oracle, one `NULL` makes the result `NULL`. SQL Server has had both functions since 2022.
- **`generate_series`** exists in SQL Server from 2022. Elsewhere, a recursive query does the job ([Module 8](../08-subqueries-ctes-and-set-operations/06-recursive-ctes.md)).

## Common mistakes

- **Calling `round(x, 2)` on a float.** Convert to `numeric` first.
- **Confusing `trunc` with `floor`** for negative numbers.
- **Rounding in the middle of a calculation.**
- **Dividing by a total that may be zero.** Use `nullif`.
- **Averaging percentages.**
- **Sorting by a formatted number.** `ORDER BY to_char(price, ...)` sorts text. Sort by `price`.

## Interview questions

<details>
<summary><strong>1. What is the difference between <code>floor</code> and <code>trunc</code>?</strong></summary>

`floor` goes down to the next lower whole number, and `trunc` cuts off the decimals, moving towards zero. They agree for positive numbers. For -2.5, `floor` gives -3 and `trunc` gives -2. `trunc` can also keep a number of decimal places.

</details>

<details>
<summary><strong>2. How do you prevent a division by zero?</strong></summary>

Write `a / nullif(b, 0)`. When `b` is 0 the divisor becomes `NULL`, and so does the result. Add `coalesce(..., 0)` only if zero is really the right answer: "no sales" and "0% growth" are different statements. A condition in `WHERE` is not a reliable guard, because the order of evaluation is not defined.

</details>

<details>
<summary><strong>3. How would you count rows by price range?</strong></summary>

For equal ranges, group by `floor(price / 10) * 10`, or by `width_bucket(price, low, high, n)`. For uneven ranges, use `CASE`, or `width_bucket` with an array of limits. Ranges without rows do not appear. To show them with zero, start from a list of all ranges and use an outer join.

</details>

<details>
<summary><strong>4. Why might you calculate values in SQL but format them in the application?</strong></summary>

Formatting depends on the reader's language and region, which the application knows. Formatted values are text, so they can no longer be sorted, compared or summed as numbers. Keeping data and presentation apart also lets different clients share the same query.

</details>

## Exercises

**1.** Books are shipped in boxes of 12. For books 1 to 3, how many boxes are needed for the stock, and how many copies are in the last box?

<details>
<summary>Show answer</summary>

```sql
SELECT title, stock,
       ceil(stock / 12.0) AS boxes,
       CASE WHEN stock % 12 = 0 THEN 12 ELSE stock % 12 END AS in_last_box
FROM books
WHERE book_id <= 3
ORDER BY book_id;
```

```text
        title        | stock | boxes | in_last_box
---------------------+-------+-------+-------------
 The Silent Harbour  |    40 |     4 |           4
 Queries in Practice |    25 |     3 |           1
 A Winter in Kyoto   |    12 |     1 |          12
(3 rows)
```

`12.0` matters: `ceil(40 / 12)` would divide first, discard the fraction, and give 3. The `CASE` handles a last box that is exactly full.

</details>

**2.** The bookshop wants prices that end in .99: round each price up to the next whole number and subtract 0.01. Try it on 12.99, 14.50 and 18.00. Is any result a surprise?

<details>
<summary>Show answer</summary>

```sql
SELECT price, ceil(price) - 0.01 AS charm_price
FROM (VALUES (12.99), (14.50), (18.00)) AS t (price);
```

```text
 price | charm_price
-------+-------------
 12.99 |       12.99
 14.50 |       14.99
 18.00 |       17.99
(3 rows)
```

18.00 is already whole, so `ceil` leaves it alone and the price *falls* by a cent. That may be what the shop wants, but it is worth asking. `floor(price) + 0.99` would raise it to 18.99.

</details>

**3.** What percentage of all copies sold, by quantity, does each of the three best-selling books account for? (The total can be found with `(SELECT sum(quantity) FROM order_items)`.)

<details>
<summary>Show answer</summary>

```sql
SELECT b.title,
       sum(oi.quantity) AS copies,
       round(100.0 * sum(oi.quantity)
             / (SELECT sum(quantity) FROM order_items), 1) AS percent
FROM order_items AS oi
JOIN books AS b ON b.book_id = oi.book_id
GROUP BY b.book_id, b.title
ORDER BY copies DESC, b.title
LIMIT 3;
```

```text
        title        | copies | percent
---------------------+--------+---------
 Queries in Practice |      5 |    17.9
 A Winter in Kyoto   |      4 |    14.3
 Bread and Salt      |      3 |    10.7
(3 rows)
```

Two more books, "Collected Folk Tales" and "The Glass Orchard", also sold 3 copies. Only the sort by title decides which of the three gets the last place. The query counts every order, including cancelled and pending ones. A real sales report would have to decide which to include.

</details>

## Summary

- `floor` goes down, `ceil` up, `trunc` towards zero, and `round` to the nearest.
- `round(x, 2)` needs a `numeric` value.
- For percentages, use `100.0 * part / nullif(total, 0)`.
- `greatest` and `least` work within a row and are good for setting limits.
- Use `to_char` with `FM` and `0` for display, and format as late as possible.
- `generate_series` creates rows of numbers.

---

Previous: [String Functions](01-string-functions.md) | [Module 5 contents](README.md) | Next: [Date and Time Functions](03-date-and-time-functions.md)
