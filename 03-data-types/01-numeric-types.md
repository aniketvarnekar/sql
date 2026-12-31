# Numeric Types

Previous: [Relational Algebra](../02-relational-model/04-relational-algebra.md) | [Module 3 contents](README.md) | Next: [Text and Collations](02-text-and-collations.md)

Choosing a number type looks like a minor detail. Yet it decides whether an invoice adds up, whether an average is silently rounded down, and whether a busy table stops accepting rows one day. PostgreSQL has three families of number, and each is right for a different job.

**You will learn to:**

- choose between integer, exact decimal and floating-point types
- avoid integer division and rounding surprises
- store money correctly
- recognise when a key column will run out of values

## The three families

| Family | Types | Stores | Use for |
|---|---|---|---|
| **Integer** | `smallint`, `integer`, `bigint` | Whole numbers, exactly | Counts, identifiers |
| **Exact decimal** | `numeric`, also called `decimal` | Decimal numbers, exactly | Money, anything you must be able to check by hand |
| **Floating point** | `real`, `double precision` | Close approximations | Measurements, scientific and statistical work |

```mermaid
flowchart TD
    A{"Whole numbers only?"} -->|Yes| B{"Could it pass<br/>2.1 billion?"}
    B -->|No| C["integer"]
    B -->|"Yes, or unsure"| D["bigint"]
    A -->|No| E{"Must the result be<br/>exactly right?"}
    E -->|"Yes: money, tax, grades"| F["numeric"]
    E -->|"No: sensor data, statistics"| G["double precision"]
```

## Integers

| Type | Size | Range |
|---|---|---|
| `smallint` | 2 bytes | -32,768 to 32,767 |
| `integer` | 4 bytes | About ±2.1 billion |
| `bigint` | 8 bytes | About ±9.2 quintillion (9.2 × 10¹⁸) |

`integer` is the usual choice. PostgreSQL never wraps around silently, as C or Java would. It raises an error:

```sql
SELECT 2147483647 + 1;
```

```text
ERROR:  integer out of range
```

Making one side a `bigint` makes the calculation a `bigint` too:

```sql
SELECT 2147483647::bigint + 1 AS result;
```

```text
   result
------------
 2147483648
(1 row)
```

The `::` operator converts a value to another type. It is PostgreSQL's short form of the standard `CAST(value AS type)`.

### Running out of keys

