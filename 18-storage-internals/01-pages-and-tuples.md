# Pages and Tuples

Previous: [Fuzzy Search with Trigrams](../17-json-and-text-search/05-fuzzy-search-with-trigrams.md) | [Module 18 contents](README.md) | Next: [MVCC and Row Visibility](02-mvcc-and-row-visibility.md)

So far, a table was a set of rows. For the database, it is a file on the disk. Why does a table with a million numbers need 35 MB and not 4? Why does a query for a single row read 8 kB? And why is the order of the rows not guaranteed? The answers are in the structure of these files. With them, you will understand most of what the following modules say about speed.

**You will learn to:**

- explain how rows are arranged in pages
- find the physical address of a row
- estimate how much space a table needs
- order columns so that rows take up less space
- use the right function to measure sizes

## Files and pages

Each table is stored in a file of its own, the **heap**. The file consists of **pages** of 8 kB each. PostgreSQL always reads and writes whole pages, even if you want only one row from it.

![A page has pointers that grow from the top, and rows that grow from the bottom.](images/page-layout.svg)

*Figure 1. The structure of a page.*

A stored row is called a **tuple**. This word appears in many messages and statistics. The pointers at the beginning of the page say where each tuple begins.

The physical address of a tuple is the pair (page, pointer). You can read it with the hidden column `ctid`:

```sql
CREATE TEMP TABLE numbers AS SELECT n FROM generate_series(1, 1000) AS n;
SELECT ctid, n FROM numbers WHERE n IN (1, 2, 226, 227, 1000);
SELECT pg_relation_size('numbers') AS bytes, pg_relation_size('numbers') / 8192 AS pages;
```

```text
SELECT 1000
  ctid   |  n
---------+------
 (0,1)   |    1
 (0,2)   |    2
 (0,226) |  226
 (1,1)   |  227
 (4,96)  | 1000
(5 rows)

 bytes | pages
-------+-------
 65536 |     8
(1 row)
```

226 rows fit into one page, so row 227 is the first one in page 1. The numbering of the pages begins with 0. The rows need only five pages, but the file has eight, because PostgreSQL enlarges a file by several pages at once when many rows arrive.

> [!WARNING]
> Never use `ctid` as a permanent identifier. It changes with every `UPDATE` ([next chapter](02-mvcc-and-row-visibility.md)), and after a `VACUUM FULL`. It is only useful within a single statement, for example to [remove duplicates](../10-query-patterns/02-finding-and-removing-duplicates.md).

## Looking inside

The extension `pageinspect` shows the contents of a page. It is meant for learning and for finding errors:

```sql
BEGIN;
CREATE EXTENSION pageinspect;
CREATE TEMP TABLE people (person_id int, name text);
INSERT INTO people VALUES (1, 'Asha'), (2, 'Ben'), (3, 'Christopher');

SELECT lower AS pointers_end, upper AS rows_begin, upper - lower AS free_bytes, pagesize
FROM page_header(get_raw_page('people', 0));

SELECT lp AS pointer, lp_off AS position, lp_len AS length, t_ctid AS address
FROM heap_page_items(get_raw_page('people', 0));
ROLLBACK;
```

```text
BEGIN
CREATE EXTENSION
CREATE TABLE
INSERT 0 3
 pointers_end | rows_begin | free_bytes | pagesize
--------------+------------+------------+----------
           36 |       8080 |       8044 |     8192
(1 row)

 pointer | position | length | address
---------+----------+--------+---------
       1 |     8152 |     33 | (0,1)
       2 |     8120 |     32 | (0,2)
       3 |     8080 |     40 | (0,3)
(3 rows)

ROLLBACK
```

The first row is at the very end of the page, and each further one is before it. The pointers end at byte 36: 24 bytes for the page header, and 4 for each of three pointers.

## What a row costs

Each tuple has a **header of 23 bytes**, rounded up to 24. It contains, among other things, which transaction created the row. With the pointer of 4 bytes, each row costs 28 bytes before the first value is stored.

This explains the size of the table with a million integers:

| Part | Bytes per row |
|---|---|
| Pointer | 4 |
| Header | 24 |
| Value | 4 |
| Rounded up to a multiple of 8 | 4 |
| **Total** | **36** |

36 bytes times 1,000,000 are about 35 MB. The value itself makes up a ninth of that.

Consequences for your design:

- Very narrow tables consist mainly of overhead. An array or a different structure can be better for billions of tiny values.
- A few wide rows need less space than many narrow ones with the same content.
- `NULL` costs almost nothing. If a row contains a `NULL`, its header is extended by one bit per column that says whether a value is present. Up to eight columns, these bits fit into the 24 bytes.

### The order of columns

Many types may only begin at certain addresses. A `bigint` or a `timestamptz` must begin at a multiple of 8, an `integer` at a multiple of 4. If a `boolean` is directly in front of a `bigint`, 7 bytes remain unused:

