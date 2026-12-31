# Pattern Matching and Regex

Previous: [Filtering with WHERE](02-filtering-with-where.md) | [Module 4 contents](README.md) | Next: [Sorting](04-sorting.md)

Often you know only part of the text you are looking for: a title that begins with "The", an email at a certain domain, a code in a certain format. `LIKE` handles the simple cases and is all you need most of the time. Regular expressions handle the rest. Both have consequences for speed, which this chapter introduces.

**You will learn to:**

- search with `LIKE` and `ILIKE`
- treat `%` and `_` in user input safely
- match, extract and replace with regular expressions
- predict which patterns can use an index

## LIKE

`LIKE` compares text with a pattern containing two wildcards:

| Wildcard | Matches |
|---|---|
| `%` | Any number of characters, including none |
| `_` | Exactly one character |

```sql
SELECT title
FROM books
WHERE title LIKE 'The %'
ORDER BY title;
```

```text
         title
-----------------------
 The Glass Orchard
 The Last Cartographer
 The Quiet Algorithm
 The Silent Harbour
(4 rows)
```

| Pattern | Finds text that |
|---|---|
| `'The%'` | begins with "The", such as "Theory" as well |
| `'%Systems'` | ends with "Systems" |
| `'%of%'` | contains "of" anywhere, even inside a word |
| `'_ %'` | has a single character, then a space |
| `'Systems'` | is exactly "Systems", since there is no wildcard |

The pattern must match the *whole* text. This is the opposite of regular expressions, and a frequent source of confusion.

### Ignoring letter case

`LIKE` is case-sensitive. PostgreSQL adds `ILIKE`, which is not:

```sql
SELECT count(*) FILTER (WHERE title LIKE '%quiet%') AS with_like,
       count(*) FILTER (WHERE title ILIKE '%quiet%') AS with_ilike
FROM books;
```

```text
 with_like | with_ilike
-----------+------------
         0 |          1
(1 row)
```

### NOT LIKE and NULL

`NOT LIKE` is subject to the usual rule: a `NULL` matches neither the pattern nor its opposite. Three reviews have no comment, and they are missing from both counts:

```sql
SELECT count(*) FILTER (WHERE comment LIKE '%.%') AS has_full_stop,
       count(*) FILTER (WHERE comment NOT LIKE '%.%') AS has_none,
       count(*) AS all_reviews
FROM reviews;
```

```text
 has_full_stop | has_none | all_reviews
---------------+----------+-------------
             9 |        0 |          12
(1 row)
```

### Searching for % and _ themselves

Put a backslash before a wildcard to match the character itself:

```sql
SELECT code,
       code LIKE 'A_1' AS wildcard,
       code LIKE 'A\_1' AS literal_underscore
FROM (VALUES ('A_1'), ('AB1')) AS t (code);
```

```text
 code | wildcard | literal_underscore
------+----------+--------------------
 A_1  | t        | t
 AB1  | t        | f
(2 rows)
```

This matters for search boxes. If a user types `50%`, the pattern `'%' || $1 || '%'` treats their percent sign as a wildcard. That is not a security hole when you use a parameter, but the results are wrong. Escape the input first:

```sql
SELECT note,
       note LIKE '%' || '50%' || '%' AS unescaped,
       note LIKE '%' || regexp_replace('50%', '([\\%_])', '\\\1', 'g') || '%' AS escaped
FROM (VALUES ('Save 50% today'), ('Room 502')) AS t (note);
```

```text
      note      | unescaped | escaped
----------------+-----------+---------
 Save 50% today | t         | t
 Room 502       | t         | f
(2 rows)
```

