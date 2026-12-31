# Full-Text Search

Previous: [Modelling and Indexing JSONB](03-modelling-and-indexing-jsonb.md) | [Module 17 contents](README.md) | Next: [Fuzzy Search with Trigrams](05-fuzzy-search-with-trigrams.md)

A visitor types "running shoes" into the search field. They also want to find "a shoe for every run", and they want the best match at the top. `LIKE '%running shoes%'` can do neither. **Full-text search** understands words, their forms and their importance. It is built into PostgreSQL, and for many applications it makes a separate search engine unnecessary.

**You will learn to:**

- explain how text becomes searchable lexemes
- turn user input into a search query safely
- sort results by relevance, and highlight the matches
- make the search fast with a generated column and a GIN index
- recognise when PostgreSQL is no longer enough

## Why not LIKE?

| | `LIKE '%word%'` | Full-text search |
|---|---|---|
| Word forms (*house*, *houses*) | No | Yes |
| Word boundaries | "art" finds "party" | Only whole words |
| Several words in any order | One condition per word | Yes |
| Sorting by relevance | No | Yes |
| Index | Only with [trigrams](05-fuzzy-search-with-trigrams.md) | GIN |
| Parts of words, typing mistakes | Parts: yes | No |

## From text to lexemes

![A text is split into words, stop words are removed, and endings are cut off.](images/text-to-tsvector.svg)

*Figure 1. The text and the search query go through the same steps.*

`to_tsvector` turns a text into a `tsvector`: a sorted list of **lexemes** with their positions. `to_tsquery` does the same with the search words. The operator `@@` checks whether they match:

```sql
SELECT to_tsvector('english', 'The keepers were running the houses') AS vector;
SELECT to_tsvector('english', 'The keepers were running the houses') @@ to_tsquery('english', 'house & runs') AS found;
SELECT to_tsvector('simple', 'The keepers were running the houses') AS simple;
```

```text
           vector
-----------------------------
 'hous':6 'keeper':2 'run':4
(1 row)

 found
-------
 t
(1 row)

                        simple
-------------------------------------------------------
 'houses':6 'keepers':2 'running':4 'the':1,5 'were':3
(1 row)
```

The first argument is the **configuration**. It determines how words are reduced (*stemming*), and which are ignored as *stop words*. `english` is one of about 30. `simple` only converts to lower case, and is suitable for names and product codes.

> [!IMPORTANT]
> Always state the configuration. Without it, the setting `default_text_search_config` applies, which can differ from server to server. If text and query are processed with different configurations, matches are missing without any error.

Stemming works with rules, and not with knowledge of the language. `houses` becomes `hous`, which is not a word, but is the same for *house* and *houses*. It does not find irregular forms or synonyms:

```sql
SELECT to_tsvector('english', 'mice') @@ to_tsquery('english', 'mouse') AS irregular,
       to_tsvector('english', 'car') @@ to_tsquery('english', 'automobile') AS synonym,
       to_tsvector('english', 'universe') @@ to_tsquery('english', 'university') AS too_much;
```

```text
 irregular | synonym | too_much
-----------+---------+----------
 f         | f       | t
(1 row)
```

The last case shows the opposite: two different words are reduced to the same lexeme.

## Search queries

`to_tsquery` has its own syntax: `&` (and), `|` (or), `!` (not), `<->` (directly followed by), and `:*` for beginnings of words. Users cannot be expected to type this, and a mistake in it is an error. There are friendlier functions:

| Function | Input | Meaning |
|---|---|---|
| `websearch_to_tsquery` | `"slow start" ending -maps` | As in search engines: quotes, `or`, minus. Never raises an error |
| `plainto_tsquery` | `clear examples` | All words |
| `phraseto_tsquery` | `slow start` | The words in this order, directly one after the other |
| `to_tsquery` | `diagr:* & !map` | Full control, for programs |

```sql
SELECT websearch_to_tsquery('english', '"slow start" ending -maps') AS web;
SELECT plainto_tsquery('english', 'clear & examples!') AS plain;
SELECT websearch_to_tsquery('english', 'the') AS only_stop_words;
SELECT to_tsquery('english', 'clear examples');
```

```text
                 web
-------------------------------------
 'slow' <-> 'start' & 'end' & !'map'
(1 row)

       plain
--------------------
 'clear' & 'exampl'
(1 row)

NOTICE:  text-search query contains only stop words or doesn't contain lexemes, ignored
 only_stop_words
-----------------

(1 row)

ERROR:  syntax error in tsquery: "clear examples"
```

For a search field, use `websearch_to_tsquery`. A search for stop words only gives an empty query, which finds nothing.

