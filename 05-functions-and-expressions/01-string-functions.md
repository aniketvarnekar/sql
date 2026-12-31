# String Functions

Previous: [Logical Execution Order](../04-query-fundamentals/07-logical-execution-order.md) | [Module 5 contents](README.md) | Next: [Numeric Functions](02-numeric-functions.md)

Text arrives untidy: stray spaces, mixed capitals, two facts squeezed into one column. PostgreSQL has a large set of functions for cleaning, cutting and building text. This chapter covers the ones you will use regularly, and the few that do not do what their name suggests.

**You will learn to:**

- clean text and change its letter case
- take text apart by position or by separator
- build text safely with `concat`, `format` and `string_agg`
- avoid the traps in `trim`, `initcap` and `split_part`

Sorting and comparing text are covered in [Text and Collations](../03-data-types/02-text-and-collations.md), and searching in [Pattern Matching and Regex](../04-query-fundamentals/03-pattern-matching-and-regex.md).

## Finding a function

You do not need to memorise the list. In `psql`, `\df` searches function names, with `*` as a wildcard. `\df *trim*` lists everything with "trim" in its name, together with its arguments and result type. The PostgreSQL manual has a chapter called "Functions and Operators" that is worth skimming once.

## Letter case

```sql
SELECT upper('Bread and Salt') AS upper,
       lower('Bread and Salt') AS lower,
       initcap('bread and salt') AS initcap,
       initcap('ronald mcdonald') AS a_name;
```

```text
     upper      |     lower      |    initcap     |     a_name
----------------+----------------+----------------+-----------------
 BREAD AND SALT | bread and salt | Bread And Salt | Ronald Mcdonald
(1 row)
```

`initcap` capitalises every word and makes everything else lower case. That is wrong for many real names, such as McDonald or van Gogh. Never use it to "correct" what people have typed about themselves.

## Trimming

Spaces at the start or end of a value are invisible, and they break comparisons:

```sql
SELECT 'London ' = 'London' AS equal,
       trim('  London ') = 'London' AS equal_after_trim,
       length('  London ') AS before,
       length(trim('  London ')) AS after;
```

```text
 equal | equal_after_trim | before | after
-------+------------------+--------+-------
 f     | t                |      9 |     6
(1 row)
```

`ltrim` and `rtrim` clean only the left or right side. By default they remove ordinary spaces, not tabs or line breaks. For all white space, use `regexp_replace(value, '^\s+|\s+$', '', 'g')`, or name the characters: `trim(E' \t\n' FROM value)`.

### trim removes characters, not words

You can tell `trim` what to remove. The second argument is a **set of characters**, not a piece of text:

```sql
SELECT ltrim('www.wow.example', 'www.') AS wrong,
       regexp_replace('www.wow.example', '^www\.', '') AS right;
```

```text
   wrong    |    right
------------+-------------
 ow.example | wow.example
(1 row)
```

`ltrim` removed every `w` and `.` from the left until it met another character, including the first letter of "wow". To remove a prefix, use a regular expression with `^`.

## Cutting by position

![The email asha.rao@example.com with numbered characters, and what left, right, position, substring and split_part return.](images/string-positions.svg)

*Figure 1. Positions start at 1.*

| Function | Returns |
|---|---|
| `left(text, n)` | The first `n` characters |
| `right(text, n)` | The last `n` characters |
| `left(text, -n)` | Everything except the last `n` |
| `substring(text, start, length)` | `length` characters from position `start` |
| `position(part IN text)` | Where `part` first appears, or 0 if it does not |
| `length(text)` | The number of characters |

```sql
SELECT left('ISBN-97803064', 4) AS first_four,
       right('ISBN-97803064', 4) AS last_four,
       left('report.csv', -4) AS without_extension,
       position('-' IN 'ISBN-97803064') AS found,
       position('/' IN 'ISBN-97803064') AS not_found;
```

```text
 first_four | last_four | without_extension | found | not_found
------------+-----------+-------------------+-------+-----------
 ISBN       | 3064      | report            |     5 |         0
(1 row)
```

None of them fails when the text is too short. `left('ab', 10)` is simply `'ab'`.

## Cutting by separator

`split_part(text, separator, n)` returns the *n*th piece. Negative numbers count from the end:

```sql
SELECT split_part('2025/07/invoice.pdf', '/', 1) AS first,
       split_part('2025/07/invoice.pdf', '/', -1) AS last,
       split_part('2025/07/invoice.pdf', '/', 9) = '' AS missing_is_empty;
```