The `regexp_replace` call adds a backslash before each `\`, `%` and `_`. Most applications do this in their own code. If you only need "contains", `position('50%' IN note) > 0` avoids patterns altogether, and `starts_with(note, 'Save')` does the same for beginnings.

## Regular expressions

A **regular expression**, or regex, describes a pattern much more precisely. PostgreSQL has four operators:

| Operator | Meaning |
|---|---|
| `~` | Matches |
| `~*` | Matches, ignoring letter case |
| `!~` | Does not match |
| `!~*` | Does not match, ignoring letter case |

![The pattern ^[A-Z]{2}-\d{3,5}$ explained part by part, with one value that matches and three that do not.](images/regex-anatomy.svg)

*Figure 1. The parts of a pattern.*

The building blocks used most often:

| Element | Matches |
|---|---|
| `.` | Any one character |
| `[abc]`, `[a-z]`, `[^0-9]` | One of these, one in this range, one *not* in this range |
| `\d`, `\s`, `\w` | A digit, white space, a letter, digit or underscore |
| `*`, `+`, `?` | Zero or more, one or more, zero or one of what comes before |
| `{2}`, `{3,5}` | Exactly two, three to five |
| `^`, `$` | The start and the end of the text |
| `\m`, `\M` | The start and the end of a word |
| `(…)`, `a\|b` | A group, and alternatives |

A regex matches **anywhere** in the text unless you anchor it:

```sql
SELECT code,
       code ~ '\d{3}' AS contains_three_digits,
       code ~ '^\d{3}$' AS is_three_digits
FROM (VALUES ('123'), ('12345'), ('A-123')) AS t (code);
```

```text
 code  | contains_three_digits | is_three_digits
-------+-----------------------+-----------------
 123   | t                     | t
 12345 | t                     | f
 A-123 | t                     | f
(3 rows)
```

Forgetting `^` and `$` in a validation rule is the classic mistake. `'\d{3}'` accepts any text that has three digits somewhere in it.

### Whole words

`LIKE '%in%'` also finds "in" within longer words. Word boundaries fix that:

```sql
SELECT title
FROM books
WHERE title ~* '\min\M'
ORDER BY title;
```

```text
        title
---------------------
 A Winter in Kyoto
 Queries in Practice
(2 rows)
```

"Designing Small Systems" and "Mountains Without Maps" are rightly absent. They contain "in", but only inside a longer word.

> [!NOTE]
> Many languages write word boundaries as `\b`. In PostgreSQL, `\b` means a backspace character. Use `\m` and `\M`, or `\y` for either end.

### Extracting and replacing

| Function | Returns |
|---|---|
| `substring(text FROM pattern)` | The first match, or the first group in parentheses |
| `regexp_replace(text, pattern, new, flags)` | The text with matches replaced |
| `regexp_count(text, pattern)` | The number of matches |
| `regexp_split_to_array(text, pattern)` | The pieces between matches |
| `regexp_matches(text, pattern, 'g')` | One row per match |

```sql
SELECT email,
       substring(email FROM '@(.+)$') AS domain,
       regexp_replace(email, '^(.).*@', '\1***@') AS masked
FROM customers
WHERE customer_id <= 2
ORDER BY customer_id;
```

```text
         email          |   domain    |      masked
------------------------+-------------+------------------
 asha.rao@example.com   | example.com | a***@example.com
 ben.carter@example.com | example.com | b***@example.com
(2 rows)
```

`\1` in the replacement stands for whatever the first group matched. `regexp_replace` changes only the *first* match unless you add the flag `'g'` for "global":

```sql
SELECT regexp_replace('(020) 7946-0018', '\D', '') AS first_only,
       regexp_replace('(020) 7946-0018', '\D', '', 'g') AS digits_only;
```

```text
   first_only   | digits_only
----------------+-------------
 020) 7946-0018 | 02079460018
(1 row)
```

### Greedy matching

`*` and `+` match as much as they can. Add `?` to make them match as little as possible:

```sql
SELECT substring('<b>one</b><b>two</b>' FROM '<b>.*</b>') AS greedy,
       substring('<b>one</b><b>two</b>' FROM '<b>.*?</b>') AS as_little_as_possible;
```

```text
        greedy        | as_little_as_possible
----------------------+-----------------------
 <b>one</b><b>two</b> | <b>one</b>