On the reviews of the bookstore:

```sql
SELECT b.title, r.comment
FROM reviews AS r
JOIN books AS b ON b.book_id = r.book_id
WHERE to_tsvector('english', r.comment) @@ websearch_to_tsquery('english', 'example or diagram')
ORDER BY r.review_id;
```

```text
            title            |     comment
-----------------------------+-----------------
 Queries in Practice         | Clear examples.
 Data Structures Illustrated | Good diagrams.
(2 rows)
```

"example" found "examples", and "diagram" found "diagrams".

## Ranking and highlighting

A title is more important than the text. With `setweight`, you give the parts a weight from `A` to `D`, and `ts_rank` takes it into account:

```sql
WITH articles (id, title, body) AS (
    VALUES (1, 'Indexes in PostgreSQL', 'How a database finds rows quickly.'),
           (2, 'Gardening in winter', 'An index of plants. The index helps to find a plant.'),
           (3, 'Baking bread', 'Flour, water and salt.')
),
documents AS (
    SELECT id, title, body,
           setweight(to_tsvector('english', title), 'A') ||
           setweight(to_tsvector('english', body), 'C') AS search
    FROM articles
)
SELECT id, title,
       round(ts_rank(search, query)::numeric, 3) AS rank,
       ts_headline('english', body, query, 'StartSel=[, StopSel=]') AS excerpt
FROM documents, websearch_to_tsquery('english', 'index') AS query
WHERE search @@ query
ORDER BY rank DESC, id;
```

```text
 id |         title         | rank  |                         excerpt
----+-----------------------+-------+----------------------------------------------------------
  1 | Indexes in PostgreSQL | 0.608 | How a database finds rows quickly.
  2 | Gardening in winter   | 0.152 | An [index] of plants. The [index] helps to find a plant.
(2 rows)
```

Article 1 comes first, because the word is in its title, although article 2 contains it twice.

- `ts_rank` counts how often the words occur, and with which weight. `ts_rank_cd` also considers how close together they are. The numbers have no meaning on their own, only their order counts.
- Often you want to include other factors, such as date or popularity: `ORDER BY ts_rank(...) * ln(2 + sales)`.
- `ts_headline` works with the original text and is slow. Use it only for the 10 or 20 results that are displayed.

> [!WARNING]
> `ts_headline` does not make its output safe for HTML. If the text comes from users, escape it before you display it.

## Making it fast

