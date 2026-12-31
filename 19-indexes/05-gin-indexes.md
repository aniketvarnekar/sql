# GIN Indexes

Previous: [Partial and Expression Indexes](04-partial-and-expression-indexes.md) | [Module 19 contents](README.md) | Next: [GiST and SP-GiST Indexes](06-gist-and-sp-gist-indexes.md)

A B-tree treats each value as a whole. But an array has several elements, a document has several keys, and a text has many words. The question is then not "is the value equal to X?", but "does it contain X?" The **GIN** index (*Generalized Inverted Index*) is made for this. [Module 17](../17-json-and-text-search/README.md) used it for `jsonb` and full-text search. This chapter explains how it works, and what it costs.

**You will learn to:**

- explain the structure of an inverted index
- use GIN for arrays, `jsonb` and text
- choose the operator class
- judge the cost of writing, and reduce it
- recognise the limits of GIN

## An inverted index

A table leads from a row to its elements. The index turns this round: it leads from each element to the rows that contain it. The index of a book works in the same way.

![For every element, the index contains the list of rows. Two lists are combined for a search with two elements.](images/gin-index.svg)

*Figure 1. An inverted index. Each element occurs once.*

```sql
BEGIN;
EXPLAIN (COSTS OFF) SELECT * FROM large.products WHERE tags @> ARRAY['tag5', 'tag162'];
CREATE INDEX ON large.products USING gin (tags);
EXPLAIN (ANALYZE, COSTS OFF, TIMING OFF, SUMMARY OFF, BUFFERS OFF)
SELECT * FROM large.products WHERE tags @> ARRAY['tag5', 'tag162'];
ROLLBACK;
```

```text
BEGIN
                 QUERY PLAN
---------------------------------------------
 Seq Scan on products
   Filter: (tags @> '{tag5,tag162}'::text[])
(2 rows)

CREATE INDEX
                                QUERY PLAN
---------------------------------------------------------------------------
 Bitmap Heap Scan on products (actual rows=100.00 loops=1)
   Recheck Cond: (tags @> '{tag5,tag162}'::text[])
   Heap Blocks: exact=100
   ->  Bitmap Index Scan on products_tags_idx (actual rows=100.00 loops=1)
         Index Cond: (tags @> '{tag5,tag162}'::text[])
         Index Searches: 1
(6 rows)

ROLLBACK
```

| | Pages read | Time |
|---|---|---|
| Without index | 2,152 | 19.5 ms |
| With GIN | 105 | 0.2 ms |

GIN always delivers a bitmap, and never an ordered sequence of rows. The plan therefore always consists of a `Bitmap Index Scan` and a `Bitmap Heap Scan`.

## What can be indexed?

| Type | Operator class | Operators |
|---|---|---|
| Arrays | `array_ops` (default) | `@>` contains, `<@` is contained in, `&&` have common elements, `=` |
| `jsonb` | `jsonb_ops` (default) | `@>`, `?`, `?\|`, `?&`, `@?`, `@@` |
| `jsonb` | `jsonb_path_ops` | `@>`, `@?`, `@@` |
| `tsvector` | `tsvector_ops` (default) | `@@` |
| `text` with the extension `pg_trgm` | `gin_trgm_ops` | `LIKE`, `ILIKE`, `~`, `%` |
| `integer`, `text`, `date` and others with `btree_gin` | As with a B-tree | `=`, `<`, `>` |

The operator is decisive. An equivalent condition with another operator does not use the index:

```sql
BEGIN;
CREATE INDEX ON large.products USING gin (tags);
EXPLAIN (COSTS OFF) SELECT * FROM large.products WHERE tags @> ARRAY['tag5'];
EXPLAIN (COSTS OFF) SELECT * FROM large.products WHERE 'tag5' = ANY (tags);
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
                   QUERY PLAN
------------------------------------------------
 Bitmap Heap Scan on products
   Recheck Cond: (tags @> '{tag5}'::text[])
   ->  Bitmap Index Scan on products_tags_idx
         Index Cond: (tags @> '{tag5}'::text[])
(4 rows)

              QUERY PLAN
---------------------------------------
 Seq Scan on products
   Filter: ('tag5'::text = ANY (tags))
(2 rows)

ROLLBACK
```

> [!IMPORTANT]
> For arrays, always write `tags @> ARRAY['x']` instead of `'x' = ANY (tags)`. Both return the same result, but only the first can use the index.

## Two classes for jsonb

`jsonb_ops` stores each key and each value separately. `jsonb_path_ops` stores a hash of the whole path including the value, such as `supplier` → `S17`:

