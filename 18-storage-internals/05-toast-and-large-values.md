# TOAST and Large Values

Previous: [HOT Updates and Fillfactor](04-hot-updates-and-fillfactor.md) | [Module 18 contents](README.md) | Next: [The Write-Ahead Log and Checkpoints](06-write-ahead-log-and-checkpoints.md)

A page has 8 kB, and a row must fit into one page. Yet you can store a text of 500 MB in a column. How is this possible? Large values are compressed, cut into pieces and stored in a second table. This mechanism is called **TOAST** (*The Oversized-Attribute Storage Technique*). It works by itself, but it explains why some queries are unexpectedly fast, and others unexpectedly slow.

**You will learn to:**

- understand what happens to values that are too large
- avoid reading and writing large values unnecessarily
- choose a compression method
- decide when files should not be in the database

## How it works

If a row becomes larger than about 2 kB, PostgreSQL deals with its longest values, until the row is small enough:

```mermaid
flowchart TD
    A{"Row larger<br/>than 2 kB?"} -->|no| B["Store it normally"]
    A -->|yes| C["Compress the largest value"]
    C --> D{"Small enough now?"}
    D -->|yes| E["Store it compressed<br/>in the row"]
    D -->|no| F["Cut it into pieces, store<br/>them in the TOAST table"]
    F --> G["A reference of 18 bytes<br/>remains in the row"]
```

This concerns types of variable length: `text`, `jsonb`, `bytea`, arrays, `numeric`. Each table with such columns automatically has a hidden TOAST table.

```sql
CREATE TEMP TABLE documents (document_id int PRIMARY KEY, title text, body text);
INSERT INTO documents VALUES
    (1, 'short', repeat('a', 100)),
    (2, 'long, repetitive', repeat('abcdefghij', 10000)),
    (3, 'long, varied', (SELECT string_agg(md5(n::text), '') FROM generate_series(1, 3000) AS n));

SELECT title,
       length(body) AS characters,
       pg_column_size(body) AS stored_bytes,
       pg_column_compression(body) AS compression,
       pg_column_toast_chunk_id(body) IS NOT NULL AS outside
FROM documents
ORDER BY document_id;
```

```text
CREATE TABLE
INSERT 0 3
      title       | characters | stored_bytes | compression | outside
------------------+------------+--------------+-------------+---------
 short            |        100 |          101 |             | f
 long, repetitive |     100000 |         1167 | pglz        | f
 long, varied     |      96000 |        96000 |             | t
(3 rows)
```

The second text is highly repetitive, and shrinks to about 1% of its size. The third looks random. It cannot be compressed, and had to be stored outside.

## Why SELECT * is expensive

The row contains only a reference. The pieces are fetched when, and only when, the value is really needed. I measured this with 5,000 documents of 20 kB each. The table itself has 0.3 MB, and the TOAST table 99 MB:

| Query | Time |
|---|---|
| Read all titles | 0.4 ms |
| Read all texts | 115 ms |

Nearly 300 times as long, for the same number of rows. Added to this is the transfer over the network, which was not even part of the measurement. Therefore:

- **Ask only for the columns you need.** For a list of articles, `title` and `created_at` are enough. This is the strongest argument against `SELECT *`.
- **Some functions need the whole value**, even if the result is small. `length(body)`, `body LIKE '%x%'` and `doc ->> 'key'` fetch and unpack the complete value.
- Store small, frequently needed information, such as the length or a preview, in a column of its own.

TOAST also has an advantage: the table itself stays small. Reading all titles needed only 37 pages.

## Changes

If you change another column of the row, the large value stays where it is. Only the reference is copied:

| Change | Time | TOAST table afterwards |
|---|---|---|
| `UPDATE documents SET title = title \|\| '!'` | 10 ms | 99 MB, unchanged |
| `UPDATE documents SET body = body \|\| '!'` | 1,754 ms | 198 MB |

