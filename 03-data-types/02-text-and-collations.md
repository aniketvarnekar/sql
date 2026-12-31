# Text and Collations

Previous: [Numeric Types](01-numeric-types.md) | [Module 3 contents](README.md) | Next: [Dates, Times and Time Zones](03-dates-times-and-time-zones.md)

Storing text in PostgreSQL is easy, because there is really only one type to consider. The difficult part is what happens next: whether two pieces of text are *equal*, and which comes *first*, depends on language, letter case and even on how an accent was typed.

**You will learn to:**

- choose between `text`, `varchar(n)` and `char(n)`
- tell characters from bytes
- control sorting and comparison with collations
- compare text without regard to letter case

## Three types, one winner

| Type | Behaviour |
|---|---|
| `text` | Any length |
| `varchar(n)` | Up to `n` characters. Longer values are rejected |
| `char(n)` | Exactly `n` characters. Shorter values are padded with spaces |

**Use `text`.** In PostgreSQL all three are stored in the same way, and `varchar(n)` is no faster or smaller than `text`. Advice to the contrary comes from other databases.

When there is a real limit, state it as a constraint. Here `~` compares the code with a pattern that means "exactly two capital letters" ([Module 4](../04-query-fundamentals/03-pattern-matching-and-regex.md#regular-expressions) explains such patterns):

```sql
BEGIN;
CREATE TEMP TABLE countries (
    code text PRIMARY KEY CHECK (code ~ '^[A-Z]{2}$'),
    name text NOT NULL CHECK (length(name) BETWEEN 1 AND 100)
);
INSERT INTO countries VALUES ('IN', 'India');
INSERT INTO countries VALUES ('usa', 'United States');
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 1
ERROR:  new row for relation "countries" violates check constraint "countries_code_check"
DETAIL:  Failing row contains (usa, United States).
ROLLBACK
```

A constraint can express more than a maximum length, and can have a name that appears in error messages. `varchar(n)` is still a reasonable choice, and is common in existing schemas. Do not pick 255 out of habit, though. That number has no special meaning in PostgreSQL.

### Two traps

Assigning a long value to a `varchar(n)` column is an error, but *casting* cuts it short without a word, as the SQL standard requires:

```sql
SELECT 'Mountains Without Maps'::varchar(9) AS cut_short;
```

```text
 cut_short
-----------
 Mountains
(1 row)
```

`char(n)` pads with spaces and then ignores them in comparisons, which leads to odd results:

```sql
SELECT octet_length('IN'::char(5)) AS bytes_stored,
       length('IN'::char(5)) AS length_reported,
       'IN'::char(5) = 'IN   '::char(5) AS equal;
```

```text
 bytes_stored | length_reported | equal
--------------+-----------------+-------
            5 |               2 | t
(1 row)
```

There is no good reason to use `char(n)` in a new table, not even for fixed-length codes.

## Characters and bytes

Computers store bytes, and an **encoding** says which bytes stand for which character. PostgreSQL databases normally use UTF-8, which can represent every character in Unicode.

![The letter A takes one byte, é takes two and 語 takes three. The text of all three has length 3 and octet_length 6.](images/utf8-bytes.svg)

*Figure 1. Characters and bytes in UTF-8.*

```sql
SELECT word, length(word) AS characters, octet_length(word) AS bytes
FROM (VALUES ('cafe'), ('café'), ('京都')) AS t (word);
```

```text
 word | characters | bytes
------+------------+-------
 cafe |          4 |     4
 café |          4 |     5
 京都 |          2 |     6
(3 rows)
```

`varchar(n)` and `length` count characters, not bytes. The difference matters when another system has a limit in bytes. PostgreSQL has one of its own: names of tables and columns are cut off at 63 bytes.

### The same text in two forms

Unicode can write "é" either as one character, or as a plain "e" followed by a combining accent. They look identical on screen. In this query, `U&'...'` lets you write a character by its Unicode number:

```sql
SELECT U&'caf\00E9' AS one_character,
       U&'cafe\0301' AS with_combining_accent,
       U&'caf\00E9' = U&'cafe\0301' AS equal,
       U&'caf\00E9' = normalize(U&'cafe\0301') AS equal_after_normalising;
```

```text
 one_character | with_combining_accent | equal | equal_after_normalising
---------------+-----------------------+-------+-------------------------
 café          | café                  | f     | t
(1 row)
```

Files from macOS, copied text and different keyboards all produce such variations. If users search for or log in with text they typed, pass it through `normalize()` before storing it.

## Collations: the rules for order

A **collation** is a set of rules for comparing and sorting text. The same words can be sorted in more than one correct way:

```sql
SELECT string_agg(word, ', ' ORDER BY word COLLATE "C") AS by_byte_value,
       string_agg(word, ', ' ORDER BY word COLLATE "en-x-icu") AS english
FROM (VALUES ('Zoe'), ('apple'), ('Éclair'), ('Banana'), ('eagle')) AS t (word);
```

```text
           by_byte_value           |              english
-----------------------------------+-----------------------------------
 Banana, Zoe, apple, eagle, Éclair | apple, Banana, eagle, Éclair, Zoe
(1 row)
```

The `C` collation compares byte values, so all capitals come before all small letters and accented letters come last. The English collation gives the order a person expects.

Languages disagree with each other as well. In German, "ä" sorts with "a". In Swedish, it is a separate letter after "z":

```sql
SELECT string_agg(word, ', ' ORDER BY word COLLATE "de-x-icu") AS german,
       string_agg(word, ', ' ORDER BY word COLLATE "sv-x-icu") AS swedish
FROM (VALUES ('zebra'), ('äpple'), ('banan')) AS t (word);
```

```text
       german        |       swedish
---------------------+---------------------
 äpple, banan, zebra | banan, zebra, äpple
(1 row)
```

### Choosing a collation

| Collation | Behaviour | Suits |
|---|---|---|
| The database default | Set when the database is created | Most columns |
| `"C"` | Compares bytes. Fast, and never changes | Codes, tokens, identifiers |
| ICU, such as `"en-x-icu"` | Language-aware, and does not depend on the operating system's own rules | Names and titles shown to people |

You can set a collation for a database, for a column, or for one expression with `COLLATE`, as above.

### Sorting numbers inside text

Text sorts character by character, so "Chapter 10" comes before "Chapter 2". ICU has an option for natural order:

```sql
BEGIN;
CREATE COLLATION natural_order (provider = icu, locale = 'en-u-kn');
SELECT string_agg(name, ', ' ORDER BY name) AS default_order,
       string_agg(name, ', ' ORDER BY name COLLATE natural_order) AS natural_order
FROM (VALUES ('Chapter 10'), ('Chapter 2'), ('Chapter 1')) AS t (name);
ROLLBACK;
```

```text
BEGIN
CREATE COLLATION
          default_order           |          natural_order
----------------------------------+----------------------------------
 Chapter 1, Chapter 10, Chapter 2 | Chapter 1, Chapter 2, Chapter 10
(1 row)

ROLLBACK
```

> [!WARNING]
> An index on text is stored in the order of its collation. If an upgrade of the operating system or ICU library changes that order, existing indexes become wrong: searches miss rows, and unique indexes can admit duplicates. PostgreSQL warns about a version mismatch. Rebuild the affected indexes with `REINDEX` when it does. Moving a database's files between different Linux distributions carries the same risk.

## Ignoring letter case

PostgreSQL compares text exactly, so `'London' = 'london'` is false. There are three ways to ignore case.

**1. Convert both sides.** This is simple and works everywhere:

```sql
SELECT first_name, city
FROM customers
WHERE lower(city) = lower('LONDON')
ORDER BY first_name;
```

```text
 first_name |  city
------------+--------
 Ben        | London
 Grace      | London
(2 rows)
```

An ordinary index on `city` cannot help with `lower(city)`. An index on the *expression* `lower(city)` can ([Module 19](../19-indexes/04-partial-and-expression-indexes.md#expression-indexes)). A unique index of that kind also enforces uniqueness regardless of case, which is the usual approach for email addresses:

```sql
BEGIN;
CREATE UNIQUE INDEX customers_email_lower ON customers (lower(email));
INSERT INTO customers (customer_id, first_name, last_name, email, joined_on)
VALUES (100, 'Asha', 'Rao', 'Asha.Rao@Example.com', '2025-08-01');
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
ERROR:  duplicate key value violates unique constraint "customers_email_lower"
DETAIL:  Key (lower(email))=(asha.rao@example.com) already exists.
ROLLBACK
```

Without this index, the insert would have succeeded, because the table's own `UNIQUE` constraint on `email` is case-sensitive.

**2. Use `ILIKE`** for pattern matching without regard to case: `title ILIKE '%silent%'`. [Module 4](../04-query-fundamentals/03-pattern-matching-and-regex.md) covers patterns.

**3. Use a case-insensitive collation.** The column then behaves this way everywhere, with no functions in the queries:

```sql
BEGIN;
CREATE COLLATION ignore_case (provider = icu, locale = 'und-u-ks-level2', deterministic = false);
SELECT 'London' = 'LONDON' COLLATE ignore_case AS equal;
ROLLBACK;
```

```text
BEGIN
CREATE COLLATION
 equal
-------
 t
(1 row)

ROLLBACK
```

`deterministic = false` allows text with different bytes to count as equal. Such collations are slower, and before version 18 did not support `LIKE`.

You may also meet the older `citext` extension, a text type that ignores case. The PostgreSQL documentation now recommends considering a collation instead.

## Special characters in literals

An ordinary literal treats a backslash as a plain character. Put `E` before the quote to use escape sequences:

```sql
SELECT 'line\none' AS plain, E'line\ntwo' AS with_escape;
```

```text
   plain   | with_escape
-----------+-------------
 line\none | line       +
           | two
(1 row)
```

(`psql` marks a line break inside a value with `+`.)

## How large can text be?

A single value can be up to 1 GB. Values above about 2 kB are compressed or moved to separate storage automatically, a mechanism called TOAST ([Module 18](../18-storage-internals/05-toast-and-large-values.md)). You do not need to split long text yourself. Storing whole documents is fine, but `SELECT *` then becomes expensive, so ask only for the columns you need.

## Differences in other databases

| Behaviour | PostgreSQL | MySQL | SQL Server | Oracle |
|---|---|---|---|---|
| Usual type | `text` | `VARCHAR(n)` | `NVARCHAR(n)` | `VARCHAR2(n)` |
| Default comparison | Case-sensitive | Usually ignores case | Usually ignores case | Case-sensitive |
| Empty string | A value | A value | A value | Treated as `NULL` |
| Joining text | `\|\|` or `concat` | `concat` | `+` or `concat` | `\|\|` or `concat` |

## Common mistakes

- **Using `varchar(255)` by reflex.**
- **Using `char(n)` for codes.** The padding causes trouble later.
- **Assuming that `length` returns bytes.**
- **Enforcing unique emails with a plain `UNIQUE` constraint.** It allows the same address in different letter case.
- **Storing several values in one text column.** Use another table, or an array ([chapter 6](06-arrays-and-composite-types.md)).

## Interview questions

<details>
<summary><strong>1. What is the difference between <code>text</code>, <code>varchar(n)</code> and <code>char(n)</code> in PostgreSQL?</strong></summary>

`text` has no length limit, `varchar(n)` rejects values longer than `n` characters, and `char(n)` pads shorter values with spaces. They share the same storage format, and there is no performance advantage to `varchar` or `char`. `text`, with a `CHECK` constraint where a limit is needed, is the usual recommendation.

</details>

<details>
<summary><strong>2. What is a collation, and why does it matter for indexes?</strong></summary>

A collation defines how text is compared and sorted. A B-tree index stores text in collation order, so it can only be used for comparisons with the same collation. If the rules change, for example after a system library upgrade, the index no longer matches the data and must be rebuilt.

</details>

<details>
<summary><strong>3. How would you enforce case-insensitive unique email addresses?</strong></summary>

Create a unique index on `lower(email)` and search with `lower(email) = lower($1)`. Alternatives are a non-deterministic ICU collation on the column, or converting to lower case before storing, together with a `CHECK (email = lower(email))` so that nothing can bypass the rule.

</details>

<details>
<summary><strong>4. Two values look identical but do not compare as equal. What might be the cause?</strong></summary>

Different Unicode forms of the same accented letter, trailing spaces, invisible characters such as a non-breaking space, or look-alike letters from another alphabet. Compare `octet_length`, or view the bytes with `convert_to(value, 'UTF8')`, to find out. `normalize` and `trim` fix the common cases.

</details>

## Exercises

**1.** Find the longest book title, and its length in characters.

<details>
<summary>Show answer</summary>

```sql
SELECT title, length(title) AS characters
FROM books
ORDER BY length(title) DESC, title
LIMIT 1;
```

```text
            title            | characters
-----------------------------+------------
 Data Structures Illustrated |         27
(1 row)
```

</details>

**2.** Sort the words `item-9`, `item-10` and `Item-1` with the `"C"` collation. Predict the result first.

<details>
<summary>Show answer</summary>

```sql
SELECT word
FROM (VALUES ('item-9'), ('item-10'), ('Item-1')) AS t (word)
ORDER BY word COLLATE "C";
```

```text
  word
---------
 Item-1
 item-10
 item-9
(3 rows)
```

Capital letters have lower byte values, so `Item-1` is first. `item-10` comes before `item-9` because the character `1` sorts before `9`.

</details>

**3.** A form allows names of up to 50 characters, and a developer validates them with `octet_length(name) <= 50`. Who will complain?

<details>
<summary>Show answer</summary>

People whose names use characters that need more than one byte. In Hindi or Japanese, most characters take three bytes, so the real limit would be about 16 characters. Use `length(name)`.

</details>

## Summary

- Use `text`, and add a `CHECK` constraint when a limit has a real reason.
- `length` counts characters and `octet_length` counts bytes. In UTF-8 a character takes one to four.
- A collation decides what is equal and what comes first. `"C"` suits codes, and a language collation suits text for people.
- Comparisons are case-sensitive. Use `lower()` with a matching index, or a case-insensitive collation.
- After operating system upgrades, watch for collation version warnings and rebuild indexes.

---

Previous: [Numeric Types](01-numeric-types.md) | [Module 3 contents](README.md) | Next: [Dates, Times and Time Zones](03-dates-times-and-time-zones.md)