```sql
BEGIN;
CREATE INDEX products_ops_idx ON large.products USING gin (attributes);
CREATE INDEX products_path_ops_idx ON large.products USING gin (attributes jsonb_path_ops);
SELECT pg_size_pretty(pg_relation_size('large.products_ops_idx')) AS jsonb_ops,
       pg_size_pretty(pg_relation_size('large.products_path_ops_idx')) AS jsonb_path_ops;
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
CREATE INDEX
 jsonb_ops | jsonb_path_ops
-----------+----------------
 1768 kB   | 1408 kB
(1 row)

ROLLBACK
```

`jsonb_path_ops` is smaller and faster to build (47 ms and 112 ms here), and more precise for `@>`. In return, it cannot answer the question "does the key exist?" (`?`). If you search only with `@>`, choose it.

If you always search for the *same* key, a B-tree on the expression `(attributes ->> 'supplier')` is smaller still, and also supports ranges and sorting. GIN is for the case in which you do not know in advance which keys are searched for.

## The price of writing

A row with ten tags needs ten entries, in ten different places in the index. A long text can have hundreds of words. I inserted 100,000 products with three tags each:

| Index | Time |
|---|---|
| None | 50 ms |
| B-tree on the id | 143 ms |
| GIN on the tags | 327 ms |
| GIN on the tags, `fastupdate = off` | 913 ms |

### The pending list

The difference between the last two rows is a trick. New entries first go into an unsorted list, the **pending list**, and are later transferred to the index together. This makes writing faster. But each search must also read the whole list.

The list is emptied when it exceeds 4 MB (`gin_pending_list_limit`), or during a vacuum. The unlucky `INSERT` that reaches the limit does the work for all the others, and takes noticeably longer.

```sql
BEGIN;
CREATE EXTENSION pgstattuple;
CREATE TABLE tagged (tags text[]) WITH (autovacuum_enabled = off);
CREATE INDEX tagged_idx ON tagged USING gin (tags);
INSERT INTO tagged SELECT tags FROM large.products LIMIT 1000;
SELECT pending_tuples FROM pgstatginindex('tagged_idx');
SELECT gin_clean_pending_list('tagged_idx') > 0 AS cleaned;
SELECT pending_tuples FROM pgstatginindex('tagged_idx');
ROLLBACK;
```

```text
BEGIN
CREATE EXTENSION
CREATE TABLE
CREATE INDEX
INSERT 0 1000
 pending_tuples
----------------
           1000
(1 row)

 cleaned
---------
 t
(1 row)

 pending_tuples
----------------
              0
(1 row)

ROLLBACK
```

| If you need | Then |
|---|---|
| Fast writing, and can accept some fluctuation | Default |
| Even times for searching and writing | `WITH (fastupdate = off)`, or a smaller limit |
| To load a large amount once | Load first, and create the index afterwards |

## What GIN cannot do

- **No sorting.** `ORDER BY` always needs a separate step.
- **No index-only scan.** The index contains only the individual elements, and not the original value.
- **No uniqueness.**
- **Frequent elements help little.** If a tag occurs in half the rows, nearly every page of the table still has to be read.

The first point leads to a well-known trap:

```sql
BEGIN;
CREATE INDEX ON large.products USING gin (tags);
EXPLAIN (COSTS OFF)
SELECT * FROM large.products WHERE tags @> ARRAY['tag5'] ORDER BY product_id LIMIT 5;
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
                    QUERY PLAN
--------------------------------------------------
 Limit
   ->  Index Scan using products_pkey on products
         Filter: (tags @> '{tag5}'::text[])
(3 rows)

ROLLBACK
```