```text
 first |    last     | missing_is_empty
-------+-------------+------------------
 2025  | invoice.pdf | t
(1 row)
```

A piece that does not exist is an **empty string**, not `NULL` and not an error. Wrap it in `nullif(..., '')` if you want `NULL`.

To get all pieces, turn the text into rows:

```sql
SELECT string_to_table('fiction, travel,cooking', ',') AS raw,
       trim(string_to_table('fiction, travel,cooking', ',')) AS cleaned;
```

```text
   raw   | cleaned
---------+---------
 fiction | fiction
  travel | travel
 cooking | cooking
(3 rows)
```

> [!TIP]
> If you find yourself splitting the same column in many queries, the column holds more than one fact. Store the facts separately ([Module 2](../02-relational-model/01-relations-tuples-and-keys.md) and [Module 13](../13-data-modelling/03-first-to-third-normal-form.md)).

## Replacing

| Function | Does |
|---|---|
| `replace(text, from, to)` | Replaces every occurrence of a piece of text |
| `translate(text, from, to)` | Replaces single characters, one for one |
| `regexp_replace(text, pattern, to, flags)` | Replaces whatever matches a pattern |
| `overlay(text PLACING new FROM start FOR length)` | Replaces by position |

```sql
SELECT replace('12,50 EUR', ',', '.') AS replaced,
       translate('(020) 7946-0018', '() -', '') AS removed_characters,
       overlay('4111222233334444' PLACING '********' FROM 5 FOR 8) AS masked;
```

```text
 replaced  | removed_characters |      masked
-----------+--------------------+------------------
 12.50 EUR | 02079460018        | 4111********4444
(1 row)
```

`translate` deletes characters that have no counterpart in the third argument, which makes it a quick way to strip punctuation. `replace` changes *every* occurrence, with no option to change only the first.

## Building text

### concat, concat_ws and ||

