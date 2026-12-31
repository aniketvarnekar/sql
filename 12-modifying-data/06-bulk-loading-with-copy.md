# Bulk Loading with COPY

Previous: [MERGE](05-merge.md) | [Module 12 contents](README.md) | Next: [Entity-Relationship Modelling](../13-data-modelling/01-entity-relationship-modelling.md)

Sooner or later you receive a file with a million rows and have to get it into a table. With a loop of `INSERT` statements, this can take the whole afternoon. `COPY` is made for the purpose. But speed is only half of the task. Real files contain wrong dates, missing values and duplicates, and this chapter shows how to deal with them.

**You will learn to:**

- load and export CSV files
- distinguish `COPY` from `\copy`
- handle faulty rows with a staging table
- speed up large loads

## How much faster?

![COPY needs 21 milliseconds for 20,000 rows. Single inserts need up to 2,750.](images/loading-methods.svg)

*Figure 1. Four ways to insert the same 20,000 rows.*

A single `INSERT` has to be sent, parsed, planned and confirmed, and each commit waits for the disk. `COPY` opens one stream and sends only the data. Over a network, the difference is considerably larger than shown here, because every separate statement waits for an answer.

If you cannot use `COPY`, inserts with several hundred or a thousand rows each are nearly as good.

## COPY in practice

```sql
BEGIN;
CREATE TEMP TABLE new_books (title text NOT NULL, price numeric(8, 2), published_on date);
COPY new_books (title, price, published_on) FROM STDIN WITH (FORMAT csv, HEADER match);
title,price,published_on
The Long Road,14.90,2025-02-01
"Salt, Sugar and Time",22.00,2025-03-15
Unpriced,,2025-04-01
\.
SELECT * FROM new_books;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
COPY 3
        title         | price | published_on
----------------------+-------+--------------
 The Long Road        | 14.90 | 2025-02-01
 Salt, Sugar and Time | 22.00 | 2025-03-15
 Unpriced             |       | 2025-04-01
(3 rows)

ROLLBACK
```

`STDIN` means that the data follows directly, and `\.` marks its end. A title that contains a comma is enclosed in quotes, as is usual in CSV.

| Option | Meaning |
|---|---|
| `FORMAT csv` | CSV rather than PostgreSQL's own text format |
| `HEADER` | Skip the first line |
| `HEADER match` | Skip it, but check that it has the names of the columns, in the same order. From version 15 |
| `DELIMITER ';'` | Another separator, common in files from Excel in many countries |
| `NULL 'n/a'` | Text that stands for `NULL` |
| `ENCODING 'latin1'` | Character set of the file |

Use `HEADER match` whenever you can. Without it, a file with columns in a different order is loaded into the wrong columns, provided that the types fit.

### Empty or NULL?

In CSV, PostgreSQL distinguishes between nothing and an empty string in quotes:

```sql
BEGIN;
CREATE TEMP TABLE t (id int, note text);
COPY t FROM STDIN WITH (FORMAT csv);
1,
2,""
3,text
\.
SELECT id, note IS NULL AS is_null, note = '' AS is_empty FROM t;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
COPY 3
 id | is_null | is_empty
----+---------+----------
  1 | t       |
  2 | f       | t
  3 | f       | f
(3 rows)

ROLLBACK
```

Many programs write both in the same way, so that a missing value and an empty string can no longer be told apart. Decide what an empty field means in your file, and turn it into `NULL` with `nullif(note, '')` if necessary.

## COPY and \copy

| | `COPY t FROM '/data/file.csv'` | `\copy t FROM 'file.csv'` |
|---|---|---|
| Kind | SQL statement | Command of `psql` |
| The file is on | the **server** | your **computer** |
| Requires | Superuser, or the role `pg_read_server_files` | Only the right to insert |

With managed cloud databases, you have no access to the server's disk, so only `\copy` or a program remains. The command must be on a single line:

```text
\copy new_books FROM 'books.csv' WITH (FORMAT csv, HEADER match)
```