PostgreSQL assumes that it will soon find five matches if it follows the primary key and checks the tags of each row. For a frequent tag, this is right. For a rare one, or if all matches are at the end, it reads nearly the whole table. [Module 20](../20-query-planner/03-scan-methods.md#the-trap-with-order-by-and-limit) explains such decisions.

## Several columns

A GIN index can contain several columns. Unlike with a B-tree, the order does not matter, as each element is stored separately. With the extension `btree_gin`, ordinary types can be included too:

```sql
BEGIN;
CREATE EXTENSION btree_gin;
CREATE INDEX ON large.products USING gin ((attributes ->> 'supplier'), tags);
EXPLAIN (COSTS OFF)
SELECT * FROM large.products
WHERE tags @> ARRAY['tag5'] AND attributes ->> 'supplier' = 'S4';
ROLLBACK;
```

```text
BEGIN
CREATE EXTENSION
CREATE INDEX
                                              QUERY PLAN
-------------------------------------------------------------------------------------------------------
 Bitmap Heap Scan on products
   Recheck Cond: (((attributes ->> 'supplier'::text) = 'S4'::text) AND (tags @> '{tag5}'::text[]))
   ->  Bitmap Index Scan on products_expr_tags_idx
         Index Cond: (((attributes ->> 'supplier'::text) = 'S4'::text) AND (tags @> '{tag5}'::text[]))
(4 rows)

ROLLBACK
```

This is useful when both conditions together select few rows, but each on its own selects many. The usual example is a multi-tenant application: documents of tenant 17 with the word "invoice".

## Differences in other databases

- **MySQL** has `FULLTEXT` indexes for texts, and *multi-valued indexes* for JSON arrays.
- **SQL Server** has full-text indexes. JSON indexes exist from version 2025.
- **Oracle** has *Oracle Text*, and a JSON search index.
- **Elasticsearch** and similar systems are based on inverted indexes throughout.

## Common mistakes

- **`= ANY (tags)`** instead of `@>`.
- **`->>` with a GIN index on the whole document.** It is not among the supported operators.
- **GIN for a single key** that is always the same.
- **Many GIN indexes on a table with many writes.**
- **Expecting an ordered result.**

## Interview questions

<details>
<summary><strong>1. When do you use GIN rather than a B-tree?</strong></summary>

If a value consists of several elements, and you search for individual ones: arrays, `jsonb`, full-text search and trigrams. A B-tree can only compare the value as a whole. For equality, ranges and sorting of simple values, the B-tree is better.

</details>

<details>
<summary><strong>2. Why is writing with a GIN index expensive, and how does PostgreSQL reduce the cost?</strong></summary>

Each row produces an entry for every element, scattered over the index. With `fastupdate`, new entries are first collected in a pending list, and later entered together. Searches then have to read this list too, and single inserts can take longer when it is emptied.

</details>

<details>
<summary><strong>3. What is the difference between <code>jsonb_ops</code> and <code>jsonb_path_ops</code>?</strong></summary>

`jsonb_ops` stores keys and values individually, and also supports questions about the existence of keys. `jsonb_path_ops` stores hashes of path and value together. It is smaller, and more precise for `@>`, but does not support `?`.

</details>

<details>
<summary><strong>4. A search for tags with <code>ORDER BY created_at DESC LIMIT 20</code> is sometimes very slow. Why?</strong></summary>

GIN delivers no order. PostgreSQL either fetches all matches and sorts them, which is slow for frequent tags, or follows an index on `created_at` and checks each row, which is slow for rare tags. If the estimate is wrong, it chooses the wrong way. Remedies are better statistics, an upper limit on the date, or a separate table with one row per tag and date, and a B-tree on `(tag, created_at)`.

</details>

## Exercises

**1.** Write a query that finds products with at least one of the tags `tag5` and `tag6`, and check that the index is used.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE INDEX ON large.products USING gin (tags);
EXPLAIN (ANALYZE, COSTS OFF, TIMING OFF, SUMMARY OFF, BUFFERS OFF)
SELECT * FROM large.products WHERE tags && ARRAY['tag5', 'tag6'];
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
                                QUERY PLAN
---------------------------------------------------------------------------
 Bitmap Heap Scan on products (actual rows=400.00 loops=1)
   Recheck Cond: (tags && '{tag5,tag6}'::text[])
   Heap Blocks: exact=302
   ->  Bitmap Index Scan on products_tags_idx (actual rows=400.00 loops=1)
         Index Cond: (tags && '{tag5,tag6}'::text[])
         Index Searches: 1
(6 rows)

ROLLBACK
```

</details>

**2.** `large.products` has the tags `group0` to `group9`, each in a tenth of the rows. Is the index used for `tags @> ARRAY['group5']`? Check it, and explain the result.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE INDEX ON large.products USING gin (tags);
EXPLAIN (COSTS OFF) SELECT * FROM large.products WHERE tags @> ARRAY['group5'];
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
                    QUERY PLAN
--------------------------------------------------
 Bitmap Heap Scan on products
   Recheck Cond: (tags @> '{group5}'::text[])
   ->  Bitmap Index Scan on products_tags_idx
         Index Cond: (tags @> '{group5}'::text[])
(4 rows)

ROLLBACK
```

The index is used, but it achieves little. Every tenth row matches, so every page of the table contains some of them and has to be read. Only the check of the other rows is saved.

</details>

**3.** A table stores tags as a text with commas: `'sql,performance'`. How do you make the search fast without changing the way the tags are stored?

<details>
<summary>Show answer</summary>

With a GIN index on an expression: `CREATE INDEX ON articles USING gin (string_to_array(tags, ','))`, and the query `WHERE string_to_array(tags, ',') @> ARRAY['sql']`. In the long run, an array or a separate table is better, as [Module 2](../02-relational-model/README.md) explains.

</details>

## Summary

- GIN stores, for each element, the list of rows that contain it.
- It serves arrays, `jsonb`, full-text search and trigrams, with their respective operators.
- Writing is expensive. The pending list reduces this, at the expense of even response times.
- GIN delivers no order, no uniqueness and no index-only scans.
- For a single fixed key, an expression index with a B-tree is better.

---

Previous: [Partial and Expression Indexes](04-partial-and-expression-indexes.md) | [Module 19 contents](README.md) | Next: [GiST and SP-GiST Indexes](06-gist-and-sp-gist-indexes.md)