[SELECT and Expressions](../04-query-fundamentals/01-select-and-expressions.md#combining-text) introduced these. In short: `||` returns `NULL` if any part is `NULL`, and `concat` and `concat_ws` skip `NULL`.

### format

For longer sentences, `format` is easier to read than a chain of `||`. `%s` marks where each value goes:

```sql
SELECT format('%s has %s copies at %s each', title, stock, price) AS line
FROM books
WHERE book_id <= 2
ORDER BY book_id;
```

```text
                      line
-------------------------------------------------
 The Silent Harbour has 40 copies at 12.99 each
 Queries in Practice has 25 copies at 34.50 each
(2 rows)
```

It has two further placeholders for writing SQL that creates SQL: `%I` for a name and `%L` for a literal. They add quotes exactly where needed:

```sql
SELECT format('SELECT * FROM %I WHERE city = %L', 'order', 'L''Aquila') AS statement;
```

```text
                   statement
------------------------------------------------
 SELECT * FROM "order" WHERE city = 'L''Aquila'
(1 row)
```

`order` is a reserved word, so it was quoted, and the apostrophe in the city was doubled. Always use `%I` and `%L` when building statements in PL/pgSQL ([Module 16](../16-functions-procedures-and-triggers/02-plpgsql-fundamentals.md#dynamic-sql)). Joining the pieces with `||` is how SQL injection happens.

### Padding

`lpad` and `rpad` bring text to a fixed length:

```sql
SELECT lpad(order_id::text, 6, '0') AS order_number,
       lpad('1234567', 6, '0') AS cut_off
FROM orders
WHERE order_id IN (7, 14)
ORDER BY order_id;
```

```text
 order_number | cut_off
--------------+---------
 000007       | 123456
 000014       | 123456
(2 rows)
```

Notice the last column. `lpad` also *shortens* text that is too long, so order 1,234,567 would silently become 123456. Choose a length you will never exceed.

### Combining rows

`string_agg` joins values from many rows. It is an aggregate function, covered with the others in [Module 6](../06-aggregation/01-aggregate-functions.md#collecting-values):

```sql
SELECT string_agg(first_name, ', ' ORDER BY first_name) AS team
FROM employees
WHERE department = 'Engineering';
```

```text
            team
----------------------------
 Amara, Marcus, Tomas, Yuki
(1 row)
```

## Functions on columns and indexes

As with any function, `WHERE lower(email) = 'asha.rao@example.com'` cannot use an ordinary index on `email`. If you search this way often, create an index on the expression, `lower(email)` ([Module 19](../19-indexes/04-partial-and-expression-indexes.md#expression-indexes)). Better still, clean the text once when storing it, and not in every query.

## Differences in other databases

| Task | PostgreSQL | MySQL | SQL Server | Oracle |
|---|---|---|---|---|
| Length in characters | `length` | `CHAR_LENGTH` | `LEN`, ignores trailing spaces | `LENGTH` |
| Find a position | `position`, `strpos` | `LOCATE`, `INSTR` | `CHARINDEX` | `INSTR` |
| Part of a text | `substring` | `SUBSTRING` | `SUBSTRING` | `SUBSTR` |
| Combine rows | `string_agg` | `GROUP_CONCAT` | `STRING_AGG` | `LISTAGG` |

MySQL's `LENGTH` counts *bytes*, a common surprise when moving between the two.

## Common mistakes

- **Using `trim` to remove a word.** It removes any of the characters.
- **Applying `initcap` to people's names.**
- **Expecting `split_part` to return `NULL`** for a missing piece.
- **Padding identifiers to a length they will outgrow.**
- **Cleaning the same column in every query** instead of once, on the way in.

## Interview questions

<details>
<summary><strong>1. How would you extract the domain from an email address?</strong></summary>

`split_part(email, '@', 2)`, or `substring(email FROM '@(.+)$')`. The first returns an empty string if there is no `@`, the second `NULL`. An address may technically contain a quoted `@` before the real one, in which case `split_part(email, '@', -1)` is safer.

</details>

<details>
<summary><strong>2. What is the difference between <code>replace</code> and <code>translate</code>?</strong></summary>

`replace` substitutes a whole piece of text with another. `translate` works on single characters: each character in its second argument is replaced by the one at the same position in the third, or deleted if there is none. `translate('2.500,75', '.,', ',.')` swaps points and commas in one step, which would take three `replace` calls.

</details>

<details>
<summary><strong>3. How do <code>concat</code> and <code>||</code> differ?</strong></summary>

With `||`, a `NULL` operand makes the whole result `NULL`. `concat` ignores `NULL` arguments, and accepts values of any type. `concat_ws` does the same and puts a separator between the values that remain.

</details>

<details>
<summary><strong>4. How would you turn a comma-separated column into rows, and why is such a column a poor design?</strong></summary>

`string_to_table(column, ',')`, or `unnest(string_to_array(column, ','))`, with `trim` for spaces. The design prevents foreign keys and simple comparisons, makes adding or removing one value awkward, and makes searching slow and error-prone. A separate table with one row per value solves all of these.

</details>

## Exercises

**1.** Show each customer's initials, such as "A.R.", for customers 1 to 3.

<details>
<summary>Show answer</summary>

```sql
SELECT left(first_name, 1) || '.' || left(last_name, 1) || '.' AS initials
FROM customers
WHERE customer_id <= 3
ORDER BY customer_id;
```

```text
 initials
----------
 A.R.
 B.C.
 C.M.
(3 rows)
```

</details>

**2.** Create a *slug* for a web address from each title: lower case, with every run of other characters replaced by a hyphen, and none at the ends. Test it on `'The Silent Harbour'` and on `'  C++ & SQL: A Guide! '`.

<details>
<summary>Show answer</summary>

```sql
SELECT trim('-' FROM regexp_replace(lower(title), '[^a-z0-9]+', '-', 'g')) AS slug
FROM (VALUES ('The Silent Harbour'), ('  C++ & SQL: A Guide! ')) AS t (title);
```

```text
        slug
--------------------
 the-silent-harbour
 c-sql-a-guide
(2 rows)
```

Here the behaviour of `trim` is welcome, since the set contains a single character. Accented letters would also become hyphens. The `unaccent` extension can convert them first.

</details>

**3.** Swap points and commas in `'1.234.567,89'` to give `'1,234,567.89'`.

<details>
<summary>Show answer</summary>

```sql
SELECT translate('1.234.567,89', '.,', ',.') AS swapped;
```

```text
   swapped
--------------
 1,234,567.89
(1 row)
```

With `replace` you would need a temporary third character, because after the first step you could no longer tell the two apart.

</details>

## Summary

- `trim` removes characters from a set. To remove a prefix, use `regexp_replace` with `^`.
- Positions start at 1, and functions that cut text do not fail on short values.
- `split_part` returns an empty string for a missing piece, and accepts negative positions.
- Use `format` for longer text, with `%I` and `%L` when building SQL.
- Clean text when you store it, so that queries can stay simple.

---

Previous: [Logical Execution Order](../04-query-fundamentals/07-logical-execution-order.md) | [Module 5 contents](README.md) | Next: [Numeric Functions](02-numeric-functions.md)