In the second case, each text was read, changed and completely rewritten because of a single character. The old version remains until the next vacuum. For `jsonb`, this means that changing one key in a document of 1 MB writes 1 MB. Keep parts that change often [out of large documents](../17-json-and-text-search/03-modelling-and-indexing-jsonb.md#large-documents).

## Compression

There are two methods: `pglz`, the default, and `lz4`. I stored 3,000 JSON-like texts of 22 kB each, five times per method. The times are medians:

| | Not compressed | `pglz` | `lz4` |
|---|---|---|---|
| Average size | 22,221 bytes | 3,932 bytes | 4,302 bytes |
| Inserting | 251 ms | 516 ms | 142 ms |
| Reading all | 87 ms | 91 ms | 82 ms |

`lz4` compresses a little less, but much faster. It even beat storing without compression, because less has to be written. For most new tables with large texts or JSON, it is the better choice:

```sql
BEGIN;
CREATE TABLE messages (message_id int, content jsonb COMPRESSION lz4);
SELECT attname, attcompression FROM pg_attribute WHERE attrelid = 'messages'::regclass AND attname = 'content';
SHOW default_toast_compression;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
 attname | attcompression
---------+----------------
 content | l
(1 row)

 default_toast_compression
---------------------------
 pglz
(1 row)

ROLLBACK
```

Set it for the whole database with `ALTER DATABASE ... SET default_toast_compression = 'lz4'`. Existing values keep their method until they are written again.

### Storage strategies

| Strategy | Compress | Store outside | Use |
|---|---|---|---|
| `EXTENDED` | Yes | Yes | Default for nearly everything |
| `EXTERNAL` | No | Yes | Data that is already compressed (JPEG, ZIP). Fast access to parts with `substr` |
| `MAIN` | Yes | Only as a last resort | If the value is almost always needed |
| `PLAIN` | No | No | Fixed types such as `integer` |

You change it with `ALTER TABLE ... ALTER COLUMN ... SET STORAGE EXTERNAL`. This is rarely necessary.

## Files in the database?

`bytea` can hold up to 1 GB. Should images and PDF files therefore go into the database?

| | In the database | In object storage (such as S3) |
|---|---|---|
| Transactions | File and row always match | Orphaned or missing files are possible |
| Backup | Everything in one | Two systems |
| Size of backups and replication | Grows with every file | Database stays small |
| Delivery to users | Through the application | Directly, through a CDN (content delivery network) |
| Cost per gigabyte | High | Low |

A rule of thumb: small files such as signatures, icons and generated invoices of a few 100 kB are fine in the database. For large or numerous files, store only the address, the size and a checksum in the database. Create the file first, then the row, and regularly delete files without a row.

If you do store them, put them in a table of their own, with a one-to-one relationship. Then no one can load them by mistake with `SELECT *`.

## Limits

| What | Limit |
|---|---|
| Single value | 1 GB |
| Columns per table | 1,600, fewer with wide types |
| Row without TOAST | Must fit into 8 kB |
| Entry in a B-tree index | About 2,700 bytes |

The last limit surprises many people:

```sql
CREATE TEMP TABLE pages (url text);
CREATE INDEX pages_url_idx ON pages (url);
INSERT INTO pages SELECT string_agg(md5(n::text), '') FROM generate_series(1, 100) AS n;
```

```text
CREATE TABLE
CREATE INDEX
ERROR:  index row size 3216 exceeds btree version 4 maximum 2704 for index "pages_url_idx"
DETAIL:  Index row references tuple (0,1) in relation "pages".
HINT:  Values larger than 1/3 of a buffer page cannot be indexed.
Consider a function index of an MD5 hash of the value, or use full text indexing.
```

The text has 3,200 characters. For uniqueness or searches with `=`, index a hash of the value: `CREATE UNIQUE INDEX ... ON pages (md5(url))`. The query must then contain the same expression: `WHERE md5(url) = md5($1)`.

## Differences in other databases

- **MySQL (InnoDB)** stores long values in overflow pages. With the format `DYNAMIC`, a reference of 20 bytes remains in the row.
- **SQL Server** has `varchar(max)` and `varbinary(max)`, stored outside the row from about 8 kB.
- **Oracle** has the types `CLOB` and `BLOB`, with storage of their own.

## Common mistakes

- **`SELECT *` on tables with large texts or documents**, above all through an ORM.
- **Changing large JSON documents constantly.**
- **Measuring only `pg_relation_size`**, which does not include TOAST.
- **Videos in the database.**
- **A B-tree index on long texts.**

## Interview questions

<details>
<summary><strong>1. What is TOAST?</strong></summary>

The mechanism with which PostgreSQL stores values that are too large for a page. They are compressed, and if necessary cut into pieces and stored in a separate table. A reference remains in the row. It works automatically for types of variable length.

</details>

<details>
<summary><strong>2. Why can leaving out a single column make a query a hundred times faster?</strong></summary>

If this column contains large values, these are in the TOAST table. Without the column, only the small main table has to be read. With it, all pieces must be fetched, joined together, unpacked and transferred.

</details>

<details>
<summary><strong>3. Is an <code>UPDATE</code> of a small column expensive if the row contains a large text?</strong></summary>

No. The large value is not changed, and only its reference is copied to the new row version. It becomes expensive only if the large value itself changes, as it is then written completely again.

</details>

<details>
<summary><strong>4. Would you store files in the database?</strong></summary>

Small ones with a close connection to the data, if transactions and a common backup matter. Large or numerous files are better in object storage, with a reference in the database, because they would otherwise inflate backups, replication and cost. You then have to handle inconsistencies.

</details>

## Exercises

**1.** `SELECT count(*) FROM documents WHERE body IS NOT NULL` is fast, but `WHERE length(body) > 0` is slow. Why?

<details>
<summary>Show answer</summary>

`IS NOT NULL` can be answered from the header of the row. For `length`, the whole text must be loaded and unpacked, as the number of characters is not stored. For the size in bytes, `octet_length(body)` is faster, because it needs only the reference.

</details>

**2.** Find out for a table of your choice how large the main table, the TOAST part and the indexes are.

<details>
<summary>Show answer</summary>

```sql
CREATE TEMP TABLE documents (document_id int PRIMARY KEY, title text, body text);
INSERT INTO documents
SELECT d, 'Document ' || d, (SELECT string_agg(md5((d * 1000 + n)::text), '') FROM generate_series(1, 200) AS n)
FROM generate_series(1, 500) AS d;

SELECT pg_size_pretty(pg_relation_size('documents')) AS main,
       pg_size_pretty(pg_table_size('documents') - pg_relation_size('documents')) AS toast_and_maps,
       pg_size_pretty(pg_indexes_size('documents')) AS indexes;
```

```text
CREATE TABLE
INSERT 0 500
 main  | toast_and_maps | indexes
-------+----------------+---------
 40 kB | 4112 kB        | 32 kB
(1 row)
```

</details>

**3.** A table `users` has the columns `user_id`, `name`, `email` and `avatar bytea` (100 kB). The ORM always loads complete objects. What do you suggest?

<details>
<summary>Show answer</summary>

Move the image to a table `user_avatars` with `user_id` as primary and foreign key, or to object storage with only the address in `users`. Alternatively, mark the column in the ORM as *lazy* or *deferred*. With 100 users in a list, 10 MB would otherwise be loaded each time.

</details>

## Summary

- Values that make a row larger than about 2 kB are compressed, and stored outside if necessary.
- Large values are read only when a query really needs them. So name the columns.
- Changing another column leaves them alone. Changing the value itself rewrites it completely.
- `lz4` is usually the better compression method.
- Large files belong in object storage, and only their description in the database.

---

Previous: [HOT Updates and Fillfactor](04-hot-updates-and-fillfactor.md) | [Module 18 contents](README.md) | Next: [The Write-Ahead Log and Checkpoints](06-write-ahead-log-and-checkpoints.md)