```sql
CREATE TEMP TABLE mixed (a boolean, b bigint, c boolean, d bigint, e boolean, f bigint);
CREATE TEMP TABLE sorted (b bigint, d bigint, f bigint, a boolean, c boolean, e boolean);
INSERT INTO mixed SELECT true, n, true, n, true, n FROM generate_series(1, 100000) AS n;
INSERT INTO sorted SELECT n, n, n, true, true, true FROM generate_series(1, 100000) AS n;
SELECT pg_size_pretty(pg_relation_size('mixed')) AS mixed, pg_size_pretty(pg_relation_size('sorted')) AS sorted;
```

```text
CREATE TABLE
CREATE TABLE
INSERT 0 100000
INSERT 0 100000
  mixed  | sorted
---------+---------
 7480 kB | 5888 kB
(1 row)
```

The same data, and more than 20% less space. The rule: first the types with 8 bytes, then those with 4, then 2 and 1, and finally types of variable length such as `text` and `numeric`.

This is worthwhile for tables with hundreds of millions of rows. For all others, a sensible order for the reader is more important. The order cannot be changed later without creating the table again.

## How many rows fit?

An estimate for planning: 8,192 bytes per page, minus the header, divided by the length of a row including 28 bytes of overhead. This ignores the rounding up to a multiple of 8, so the real table can be slightly larger. For rows with 100 bytes of values:

```sql
SELECT floor((8192 - 24) / (28.0 + 100)) AS rows_per_page,
       pg_size_pretty(ceil(50000000 / floor((8192 - 24) / (28.0 + 100))) * 8192) AS size_of_50_million_rows;
```

```text
 rows_per_page | size_of_50_million_rows
---------------+-------------------------
            63 | 6200 MB
(1 row)
```

For existing data, measure instead:

| Function | Contains |
|---|---|
| `pg_relation_size('t')` | Only the main file of the table |
| `pg_table_size('t')` | Plus large values ([TOAST](05-toast-and-large-values.md)) and auxiliary files |
| `pg_indexes_size('t')` | All indexes |
| `pg_total_relation_size('t')` | Everything together |
| `pg_column_size(value)` | A single value as it is stored |

```sql
CREATE TEMP TABLE events (event_id int PRIMARY KEY, note text);
INSERT INTO events SELECT n, 'event number ' || n FROM generate_series(1, 50000) AS n;
SELECT pg_size_pretty(pg_relation_size('events')) AS main_file,
       pg_size_pretty(pg_indexes_size('events')) AS indexes,
       pg_size_pretty(pg_total_relation_size('events')) AS total;
```

```text
CREATE TABLE
INSERT 0 50000
 main_file | indexes |  total
-----------+---------+---------
 2552 kB   | 1112 kB | 3696 kB
(1 row)
```

In psql, `\dt+` and `\di+` show the sizes of all tables and indexes.

## The files on the disk

| File | Purpose |
|---|---|
| `16402` | The data. Every further gigabyte is in a new file: `16402.1`, `16402.2` |
| `16402_fsm` | *Free space map*: which pages have room for new rows? |
| `16402_vm` | *Visibility map*: which pages contain only rows that are visible to everyone? ([Vacuum](03-vacuum-bloat-and-wraparound.md)) |

`SELECT pg_relation_filepath('books')` returns the name of the file for a table. Look at them if you like, but never change or delete them.

A new row goes into any page with enough room. This is why the physical order says nothing about the order in which rows were created, and why you need `ORDER BY`.

## Pages in memory

PostgreSQL keeps pages in a cache, the **shared buffers**. A query always looks there first:

```mermaid
flowchart LR
    Q["Query needs page 17"] --> B{"In shared buffers?"}
    B -->|yes| H["Hit: a few hundred nanoseconds"]
    B -->|no| O{"In the cache of the<br/>operating system?"}
    O -->|yes| C["Copy: microseconds"]
    O -->|no| D["Disk: up to milliseconds"]
```