Programs use `COPY ... FROM STDIN` through their driver. In Java, the PostgreSQL driver has a `CopyManager`:

```java
CopyManager copy = connection.unwrap(PGConnection.class).getCopyAPI();
try (Reader file = Files.newBufferedReader(Path.of("books.csv"))) {
    copy.copyIn("COPY new_books (title, price) FROM STDIN (FORMAT csv, HEADER match)", file);
}
```

For Python, `psycopg` offers `cursor.copy()`, and Node.js has the package `pg-copy-streams`.

## When rows are faulty

Like any statement, `COPY` is all or nothing. One wrong date in the last line, and nothing has been loaded:

```sql
BEGIN;
CREATE TEMP TABLE sales (sale_id int, amount numeric, sold_on date);
COPY sales FROM STDIN WITH (FORMAT csv);
1,19.90,2025-06-01
2,twelve,2025-06-02
3,7.50,2025-06-31
\.
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
ERROR:  invalid input syntax for type numeric: "twelve"
CONTEXT:  COPY sales, line 2, column amount: "twelve"
ROLLBACK
```

From version 17, `ON_ERROR ignore` skips rows whose values cannot be converted to the type of the column. With `LOG_VERBOSITY verbose`, it reports each of them:

```sql
BEGIN;
CREATE TEMP TABLE sales (sale_id int, amount numeric, sold_on date);
COPY sales FROM STDIN WITH (FORMAT csv, ON_ERROR ignore, LOG_VERBOSITY verbose);
1,19.90,2025-06-01
2,twelve,2025-06-02
3,7.50,2025-06-31
\.
SELECT * FROM sales;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
NOTICE:  skipping row due to data type incompatibility at line 2 for column "amount": "twelve"
NOTICE:  skipping row due to data type incompatibility at line 3 for column "sold_on": "2025-06-31"
NOTICE:  2 rows were skipped due to data type incompatibility
COPY 1
 sale_id | amount |  sold_on
---------+--------+------------
       1 |  19.90 | 2025-06-01
(1 row)

ROLLBACK
```

This covers only conversion errors. A violated constraint still stops everything, and so does a row with too few columns. PostgreSQL 18 adds `REJECT_LIMIT`, which cancels the load if there are more errors than you accept. That is a good safeguard. If half of the file is wrong, you should not load the other half.

## Staging tables

The dependable method for data from outside has two steps. First, load everything as text into a **staging table** without rules. Then check and convert it with SQL:

```mermaid
flowchart LR
    F["File"] -->|COPY| S["Staging table<br/>all columns text"]
    S --> C{"Is the row valid?"}
    C -->|yes| T["Target table<br/>ON CONFLICT or MERGE"]
    C -->|no| R["Rejected rows<br/>with the reason"]
```

```sql
\pset null '(null)'
BEGIN;
CREATE TEMP TABLE staging (line int GENERATED ALWAYS AS IDENTITY, sale_id text, amount text, sold_on text);
CREATE TEMP TABLE sales (sale_id int PRIMARY KEY, amount numeric NOT NULL CHECK (amount > 0), sold_on date NOT NULL);

COPY staging (sale_id, amount, sold_on) FROM STDIN WITH (FORMAT csv);
1,19.90,2025-06-01
2,twelve,2025-06-02
3,7.50,2025-06-31
4,-5,2025-06-04
5,12.00,2025-06-05
5,12.50,2025-06-05
\.

ALTER TABLE staging ADD COLUMN problem text;
UPDATE staging
SET problem = CASE
    WHEN NOT coalesce(pg_input_is_valid(sale_id, 'int'), false) THEN 'invalid id'
    WHEN NOT coalesce(pg_input_is_valid(amount, 'numeric'), false) THEN 'invalid amount'
    WHEN NOT coalesce(pg_input_is_valid(sold_on, 'date'), false) THEN 'invalid date'
    WHEN amount::numeric <= 0 THEN 'amount not positive'
END;

INSERT INTO sales
SELECT DISTINCT ON (sale_id::int) sale_id::int, amount::numeric, sold_on::date
FROM staging
WHERE problem IS NULL
ORDER BY sale_id::int, line DESC
ON CONFLICT (sale_id) DO UPDATE SET amount = EXCLUDED.amount, sold_on = EXCLUDED.sold_on;

SELECT * FROM sales ORDER BY sale_id;
SELECT line, sale_id, amount, sold_on, problem FROM staging WHERE problem IS NOT NULL ORDER BY line;
ROLLBACK;
```

