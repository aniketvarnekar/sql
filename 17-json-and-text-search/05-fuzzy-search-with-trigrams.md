# Fuzzy Search with Trigrams

Previous: [Full-Text Search](04-full-text-search.md) | [Module 17 contents](README.md) | Next: [Pages and Tuples](../18-storage-internals/01-pages-and-tuples.md)

People mistype. They search for "Katharine Jonson" and mean "Katherine Johnson". For an ordinary comparison, these are simply two different texts. The extension `pg_trgm` measures how **similar** two texts are. The same technique solves a second old problem: it makes `LIKE '%part%'` fast.

**You will learn to:**

- explain what trigrams are, and how similarity is calculated
- find names and titles despite typing mistakes
- speed up `LIKE` and `ILIKE` with a leading `%`
- choose between GIN and GiST
- combine trigrams with full-text search

## Trigrams

A trigram is a group of three characters. The more of them two texts have in common, the more similar they are:

![Katherine and Katharine share 7 of 13 trigrams.](images/trigrams.svg)

*Figure 1. Similarity is the share of common trigrams.*

`pg_trgm` comes with PostgreSQL, but has to be activated once per database:

```sql
BEGIN;
CREATE EXTENSION pg_trgm;
SELECT show_trgm('Kat');
SELECT similarity('Katherine', 'Katharine') AS typo,
       similarity('Katherine', 'KATHERINE') AS upper_case,
       similarity('Johnson, Katherine', 'Katherine Johnson') AS word_order,
       similarity('Katherine', 'Ben') AS different;
ROLLBACK;
```

```text
BEGIN
CREATE EXTENSION
        show_trgm
-------------------------
 {"  k"," ka","at ",kat}
(1 row)

    typo    | upper_case | word_order | different
------------+------------+------------+-----------
 0.53846157 |          1 |          1 |         0
(1 row)

ROLLBACK
```

The result is between 0 and 1. Upper and lower case, punctuation and the order of the words play no part.

> [!NOTE]
> The examples in this chapter create the extension and roll it back, so that the course database does not change. In your own project, `CREATE EXTENSION pg_trgm` belongs in a [migration](../14-schema-migrations/01-versioned-migrations.md).

## Finding similar texts

| Operator | Function | Meaning |
|---|---|---|
| `a % b` | `similarity(a, b)` | Whole texts are similar (from 0.3 by default) |
| `a <% b` | `word_similarity(a, b)` | `a` is similar to a *part* of `b` (from 0.6) |
| `a <-> b` | `1 - similarity(a, b)` | Distance, for sorting |

```sql
BEGIN;
CREATE EXTENSION pg_trgm;
SELECT title, round(similarity(title, 'quereis in practise')::numeric, 2) AS similarity
FROM books
WHERE title % 'quereis in practise'
ORDER BY title <-> 'quereis in practise';

SELECT title,
       round(similarity('cartografer', title)::numeric, 2) AS whole,
       round(word_similarity('cartografer', title)::numeric, 2) AS part
FROM books
WHERE 'cartografer' <% title;
ROLLBACK;
```

```text
BEGIN
CREATE EXTENSION
        title        | similarity
---------------------+------------
 Queries in Practice |       0.48
(1 row)

         title         | whole | part
-----------------------+-------+------
 The Last Cartographer |  0.36 | 0.67
(1 row)

ROLLBACK
```

In the second query, one word is compared with a whole title. `similarity` is low, because the rest of the title does not match. `word_similarity` looks for the best matching section, and is therefore better for a search field over longer texts.

You can change the threshold with `SET pg_trgm.similarity_threshold = 0.4`. Try it out with your own data. A low value finds more, including nonsense. For short words it has to be lower, since one mistake changes a large part of their trigrams:

```sql
BEGIN;
CREATE EXTENSION pg_trgm;
SELECT round(similarity('Ben', 'Bon')::numeric, 2) AS three_letters,
       round(similarity('Benjamin', 'Bonjamin')::numeric, 2) AS eight_letters,
       round(similarity('Benjamin Carter', 'Bonjamin Carter')::numeric, 2) AS two_words,
       round(similarity('house', 'huose')::numeric, 2) AS swapped;
ROLLBACK;
```