The number of pages that a query touches is therefore the best simple measure of its cost. `EXPLAIN (ANALYZE, BUFFERS)` shows it ([Module 20](../20-query-planner/02-reading-explain-analyze.md#buffers)). Three practical conclusions:

- **Few rows per page mean many pages.** Wide tables are slow to read in full, even for a query that needs only one column.
- **Rows that are read together should be close together.** 100 rows in 3 pages are faster than 100 rows in 100 pages.
- **The first execution is often slower than the second**, because the pages are then in memory. Keep this in mind when you measure.

## Differences in other databases

- **MySQL (InnoDB)** has no heap. The rows are in the leaves of the primary key index (*clustered index*), in pages of 16 kB. Access by primary key is very direct, whereas other indexes need two steps.
- **SQL Server** allows both, and usually uses a clustered index with pages of 8 kB.
- **Oracle** normally uses heaps like PostgreSQL.
- **Column stores** such as ClickHouse and DuckDB store each column separately. This is ideal for evaluations of a few columns over many rows.

## Common mistakes

- **Using `ctid` as an id.**
- **Estimating the size from the values only**, without header and indexes.
- **Confusing `pg_relation_size` with the total size.**
- **Sorting columns by size in small tables**, at the expense of readability.
- **Measuring only once**, with an empty or a warm cache.

## Interview questions

<details>
<summary><strong>1. How does PostgreSQL store a table?</strong></summary>

As a file with pages of 8 kB. Each page has a header, a list of pointers, and the tuples from the end. New rows go into any page with room, without a fixed order (heap). Indexes are separate files that refer to page and pointer.

</details>

<details>
<summary><strong>2. Why does PostgreSQL read 8 kB, although a row has only 100 bytes?</strong></summary>

Because the page is the smallest unit of reading, writing and caching. The number of pages determines the cost of a query, and not the number of rows. It is therefore good if rows that are needed together are in the same pages.

</details>

<details>
<summary><strong>3. What is the <code>ctid</code>?</strong></summary>

The physical address of a tuple: page number and pointer. Indexes store it. It changes with updates and reorganisation of the table, and is therefore not suitable as a permanent key.

</details>

<details>
<summary><strong>4. Does the order of columns in <code>CREATE TABLE</code> matter?</strong></summary>

For the result, no. For the size, a little: types with 8-byte alignment after smaller types cause padding. For very large tables, sorting by size can save some 10 to 20% of the space. For ordinary tables, readability is more important.

</details>

## Exercises

**1.** Estimate how large a table with 10 million rows and the columns `bigint`, `integer`, `integer`, `timestamptz` is. Then check your estimate with 100,000 rows.

<details>
<summary>Show answer</summary>

Each row: 28 bytes of overhead and 8 + 4 + 4 + 8 = 24 bytes of values, 52 in total. 157 rows fit into a page, so 10 million rows need about 63,700 pages, or 498 MB.

```sql
CREATE TEMP TABLE readings (a bigint, b int, c int, d timestamptz);
INSERT INTO readings SELECT n, 1, 2, '2025-01-01' FROM generate_series(1, 100000) AS n;
SELECT pg_relation_size('readings') / 8192 AS pages,
       ceil(100000 / 157.0) AS estimated,
       pg_size_pretty(pg_relation_size('readings') * 100) AS for_10_million;
```

```text
CREATE TABLE
INSERT 0 100000
 pages | estimated | for_10_million
-------+-----------+----------------
   637 |       637 | 498 MB
(1 row)
```

Indexes are added to this.

</details>

**2.** How many bytes do these values need? `1::int`, `1::bigint`, `1::numeric`, `123456.78::numeric`, `'Asha'::text`, `true`, `now()`

<details>
<summary>Show answer</summary>

```sql
SELECT pg_column_size(1::int) AS int, pg_column_size(1::bigint) AS bigint,
       pg_column_size(1::numeric) AS small_numeric, pg_column_size(123456.78::numeric) AS numeric,
       pg_column_size('Asha'::text) AS text, pg_column_size(true) AS bool, pg_column_size(now()) AS timestamptz;
```

```text
 int | bigint | small_numeric | numeric | text | bool | timestamptz
-----+--------+---------------+---------+------+------+-------------
   4 |      8 |             8 |      12 |    8 |    1 |           8
(1 row)
```

These are the sizes in memory. In a table, short `text` and `numeric` values need three bytes less, as their length is stored in one byte instead of four.

</details>

**3.** Insert three rows into a temporary table, delete the second, and insert a fourth. What are the `ctid` values, and why?

<details>
<summary>Show answer</summary>

```sql
CREATE TEMP TABLE t (n int);
INSERT INTO t VALUES (1), (2), (3);
DELETE FROM t WHERE n = 2;
INSERT INTO t VALUES (4);
SELECT ctid, n FROM t;
VACUUM t;
INSERT INTO t VALUES (5);
SELECT ctid, n FROM t;
```

```text
CREATE TABLE
INSERT 0 3
DELETE 1
INSERT 0 1
 ctid  | n
-------+---
 (0,1) | 1
 (0,3) | 3
 (0,4) | 4
(3 rows)

VACUUM
INSERT 0 1
 ctid  | n
-------+---
 (0,1) | 1
 (0,2) | 5
 (0,3) | 3
 (0,4) | 4
(4 rows)
```

The deleted row still occupies its place at first, so row 4 comes after it. Only after `VACUUM` is the place (0,2) free, and row 5 takes it. Chapters 2 and 3 explain this.

</details>

## Summary

- Tables consist of pages of 8 kB, and pages of pointers and tuples.
- Each row costs 28 bytes in addition to its values.
- `ctid` is the current address of a row, and not an identifier.
- The number of pages read determines the cost of a query.
- `pg_total_relation_size` shows the true size, including indexes.

---

Previous: [Fuzzy Search with Trigrams](../17-json-and-text-search/05-fuzzy-search-with-trigrams.md) | [Module 18 contents](README.md) | Next: [MVCC and Row Visibility](02-mvcc-and-row-visibility.md)