```text
Null display is "(null)".
BEGIN
CREATE TABLE
CREATE TABLE
COPY 6
ALTER TABLE
UPDATE 6
INSERT 0 2
 sale_id | amount |  sold_on
---------+--------+------------
       1 |  19.90 | 2025-06-01
       5 |  12.50 | 2025-06-05
(2 rows)

 line | sale_id | amount |  sold_on   |       problem
------+---------+--------+------------+---------------------
    2 | 2       | twelve | 2025-06-02 | invalid amount
    3 | 3       | 7.50   | 2025-06-31 | invalid date
    4 | 4       | -5     | 2025-06-04 | amount not positive
(3 rows)

ROLLBACK
```

`pg_input_is_valid` tests whether a text can be converted to a type, without raising an error. It exists from version 16. For `NULL` it returns `NULL`, which is why `coalesce` is needed.

The advantages of this approach:

- All errors are found at once, not one with each attempt.
- The sender gets a list with line numbers and reasons.
- The import can be repeated, because the last step is an upsert.
- Duplicates in the file are resolved by a rule. Here, the last line wins.

## Loading faster

For very large loads into tables that nobody is using yet:

| Measure | Reason |
|---|---|
| Create indexes *after* loading | Building an index once is faster than extending it a million times |
| Add foreign keys after loading | One check in place of one for each row |
| Load in one transaction | Each commit waits for the disk |
| Run `ANALYZE` afterwards | The query planner needs current statistics |
| Use `UNLOGGED` for staging tables | Less written to the log |
| Raise `maintenance_work_mem` | More memory for creating indexes |

With one million rows and three indexes, I measured:

| Order | Time |
|---|---|
| Indexes first, then load | 7.5 s |
| Load first, then indexes | 0.7 s + 1.7 s = 2.4 s |

These measures do not suit a table that is in use. Without its indexes, queries would be slow, and creating them blocks writes. There, load in moderate batches and keep the indexes.

## Exporting

`COPY` also works in the other direction, with a table or any query:

```sql
COPY (
    SELECT book_id, title, published_year, price
    FROM books
    WHERE category_id IN (1, 10)
    ORDER BY book_id
) TO STDOUT WITH (FORMAT csv, HEADER);
```

```text
book_id,title,published_year,price
4,Designing Small Systems,2021,42.00
11,Collected Folk Tales,,9.99
```

The missing year is an empty field. With `\copy (SELECT ...) TO 'file.csv' WITH (FORMAT csv, HEADER)` in `psql`, the file is created on your computer.