(1 row)
```

## Which one should you use?

Start with the simplest tool that expresses the rule:

| Need | Use |
|---|---|
| An exact value | `=` |
| Begins with, ends with, contains | `LIKE` or `ILIKE` |
| A format, alternatives, whole words, extraction | Regular expression |
| Words in long text, with ranking and word forms | Full-text search ([Module 17](../17-json-and-text-search/04-full-text-search.md)) |
| Misspelled words | Trigram similarity ([Module 17](../17-json-and-text-search/05-fuzzy-search-with-trigrams.md)) |

You may also come across `SIMILAR TO`, a mixture of `LIKE` and regex from the SQL standard. It offers nothing that a regex does not, and is best avoided.

## Patterns and indexes

An index stores text in sorted order. Finding everything that *begins* with "The" is easy, as in a telephone directory. Finding everything that *ends* with "Systems" means reading every entry.

| Pattern | Ordinary B-tree index |
|---|---|
| `LIKE 'The%'` | Can help, with a condition explained below |
| `LIKE '%Systems'`, `LIKE '%of%'` | Cannot help |
| `~ '^The'` | Same as `LIKE 'The%'` |
| `ILIKE 'the%'` | Cannot help |

The condition is about sort order. With a language-aware collation such as `en_US`, which is a common default, the index order does not suit prefix searches. Create the index with a special option that sorts byte by byte:

```sql
BEGIN;
CREATE TEMP TABLE words AS
    SELECT 'word' || n AS word FROM generate_series(1, 50000) AS n;
CREATE INDEX words_plain ON words (word);
ANALYZE words;
EXPLAIN (COSTS OFF) SELECT * FROM words WHERE word LIKE 'word4999%';

CREATE INDEX words_pattern ON words (word text_pattern_ops);
EXPLAIN (COSTS OFF) SELECT * FROM words WHERE word LIKE 'word4999%';
ROLLBACK;
```

```text
BEGIN
SELECT 50000
CREATE INDEX
ANALYZE
              QUERY PLAN
---------------------------------------
 Seq Scan on words
   Filter: (word ~~ 'word4999%'::text)
(2 rows)

CREATE INDEX
                                  QUERY PLAN
------------------------------------------------------------------------------
 Index Only Scan using words_pattern on words
   Index Cond: ((word ~>=~ 'word4999'::text) AND (word ~<~ 'word499:'::text))
   Filter: (word ~~ 'word4999%'::text)
(3 rows)

ROLLBACK
```

The first plan reads the whole table (`Seq Scan`) although an index exists. The second uses the new index, turning the pattern into a range: from `word4999` up to, but not including, `word499:`, since the colon is the character that follows 9.

For patterns with a leading `%`, and for `ILIKE`, the `pg_trgm` extension provides an index that works on groups of three characters ([Module 17](../17-json-and-text-search/05-fuzzy-search-with-trigrams.md#like-with-a-leading-percent-sign)).

> [!WARNING]
> Do not run regular expressions supplied by users. PostgreSQL's documentation warns that a carefully written pattern can take an enormous amount of time and memory. Accept plain text, or set a `statement_timeout`.

## Differences in other databases

- **`ILIKE`** is not standard. Elsewhere, use `lower(title) LIKE lower(...)`. MySQL and SQL Server usually ignore case in `LIKE` already, and SQLite does so for the letters A to Z.
- **Regex:** MySQL and Oracle have `REGEXP_LIKE()`, and PostgreSQL has offered the same function since version 15. SQL Server added regex functions in 2025.
- **SQL Server's `LIKE`** also supports character sets such as `[a-f]`.

## Common mistakes

- **Using `=` with a wildcard.** `title = 'The%'` looks for that exact text.
- **Leaving a regex unanchored in a validation rule.**
- **Expecting a regex `.` to be a literal full stop.** Write `\.`.
- **Forgetting the `'g'` flag in `regexp_replace`.**
- **Building search on `LIKE '%term%'` over a large table without a trigram index.**

## Interview questions

<details>
<summary><strong>1. What is the difference between <code>%</code> and <code>_</code> in <code>LIKE</code>?</strong></summary>

`%` matches any sequence of characters, including an empty one. `_` matches exactly one character. To search for them literally, escape them with a backslash, or choose another escape character with `ESCAPE`.

</details>

<details>
<summary><strong>2. Why is <code>LIKE '%term%'</code> slow on a large table?</strong></summary>

A B-tree index is ordered from the first character. Without a known beginning, there is no place to start, so every row or index entry must be examined. A trigram index (`pg_trgm` with GIN or GiST) supports such searches, and full-text search is better for finding words.

</details>

<details>
<summary><strong>3. There is an index on <code>title</code>, but <code>LIKE 'The%'</code> does not use it. Why might that be?</strong></summary>

The index was probably built with a language-aware collation, whose order cannot be used for prefix searches. An index with `text_pattern_ops`, or with the `C` collation, solves it. Other possible reasons: the pattern matches so many rows that reading the table is cheaper, the table is tiny, or the query uses `ILIKE`.

</details>

<details>
<summary><strong>4. How does a regex match differ from <code>LIKE</code>?</strong></summary>

`LIKE` has two wildcards and must match the entire text. A regex is far more expressive, with classes, repetition, groups and alternatives, and matches anywhere in the text unless anchored with `^` and `$`. `LIKE` is easier to read, and usually faster for simple patterns.

</details>

## Exercises

**1.** Find books whose title contains a word of exactly five letters.

<details>
<summary>Show answer</summary>

```sql
SELECT title
FROM books
WHERE title ~ '\m\w{5}\M'
ORDER BY title;
```

```text
          title