An `integer` primary key allows 2.1 billion rows. That sounds unlimited, but a table that logs 1,000 events per second reaches it in 25 days. When it does, every insert fails, and simply changing the column to `bigint` rewrites an enormous table and blocks it for hours. [Module 14](../14-schema-migrations/03-expand-and-contract.md#from-integer-to-bigint) shows a way without the downtime, but it takes weeks to prepare.

Use `bigint` for the keys of any table that could grow large. It costs four extra bytes per row, and often less than that, because PostgreSQL pads columns to fit memory boundaries. Gaps count too: numbers used by failed inserts are not reused, so keys run out sooner than the row count suggests.

### Integer division

Dividing two integers gives an integer. The fraction is discarded, not rounded:

```sql
SELECT 7 / 2      AS integer_division,
       7 % 2      AS remainder,
       7 / 2.0    AS decimal_division,
       -7 / 2     AS towards_zero;
```

```text
 integer_division | remainder |  decimal_division  | towards_zero
------------------+-----------+--------------------+--------------
                3 |         1 | 3.5000000000000000 |           -3
(1 row)
```

This causes many wrong percentages. What share of orders has been delivered?

```sql
SELECT count(*) FILTER (WHERE status = 'delivered') / count(*) * 100 AS wrong,
       round(100.0 * count(*) FILTER (WHERE status = 'delivered') / count(*), 1) AS right
FROM orders;
```

```text
 wrong | right
-------+-------
     0 |  57.1
(1 row)
```

In the first version, 8 / 14 is already 0 before it is multiplied. Starting with `100.0` makes the whole calculation decimal.

## Exact decimals: numeric

`numeric(precision, scale)` stores decimal digits exactly. **Precision** is the total number of digits, and **scale** the number after the decimal point. The bookstore's `price numeric(8, 2)` holds up to 999,999.99.

Extra decimal places are rounded, without any warning. Too many digits *before* the point is an error:

```sql
SELECT 12.345::numeric(8, 2) AS rounded;
SELECT 1234567.89::numeric(8, 2) AS too_large;
```

```text
 rounded
---------
   12.35
(1 row)

ERROR:  numeric field overflow
DETAIL:  A field with precision 8, scale 2 must round to an absolute value less than 10^6.
```

Plain `numeric`, with neither number, stores as many digits as you give it. Results of calculations use it too, so intermediate steps are not rounded to the scale of the column.

The price of exactness is speed and space. `numeric` arithmetic is done in software and not directly by the processor, so it is slower than integer or floating-point arithmetic. This is noticeable when aggregating many millions of rows, and rarely matters otherwise.

## Floating point: real and double precision

| Type | Size | Reliable digits |
|---|---|---|
| `real` | 4 bytes | About 6 |
| `double precision` | 8 bytes | About 15 |

These are the same as `float` and `double` in most languages, with the same limits. They store numbers in binary, and most decimal fractions have no exact binary form, just as 1/3 has no exact decimal form:

```sql
SELECT 0.1::double precision + 0.2::double precision AS float_sum,
       0.1::double precision + 0.2::double precision = 0.3 AS float_equal,
       0.1 + 0.2 AS numeric_sum,
       0.1 + 0.2 = 0.3 AS numeric_equal;
```

```text
      float_sum      | float_equal | numeric_sum | numeric_equal
---------------------+-------------+-------------+---------------
 0.30000000000000004 | f           |         0.3 | t
(1 row)
```

Small errors build up when you add many values. Ten payments of 0.10 should make exactly 1. (`generate_series(1, 10)` produces ten rows.)

```sql
SELECT sum(0.1::double precision) AS float_total,
       sum(0.1::numeric) AS numeric_total
FROM generate_series(1, 10);
```

```text
    float_total     | numeric_total
--------------------+---------------
 0.9999999999999999 |           1.0
(1 row)
```

Three consequences follow:

- **Never compare floats with `=`.** Test whether the difference is small: `abs(a - b) < 0.000001`.
- **Never use floats for money.**
- **Totals can depend on the order of addition**, so the same query may return slightly different results when it runs in parallel.

None of this makes floats bad. A thermometer is only accurate to a tenth of a degree, so an error in the fifteenth digit is irrelevant, and floats are fast and compact.

### Rounding differs by type

This one surprises even experienced developers:

```sql
SELECT round(2.5::numeric) AS numeric_rounds,
       round(2.5::double precision) AS float_rounds,
       round(3.5::double precision) AS float_rounds_3_5;
```

```text
 numeric_rounds | float_rounds | float_rounds_3_5
----------------+--------------+------------------
              3 |            2 |                4
(1 row)
```

`numeric` rounds halves away from zero, as taught in school. Floats round halves to the nearest *even* number, which avoids a bias over many values. The same calculation can therefore give a different result after a change of column type.

## Storing money

| Approach | For | Against |
|---|---|---|
| **`numeric(12, 2)`** | Exact, readable, simple | Slower on very large tables |
| **`bigint` holding cents** | Exact, fast, compact | Everyone must remember to divide by 100. Not every currency has 100 parts: the yen has none, and the Kuwaiti dinar has 1,000 |
| **`money`** | Exact | Displays in the server's locale, stores no currency, and is awkward to calculate with. Avoid it |
| **`double precision`** | None for this purpose | Not exact |

`numeric` is the best default. Payment companies often use whole cents, which is a reasonable choice if every program follows the convention.

If you handle more than one currency, store the currency code in its own column next to the amount. An amount without a currency is not a sum of money.

### Rounding a split

Exact types do not remove the need to round. Splitting 100.00 three ways leaves a cent over:

```sql
SELECT round(100.00 / 3, 2) AS each_share,
       round(100.00 / 3, 2) * 3 AS shares_added_up,
       100.00 - round(100.00 / 3, 2) * 3 AS left_over;
```

```text
 each_share | shares_added_up | left_over
------------+-----------------+-----------
      33.33 |           99.99 |      0.01
(1 row)
```

Decide who gets the last cent, and write it into the code. A common rule is to give the remainder to the last share. For the same reason, decide whether tax is rounded for each line or once for the whole invoice. The two can differ, and accountants will notice.

## What type is a literal?

```sql
SELECT pg_typeof(42) AS a,
       pg_typeof(4200000000) AS b,
       pg_typeof(4.2) AS c,
       pg_typeof(42e0) AS d,
       pg_typeof(sum(quantity)) AS sum_of_integer,
       pg_typeof(avg(quantity)) AS avg_of_integer
FROM order_items;
```

```text
    a    |   b    |    c    |    d    | sum_of_integer | avg_of_integer
---------+--------+---------+---------+----------------+----------------
 integer | bigint | numeric | numeric | bigint         | numeric
(1 row)
```

A whole number is an `integer` if it fits, and a `bigint` if not. Anything with a decimal point or an exponent is `numeric`, never a float. For integers, `sum` returns a larger type than its input, to avoid overflow.

Long literals can contain underscores, which are ignored: `1_000_000`. This was added in PostgreSQL 16.

## Differences in other databases

- **MySQL** has unsigned integers and one-byte `TINYINT`. PostgreSQL has neither. `/` on integers gives a decimal result in MySQL.
- **SQL Server** and **SQLite** discard the fraction in integer division, like PostgreSQL.
- **Oracle** stores nearly all numbers in one type, `NUMBER`, so integer division does not discard anything.

## Common mistakes

- **Using `integer` keys for tables that never stop growing.**
- **Calculating a percentage from two counts without a decimal.**
- **Storing money as a float.**
- **Rounding each step of a calculation.** Keep full precision, and round once at the end.
- **Storing phone numbers, postcodes or card numbers as numbers.** You never add them up, and leading zeros are lost. Use `text`.

## Interview questions

<details>
<summary><strong>1. Why should you not store money as a floating-point number?</strong></summary>

Binary floating point cannot represent most decimal fractions exactly, 0.10 included. The errors are tiny but accumulate in sums and break equality checks, so totals fail to reconcile. Use `numeric`, or an integer count of the smallest currency unit.

</details>

<details>
<summary><strong>2. What does <code>SELECT 5 / 2</code> return in PostgreSQL, and why?</strong></summary>

It returns 2. Both operands are integers, so the division is an integer division and the fraction is discarded. To get 2.5, make one operand decimal: `5 / 2.0` or `5::numeric / 2`.

</details>

<details>
<summary><strong>3. When would you choose <code>bigint</code> over <code>integer</code> for a primary key?</strong></summary>

Whenever the table might approach two billion inserted rows over its lifetime, which includes logs, events and messages. Numbers used by rolled-back inserts also count. Many teams use `bigint` for every key, because the extra storage is small and converting a large live table later is difficult. Columns that refer to the key need the same type.

</details>

<details>
<summary><strong>4. What is the difference between <code>numeric(8,2)</code> and <code>numeric</code>?</strong></summary>

`numeric(8,2)` allows eight digits in total, two of them after the point. It rounds extra decimal places, and rejects values that are too large. Plain `numeric` keeps whatever digits it is given. They are stored in the same way, so the limit is a rule about valid data and does not save space.

</details>

## Exercises

**1.** Choose a type for each: (a) the number of pages in a book, (b) a bank balance, (c) the temperature from a sensor sampled ten times a second, (d) the primary key of a page-view log, (e) an ISBN such as 978-0-306-40615-7.

<details>
<summary>Show answer</summary>

(a) `integer`, or `smallint`. (b) `numeric(14, 2)` or similar. (c) `real` or `double precision`. (d) `bigint`. (e) `text`: it is a label, not a quantity, and older ISBNs can end in X.

</details>

**2.** Calculate the average number of copies per order line in two ways: `sum(quantity) / count(*)` and `avg(quantity)`. Explain the difference.

<details>
<summary>Show answer</summary>

```sql
SELECT sum(quantity) / count(*) AS integer_result,
       round(avg(quantity), 2) AS average
FROM order_items;
```

```text
 integer_result | average
----------------+---------
              1 |    1.22
(1 row)
```

`sum` and `count` both return `bigint` here, so their division discards the fraction. `avg` of an integer column returns `numeric`.

</details>

**3.** A price of 19.99 is reduced by 15%. What does the customer pay? Calculate it with `numeric` and round to two decimal places. Then find out what goes wrong if you use `integer` for the percentage, as in `19.99 * (1 - 15 / 100)`.

<details>
<summary>Show answer</summary>

```sql
SELECT round(19.99 * (1 - 0.15), 2) AS correct,
       19.99 * (1 - 15 / 100) AS no_discount;
```

```text
 correct | no_discount
---------+-------------
   16.99 |       19.99
(1 row)
```

`15 / 100` is integer division and gives 0, so the discount disappears. Write `15 / 100.0`, or store the rate as `numeric`.

</details>

## Summary

- Integers are for counting, `numeric` for exact decimals, and floats for approximate measurements.
- Dividing integers discards the fraction. Make one side decimal.
- Use `bigint` for keys in tables that may grow large.
- Store money as `numeric`, with a currency code if there is more than one.
- Exact types still need a rounding rule. Round once, at the end.

---

Previous: [Relational Algebra](../02-relational-model/04-relational-algebra.md) | [Module 3 contents](README.md) | Next: [Text and Collations](02-text-and-collations.md)