To copy whole databases, use `pg_dump` ([Module 25](../25-operations/03-backup-and-point-in-time-recovery.md#logical-pg_dump)). It includes the table definitions, and uses `COPY` for the data.

> [!WARNING]
> If others will open the file in a spreadsheet program, be careful with text supplied by users. A value that starts with `=` may be executed there as a formula.

## Differences in other databases

- **MySQL** has `LOAD DATA INFILE`, **SQL Server** `BULK INSERT` and the tool `bcp`, **Oracle** SQL*Loader and external tables. **SQLite** has `.import` in its command line.
- `COPY` is not part of the SQL standard. Many PostgreSQL-compatible systems and data warehouses have a similar command.

## Common mistakes

- **Loading rows one by one.**
- **`HEADER` without `match`**, with columns in a different order.
- **Loading straight into the real table** when the file comes from someone else.
- **Forgetting `ANALYZE`** after a large load, so that the first queries are slow.
- **Forgetting the sequence** if the file contains ids ([Identity, Sequences and Generated Columns](../11-tables-and-constraints/06-identity-sequences-and-generated-columns.md#after-an-import)).
- **Ignoring errors without counting them.**

## Interview questions

<details>
<summary><strong>1. How would you load ten million rows into PostgreSQL?</strong></summary>

With `COPY`, into an empty table without indexes or foreign keys if possible, then create them, and run `ANALYZE`. If the data is not trustworthy, load it into an unlogged staging table with text columns, validate it with SQL, and transfer the valid rows with an upsert. If the table is in use, load in batches.

</details>

<details>
<summary><strong>2. What is the difference between <code>COPY</code> and <code>\copy</code>?</strong></summary>

`COPY` with a file name is executed by the server, reads files on the server, and needs special privileges. `\copy` is a command of `psql`. It reads the file on the client and sends it over the connection with `COPY ... FROM STDIN`, with ordinary privileges.

</details>

<details>
<summary><strong>3. What is a staging table, and why use one?</strong></summary>

A table that receives external data unchanged, usually as text and without constraints. The data can then be checked, cleaned and freed from duplicates in SQL before it reaches the real table. Faulty rows can be reported with a reason, and a failed import does not affect the real data.

</details>

<details>
<summary><strong>4. Why is <code>COPY</code> faster than many inserts?</strong></summary>

There is one statement to parse and plan, one stream with no waiting for answers, compact transfer of the data, and one commit. PostgreSQL can also insert whole groups of rows into a page at a time. Checks and index maintenance are the same, which is why removing indexes helps in addition.

</details>

## Exercises

**1.** Load this file, which uses semicolons and `-` for missing values, into a table with the columns `name` and `city`: `name;city`, `Mia;Oslo`, `Noah;-`.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE TEMP TABLE guests (name text, city text);
COPY guests FROM STDIN WITH (FORMAT csv, HEADER match, DELIMITER ';', NULL '-');
name;city
Mia;Oslo
Noah;-
\.
SELECT name, city IS NULL AS city_missing FROM guests;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
COPY 2
 name | city_missing
------+--------------
 Mia  | f
 Noah | t
(2 rows)

ROLLBACK
```

</details>

**2.** Which of these texts are valid for the type `date`: `2025-02-29`, `2024-02-29`, `today`, `1 March 2025`? Check with a function, and explain the third.

<details>
<summary>Show answer</summary>

```sql
SELECT value, pg_input_is_valid(value, 'date') AS valid
FROM (VALUES ('2025-02-29'), ('2024-02-29'), ('today'), ('1 March 2025')) AS v (value);
```

```text
    value     | valid
--------------+-------
 2025-02-29   | f
 2024-02-29   | t
 today        | t
 1 March 2025 | t
(4 rows)
```

PostgreSQL accepts several formats and special words such as `today`. If only one format is allowed in a file, also check it with a pattern, such as `value ~ '^\d{4}-\d{2}-\d{2}$'`.

</details>

**3.** An import of 500,000 rows takes 20 minutes. The program reads a row, runs an `INSERT`, and commits. Name improvements, in the order in which you would try them.

<details>
<summary>Show answer</summary>

1. Use `COPY` through the driver, or at least inserts with 1,000 rows each. This removes most of the round trips and commits.
2. If `COPY` is not possible, put all inserts into one transaction or a few large ones.
3. Look for triggers and unnecessary indexes on the table.
4. If nobody uses the table during the import, create the indexes afterwards.
5. Run `ANALYZE` at the end.

</details>

## Summary

- `COPY` is by far the fastest way to load. Inserts with many rows each come second.
- `COPY` reads files on the server, and `\copy` on your computer.
- Load files from others into a staging table, validate them, and transfer them with an upsert.
- For large loads, create indexes and foreign keys afterwards, and run `ANALYZE`.

---

Previous: [MERGE](05-merge.md) | [Module 12 contents](README.md) | Next: [Entity-Relationship Modelling](../13-data-modelling/01-entity-relationship-modelling.md)