Calculating `to_tsvector` for each search is expensive. Store the result in a [generated column](../11-tables-and-constraints/06-identity-sequences-and-generated-columns.md#generated-columns), and index it:

```sql
BEGIN;
CREATE TEMP TABLE articles (
    article_id int GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    title text NOT NULL,
    body  text NOT NULL,
    search tsvector GENERATED ALWAYS AS (
        setweight(to_tsvector('english', title), 'A') ||
        setweight(to_tsvector('english', body), 'B')
    ) STORED
);
INSERT INTO articles (title, body)
SELECT 'Article ' || n, CASE WHEN n % 1000 = 0 THEN 'About lighthouses' ELSE 'About something else, part ' || n END
FROM generate_series(1, 20000) AS n;
CREATE INDEX articles_search_idx ON articles USING gin (search);
ANALYZE articles;

EXPLAIN (COSTS OFF)
SELECT title FROM articles WHERE search @@ websearch_to_tsquery('english', 'lighthouse');
SELECT count(*) FROM articles WHERE search @@ websearch_to_tsquery('english', 'lighthouse');
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 20000
CREATE INDEX
ANALYZE
                        QUERY PLAN
----------------------------------------------------------
 Bitmap Heap Scan on articles
   Recheck Cond: (search @@ '''lighthous'''::tsquery)
   ->  Bitmap Index Scan on articles_search_idx
         Index Cond: (search @@ '''lighthous'''::tsquery)
(4 rows)

 count
-------
    20
(1 row)

ROLLBACK
```

In a generated column, the configuration *must* be stated, because the expression has to be immutable.

I measured the search for a rare word in 100,000 texts of 30 words each:

| Variant | Time |
|---|---|
| `ILIKE '%lighthouse%'` | 195 ms |
| `to_tsvector(...)` calculated during the search | 2,214 ms |
| Stored `tsvector`, without an index | 17 ms |
| Stored `tsvector`, with a GIN index | 0.1 ms |

The table had 54 MB including the stored column, and the index 8 MB. It took 0.5 s to create.

The GIN index finds the matching rows, but does not know their rank. For a very common word, PostgreSQL has to calculate the rank for all matches, and sort them. In the test, a word found in 78% of the texts took 20 ms. With several million texts, this can become noticeable. Restrict such searches by other conditions, such as category or period.

#

There is also a way without an extra column: a GIN index directly on the expression `to_tsvector('english', body)`. The table remains smaller, but `ts_rank` has to process the text again for every match.

## Text from several tables

A generated column can only use its own row. If the search should cover the title, the authors and the category, you need a [materialised view](../15-views/03-materialised-views.md) or a column maintained by a [trigger](../16-functions-procedures-and-triggers/04-triggers.md):

```sql
WITH documents AS (
    SELECT b.book_id, b.title,
           setweight(to_tsvector('english', b.title), 'A') ||
           setweight(to_tsvector('simple', coalesce(string_agg(DISTINCT a.name, ' '), '')), 'B') ||
           setweight(to_tsvector('english', coalesce(string_agg(DISTINCT r.comment, ' '), '')), 'C') AS search
    FROM books AS b
    LEFT JOIN book_authors AS ba ON ba.book_id = b.book_id
    LEFT JOIN authors AS a ON a.author_id = ba.author_id
    LEFT JOIN reviews AS r ON r.book_id = b.book_id
    GROUP BY b.book_id
)
SELECT title, round(ts_rank(search, query)::numeric, 3) AS rank
FROM documents, to_tsquery('english', 'recipe | system | practice') AS query
WHERE search @@ query
ORDER BY rank DESC, title;
```

```text
          title          | rank
-------------------------+-------
 Designing Small Systems | 0.203
 Queries in Practice     | 0.203
 Bread and Salt          | 0.041
(3 rows)
```

Two books were found through their title, and one through a review.

The names of the authors are processed with `simple`, so that they are not cut off. A search that should also find names must therefore combine both configurations: `websearch_to_tsquery('english', $1) || websearch_to_tsquery('simple', $1)`. With `english` alone, "Thomas" becomes `thoma`, and Thomas Reed is not found.

## Several languages and accents

If each text has its own language, store the configuration in a column of type `regconfig`: `to_tsvector(language, body)`. The query must then use the same language.

"cafe" does not find "café". For this, there is the extension `unaccent`, which can be built into a configuration of your own:

```sql
BEGIN;
CREATE EXTENSION unaccent;
CREATE TEXT SEARCH CONFIGURATION english_plain (COPY = english);
ALTER TEXT SEARCH CONFIGURATION english_plain
    ALTER MAPPING FOR hword, hword_part, word WITH unaccent, english_stem;
SELECT to_tsvector('english', 'Cafés in Zürich') @@ to_tsquery('english', 'cafe') AS without,
       to_tsvector('english_plain', 'Cafés in Zürich') @@ to_tsquery('english_plain', 'cafe & zurich') AS with_unaccent;
ROLLBACK;
```

```text
BEGIN
CREATE EXTENSION
CREATE TEXT SEARCH CONFIGURATION
ALTER TEXT SEARCH CONFIGURATION
 without | with_unaccent
---------+---------------
 f       | t
(1 row)

ROLLBACK
```

A configuration of your own also lets you add synonyms and thesauri. For languages without spaces between words, such as Japanese and Chinese, the built-in search is not suitable without extensions.

## Search as you type

While someone is typing "ligh", no complete word exists yet. `:*` searches for beginnings:

```sql
SELECT to_tsvector('english', 'The lighthouse keepers') @@ to_tsquery('english', 'ligh:*') AS prefix,
       to_tsvector('english', 'The lighthouse keepers') @@ to_tsquery('english', 'house:*') AS middle;
```

```text
 prefix | middle
--------+--------
 t      | f
(1 row)
```

The middle of a word is not found. For this, and for typing mistakes, you need [trigrams](05-fuzzy-search-with-trigrams.md).

## Is PostgreSQL enough?

| PostgreSQL is enough | A search engine such as Elasticsearch or OpenSearch is worthwhile |
|---|---|
| Search within an application, up to some millions of texts | Search is the core of the product |
| Filters by columns and rights in the same query | Many facets (numbers of matches per category, brand and so on), over very large amounts |
| Results must be current immediately | A delay of seconds is acceptable |
| Simple ranking | Sophisticated ranking (BM25), tuning, many languages |

The advantage of PostgreSQL is often underestimated: there is no second system to operate, to keep in step and to secure. Begin with it. Extensions such as `pg_search` (ParadeDB) add ranking with BM25, a formula that also considers how rare a word is in all the texts. For searches by *meaning*, `pgvector` compares embeddings from language models ([Module 26](../26-scaling-and-ecosystem/04-extensions.md#searching-by-meaning-with-pgvector)). It can be combined with full-text search.

## Differences in other databases

- **MySQL** has `FULLTEXT` indexes with `MATCH ... AGAINST`, without stemming.
- **SQL Server** has a full-text service with `CONTAINS` and `FREETEXT`.
- **SQLite** has the module FTS5, with BM25.
- **Oracle** has Oracle Text.

## Common mistakes

- **`to_tsquery` with raw user input**, which leads to errors.
- **Different configurations** for text and query, or none at all.
- **Calculating `to_tsvector` at every search.**
- **`ts_headline` for all matches**, and not only for the page displayed.
- **Stemming names and codes** with `english`. Use `simple`.
- **Expecting tolerance of typing mistakes.**

## Interview questions

<details>
<summary><strong>1. How does full-text search in PostgreSQL work?</strong></summary>

A text is split into words, reduced to lexemes, and stored without stop words as a `tsvector` with positions. The search input becomes a `tsquery` in the same way. `@@` compares the two, and a GIN index lists the rows for each lexeme. `ts_rank` sorts by frequency and weight.

</details>

<details>
<summary><strong>2. Why is <code>LIKE '%word%'</code> not a good search?</strong></summary>

It reads the whole table without a trigram index, does not know word forms or word boundaries, and cannot sort by relevance. It is suitable for finding a part of a code, but not for searching in texts.

</details>

<details>
<summary><strong>3. How do you make a search across title and text fast, and weight the title more heavily?</strong></summary>

With a stored generated column that joins `setweight(to_tsvector('english', title), 'A')` and `setweight(to_tsvector('english', body), 'B')`, and a GIN index on it. The query uses `websearch_to_tsquery` with the same configuration, and sorts by `ts_rank`.

</details>

<details>
<summary><strong>4. When would you use a separate search engine?</strong></summary>

If search is the core of the product and needs sophisticated ranking, facets over large amounts of data, suggestions or many languages. In return, there is a second system that has to be operated and kept in step. For the search in an ordinary application, PostgreSQL is usually enough.

</details>

## Exercises

**1.** Find all reviews that contain a form of "read" or the phrase "strong ending".

<details>
<summary>Show answer</summary>

```sql
SELECT review_id, comment
FROM reviews
WHERE to_tsvector('english', comment) @@ websearch_to_tsquery('english', 'reading or "strong ending"')
ORDER BY review_id;
```

```text
 review_id |              comment
-----------+------------------------------------
         6 | The best introduction I have read.
         8 | Slow start, strong ending.
(2 rows)
```

"reading" and "read" have the same lexeme.

</details>

**2.** Reviews without a comment have `NULL`. What does `to_tsvector('english', title || ' ' || comment)` return for them, and how do you solve this?

<details>
<summary>Show answer</summary>

```sql
SELECT to_tsvector('english', 'Rivers of Lagos' || ' ' || NULL) IS NULL AS lost,
       to_tsvector('english', 'Rivers of Lagos' || ' ' || coalesce(NULL, '')) AS kept;
```

```text
 lost |        kept
------+--------------------
 t    | 'lago':3 'river':1
(1 row)
```

`NULL` makes the whole expression `NULL`, and the row can never be found. Use `coalesce` for every optional part, or `concat_ws`, which is not immutable and therefore not allowed in a generated column.

</details>

**3.** Show which part of the configuration treats the word "Running", with `ts_debug`.

<details>
<summary>Show answer</summary>

```sql
SELECT alias, token, dictionary, lexemes FROM ts_debug('english', 'Running the shop24') WHERE alias <> 'blank';
```

```text
   alias   |  token  |  dictionary  | lexemes
-----------+---------+--------------+----------
 asciiword | Running | english_stem | {run}
 asciiword | the     | english_stem | {}
 numword   | shop24  | simple       | {shop24}
(3 rows)
```

`the` has an empty list, as it is a stop word. `shop24` is recognised as a mixture of letters and digits, and is treated by the dictionary `simple`. This function is the first thing to use if a search does not find what you expect.

</details>

## Summary

- Full-text search compares lexemes, and so finds other forms of a word.
- Use `websearch_to_tsquery` for user input, and always state the configuration.
- Store the `tsvector` in a generated column with a GIN index.
- `setweight` and `ts_rank` sort by relevance, and `ts_headline` shows the matches.
- It does not find parts of words or typing mistakes. That is what trigrams are for.

---

Previous: [Modelling and Indexing JSONB](03-modelling-and-indexing-jsonb.md) | [Module 17 contents](README.md) | Next: [Fuzzy Search with Trigrams](05-fuzzy-search-with-trigrams.md)