```text
BEGIN
CREATE EXTENSION
 three_letters | eight_letters | two_words | swapped
---------------+---------------+-----------+---------
          0.14 |          0.50 |      0.68 |    0.20
(1 row)

ROLLBACK
```

One wrong letter in each of the first three, and very different values. Two swapped letters in a short word are nearly as bad as a wrong letter in a very short one: "huose" shares only two of ten trigrams with "house", and stays far below the threshold. For such cases, sort candidates by distance, or use `levenshtein` ([below](#other-methods)).

## LIKE with a leading percent sign

An ordinary index is sorted from the beginning of the text, and does not help with `LIKE '%son%'` ([Module 4](../04-query-fundamentals/03-pattern-matching-and-regex.md)). A trigram index does. It looks up the rows that contain all trigrams of the search term, and then checks them:

```sql
BEGIN;
CREATE EXTENSION pg_trgm;
CREATE TEMP TABLE people AS
SELECT n AS person_id, md5(n::text) || CASE WHEN n % 5000 = 0 THEN ' Johnson' ELSE '' END AS name
FROM generate_series(1, 20000) AS n;
CREATE INDEX people_name_trgm_idx ON people USING gin (name gin_trgm_ops);
ANALYZE people;

EXPLAIN (COSTS OFF) SELECT person_id FROM people WHERE name ILIKE '%johnso%';
SELECT count(*) FROM people WHERE name ILIKE '%johnso%';
EXPLAIN (COSTS OFF) SELECT person_id FROM people WHERE name ILIKE '%jo%';
ROLLBACK;
```

```text
BEGIN
CREATE EXTENSION
SELECT 20000
CREATE INDEX
ANALYZE
                   QUERY PLAN
-------------------------------------------------
 Bitmap Heap Scan on people
   Recheck Cond: (name ~~* '%johnso%'::text)
   ->  Bitmap Index Scan on people_name_trgm_idx
         Index Cond: (name ~~* '%johnso%'::text)
(4 rows)

 count
-------
     4
(1 row)

            QUERY PLAN
-----------------------------------
 Seq Scan on people
   Filter: (name ~~* '%jo%'::text)
(2 rows)

ROLLBACK
```

It works for `LIKE`, `ILIKE` and regular expressions (`~`, `~*`). The second plan shows the limit. `%jo%` contains only two characters, and so no complete trigram. The index cannot help. In a search field, start searching from the third character.

## GIN or GiST?

Both index types support trigrams. I compared them on 500,000 names:

| | No index | GIN | GiST |
|---|---|---|---|
| `name % 'Katharine Jonson'` | 1,507 ms | 6 ms | 89 ms |
| `name ILIKE '%johnso%'` | 259 ms | 0.2 ms | 21 ms |
| The nearest: `ORDER BY name <-> '...' LIMIT 1` | | 1,518 ms (not used) | 120 ms |
| Size | | 17 MB | 46 MB |
| Time to create | | 1.5 s | 6.9 s |

- **GIN** is the normal choice. It is faster for all searches with a condition.
- **GiST** is the only one that can return the *nearest* texts directly in the right order. Use it if there should always be suggestions, however dissimilar they are.

Often you can avoid GiST. First restrict with `%`, and sort the few matches:

```text
SELECT name FROM people
WHERE name % $1
ORDER BY name <-> $1
LIMIT 5;
```

## Combining with full-text search

The two methods complement each other:

| Input | Full-text search | Trigrams |
|---|---|---|
| "house" for "houses" | Finds it | Finds it, if similar enough |
| "maesure" for "measure" | No | Finds it |
| "ighthou" for "lighthouse" | No | Finds it (`LIKE`) |
| Several words in a long text | Very good | Poor |
| Relevance | Yes | Only similarity |

```mermaid
flowchart TD
    A["Search input"] --> B["Full-text search"]
    B --> C{"Results?"}
    C -->|yes| D["Show them, sorted by rank"]
    C -->|no| E["Look for similar words<br/>with trigrams"]
    E --> F["Did you mean ...?"]
```

For the suggestion, you need a list of all words that occur. `ts_stat` provides it:

```sql
BEGIN;
CREATE EXTENSION pg_trgm;
CREATE TEMP TABLE words AS
SELECT word, ndoc FROM ts_stat($$ SELECT to_tsvector('simple', title) FROM books $$);

SELECT word, round(similarity(word, 'cartografer')::numeric, 2) AS similarity
FROM words
WHERE word % 'cartografer'
ORDER BY word <-> 'cartografer'
LIMIT 3;
ROLLBACK;
```

```text
BEGIN
CREATE EXTENSION
SELECT 33
     word     | similarity
--------------+------------
 cartographer |       0.56
(1 row)

ROLLBACK
```

In a real application, this would be a [materialised view](../15-views/03-materialised-views.md) with a trigram index. The list uses `simple`, so that it contains real words, and not cut-off lexemes.

## Finding possible duplicates

[Module 10](../10-query-patterns/02-finding-and-removing-duplicates.md) found exact duplicates by grouping. Similar ones need a comparison of each row with the others:

```sql
BEGIN;
CREATE EXTENSION pg_trgm;
CREATE TEMP TABLE contacts (contact_id int, name text, city text);
INSERT INTO contacts VALUES
    (1, 'Jon Smith', 'London'), (2, 'John Smith', 'London'), (3, 'Joan Smithers', 'London'),
    (4, 'Katherine Johnson', 'Paris'), (5, 'Katharine Jonson', 'Paris'), (6, 'John Smith', 'Tokyo');

SELECT a.contact_id AS id_1, b.contact_id AS id_2, a.name AS name_1, b.name AS name_2,
       round(similarity(a.name, b.name)::numeric, 2) AS similarity
FROM contacts AS a
JOIN contacts AS b ON b.contact_id > a.contact_id
                  AND b.city = a.city
                  AND b.name % a.name
ORDER BY similarity DESC;
ROLLBACK;
```

```text
BEGIN
CREATE EXTENSION
CREATE TABLE
INSERT 0 6
 id_1 | id_2 |      name_1       |      name_2      | similarity
------+------+-------------------+------------------+------------
    1 |    2 | Jon Smith         | John Smith       |       0.62
    4 |    5 | Katherine Johnson | Katharine Jonson |       0.52
    1 |    3 | Jon Smith         | Joan Smithers    |       0.41
    2 |    3 | John Smith        | Joan Smithers    |       0.39
(4 rows)

ROLLBACK
```

The additional condition on the city reduces the number of comparisons, and avoids false matches. In the result, real duplicates and different people stand next to each other. So the list is a suggestion for a person to check, and never a basis for automatic deletion.

## Other methods

The extension `fuzzystrmatch` offers further measures, and `unaccent` removes accents:

```sql
BEGIN;
CREATE EXTENSION fuzzystrmatch;
CREATE EXTENSION unaccent;
SELECT levenshtein('Katherine', 'Katharine') AS changes,
       soundex('Meyer') = soundex('Maier') AS sounds_alike,
       daitch_mokotoff('Meyer') && daitch_mokotoff('Maier') AS sounds_alike_2,
       unaccent('Zürich, São Paulo') AS plain;
ROLLBACK;
```

```text
BEGIN
CREATE EXTENSION
CREATE EXTENSION
 changes | sounds_alike | sounds_alike_2 |       plain
---------+--------------+----------------+-------------------
       1 | t            | t              | Zurich, Sao Paulo
(1 row)

ROLLBACK
```

| Method | Measures | Suitable for |
|---|---|---|
| Trigrams | Common groups of characters | Search with an index. General purpose |
| Levenshtein | Number of changed letters | Fine assessment of a few candidates. No index |
| Soundex, Daitch-Mokotoff | Pronunciation | Surnames, in the languages they were made for |

A common combination: find 50 candidates with trigrams and an index, and then sort them with `levenshtein`.

## Differences in other databases

- **MySQL** has an n-gram parser for `FULLTEXT` indexes, intended mainly for Chinese, Japanese and Korean, and `SOUNDEX`.
- **SQL Server** has `SOUNDEX` and `DIFFERENCE`. Newer versions add functions for edit distance.
- **Oracle** has the package `UTL_MATCH`.
- **SQLite** has a trigram tokenizer for FTS5.
- **Elasticsearch** supports fuzzy queries by edit distance.

## Common mistakes

- **`WHERE similarity(name, $1) > 0.3`.** This does not use the index. Write `name % $1`.
- **Searching from the first character typed.** Under three characters, the index does not help.
- **The default threshold for all data.**
- **`similarity` for one word in a long text**, in place of `word_similarity`.
- **Merging duplicates automatically.**
- **A trigram index on long texts** where full-text search would be the right tool.

## Interview questions

<details>
<summary><strong>1. How can you make <code>LIKE '%abc%'</code> fast?</strong></summary>

With a GIN index with `gin_trgm_ops` from the extension `pg_trgm`. It finds the rows that contain the trigrams of the pattern, and these are then checked. The pattern must contain at least three consecutive characters. A B-tree index helps only for patterns without a leading `%`.

</details>

<details>
<summary><strong>2. How does similarity search with trigrams work?</strong></summary>

Both texts are divided into groups of three characters. The similarity is the number of common groups divided by the number of all different groups. The operator `%` compares this with a threshold, and can use an index.

</details>

<details>
<summary><strong>3. Why is <code>name % 'x'</code> faster than <code>similarity(name, 'x') > 0.3</code>?</strong></summary>

Index support is tied to operators, and not to functions. The operator can be looked up in the trigram index, whereas the function has to be calculated for each row. The results are practically the same, if the threshold is the same.

</details>

<details>
<summary><strong>4. When do you use full-text search, and when trigrams?</strong></summary>

Full-text search for words in longer texts, with word forms and relevance. Trigrams for short texts such as names, titles and codes, for parts of words and typing mistakes. Search fields often combine the two, for example with a suggestion if there are no results.

</details>

## Exercises

**1.** Find the three authors whose names are most similar to "Tomas Read".

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE EXTENSION pg_trgm;
SELECT name, round(similarity(name, 'Tomas Read')::numeric, 2) AS similarity
FROM authors
ORDER BY name <-> 'Tomas Read', name
LIMIT 3;
ROLLBACK;
```

```text
BEGIN
CREATE EXTENSION
     name     | similarity
--------------+------------
 Thomas Reed  |       0.35
 Lucia Romano |       0.09
 Ruth Adler   |       0.05
(3 rows)

ROLLBACK
```

Only the first is really similar. Without a `WHERE name % ...`, the nearest are always returned, however far away they are.

</details>

**2.** A search field searches customers by `email ILIKE '%' || $1 || '%'`. The table has 5 million rows. What do you suggest?

<details>
<summary>Show answer</summary>

`CREATE INDEX CONCURRENTLY ... USING gin (email gin_trgm_ops)`, and a search from three characters. Special characters `%` and `_` in the input must be escaped. If people search only by the beginning, a B-tree on `lower(email) text_pattern_ops` is smaller, with the condition `lower(email) LIKE lower($1) || '%'`.

</details>

**3.** Compare `similarity` and `word_similarity` for the search word "harbour" in the title "The Silent Harbour". Explain the difference.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE EXTENSION pg_trgm;
SELECT round(similarity('harbour', 'The Silent Harbour')::numeric, 2) AS whole,
       word_similarity('harbour', 'The Silent Harbour') AS part;
ROLLBACK;
```

```text
BEGIN
CREATE EXTENSION
 whole | part
-------+------
  0.42 |    1
(1 row)

ROLLBACK
```

`similarity` divides by the trigrams of both texts together, so the other two words of the title reduce the value. `word_similarity` finds a section that matches completely.

</details>

## Summary

- Trigrams measure similarity by common groups of three characters.
- `%` and `<->` find similar texts, and `<%` similar words in longer texts.
- A GIN index with `gin_trgm_ops` also speeds up `LIKE '%part%'`, from three characters.
- GiST is only needed for the nearest texts in sorted order.
- Similarity gives suggestions, and not proof.

---

Previous: [Full-Text Search](04-full-text-search.md) | [Module 17 contents](README.md) | Next: [Pages and Tuples](../18-storage-internals/01-pages-and-tuples.md)