-------------------------
 A Winter in Kyoto
 Bread and Salt
 Collected Folk Tales
 Designing Small Systems
 Rivers of Lagos
 The Glass Orchard
 The Quiet Algorithm
(7 rows)
```

Without `\m` and `\M`, the pattern would also match five letters inside a longer word. `LIKE '%_____%'` is no substitute, because `_` matches spaces as well, so it finds any title with at least five characters.

</details>

**2.** Mask each review comment so that only the first word is visible, followed by "...". Use reviews 1 and 2.

<details>
<summary>Show answer</summary>

```sql
SELECT comment, regexp_replace(comment, '^(\S+).*$', '\1...') AS masked
FROM reviews
WHERE review_id <= 2
ORDER BY review_id;
```

```text
        comment         |  masked
------------------------+----------
 Could not put it down. | Could...
 Clear examples.        | Clear...
(2 rows)
```

</details>

**3.** Write a condition that accepts prices typed as text, such as `12`, `12.5` or `12.50`, but not `12.`, `.5`, `12.505` or `1,250`. Test it on all of them.

<details>
<summary>Show answer</summary>

```sql
SELECT input, input ~ '^\d+(\.\d{1,2})?$' AS valid
FROM (VALUES ('12'), ('12.5'), ('12.50'), ('12.'), ('.5'), ('12.505'), ('1,250')) AS t (input);
```

```text
 input  | valid
--------+-------
 12     | t
 12.5   | t
 12.50  | t
 12.    | f
 .5     | f
 12.505 | f
 1,250  | f
(7 rows)
```

The group `(\.\d{1,2})?` makes the point and decimals optional, but only together.

</details>

**4.** Why does `WHERE title LIKE 'the%'` return nothing, and what are two ways to correct it? Which suits a large table better?

<details>
<summary>Show answer</summary>

`LIKE` is case-sensitive and the titles begin with "The". Use `title ILIKE 'the%'` or `lower(title) LIKE 'the%'`. The second is better for a large table, because an index on `lower(title) text_pattern_ops` can support it. An ordinary index cannot support `ILIKE`.

</details>

## Summary

- `LIKE` uses `%` and `_` and must match the whole text. `ILIKE` ignores letter case.
- Escape wildcards in user input.
- A regex matches anywhere unless you anchor it with `^` and `$`.
- `substring` extracts and `regexp_replace` replaces, with `'g'` for every match.
- Patterns with a fixed beginning can use a suitable index. Patterns with a leading `%` need a trigram index.

---

Previous: [Filtering with WHERE](02-filtering-with-where.md) | [Module 4 contents](README.md) | Next: [Sorting](04-sorting.md)
