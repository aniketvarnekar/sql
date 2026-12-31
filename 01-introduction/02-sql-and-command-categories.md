# SQL and Command Categories

Previous: [Databases and Database Management Systems](01-databases-and-dbms.md) | [Module 1 contents](README.md) | Next: [Environment Setup](03-environment-setup.md)

SQL is the language you use to talk to a relational database. It looks a little like English and very little like most programming languages. This chapter covers how SQL differs from the code you already write, how its commands are grouped, and the basic rules for reading and writing it.

**You will learn to:**

- explain what "declarative" means and why it matters for performance
- sort SQL commands into their five categories
- name the parts of a statement
- avoid the quoting and letter-case mistakes that catch most beginners

## You describe the result, not the steps

In most languages you write *how* to get an answer. To find the three best-selling books in Java, you might write:

```java
Map<Integer, Integer> totals = new HashMap<>();
for (OrderItem item : orderItems) {
    totals.merge(item.bookId(), item.quantity(), Integer::sum);
}

List<Map.Entry<Integer, Integer>> ranked = new ArrayList<>(totals.entrySet());
ranked.sort(Map.Entry.<Integer, Integer>comparingByValue().reversed()
        .thenComparing(Map.Entry.comparingByKey()));
var bestSellers = ranked.subList(0, 3);
```

In SQL you write *what* the answer looks like:

```sql
SELECT book_id, sum(quantity) AS copies_sold
FROM order_items
GROUP BY book_id
ORDER BY copies_sold DESC, book_id
LIMIT 3;
```

```text
 book_id | copies_sold
---------+-------------
       2 |           5
       3 |           4
       6 |           3
(3 rows)
```

The SQL contains no loop, no map and no sorting algorithm. SQL is a **declarative** language: you state the result, and the database works out the steps. Java code like the example above is **imperative**.

This has practical consequences:

- **The database can choose the method.** With 23 rows it reads the whole table. With 23 million it might use an index or several processes. Your query stays the same.
- **Performance can improve without code changes.** Adding an index can make an existing query a thousand times faster.
- **You need a different way to see what happens.** You cannot step through a query with a debugger. You ask the database for its plan, as [chapter 5](05-life-of-a-query.md) shows.

The habit to build is **thinking in sets**. Instead of "for each order, check whether...", think "the set of orders where...". If you find yourself fetching rows and then looping over them to run another query for each, there is usually one query that does the whole job.

### Every result is a table

A query reads tables and returns a table, so the result of one query can be the input of another:

```sql
SELECT max(copies_sold) AS most_copies
FROM (
    SELECT book_id, sum(quantity) AS copies_sold
    FROM order_items
    GROUP BY book_id
) AS sales;
```

```text
 most_copies
-------------
           5
(1 row)
```

The inner query produces a table called `sales`, and the outer query reads it like any other. Complex queries are built from small ones in this way.

## A short history

| Year | Event |
|---|---|
| 1970 | Edgar F. Codd of IBM publishes the relational model |
| 1974 | Donald Chamberlin and Raymond Boyce describe SEQUEL, later renamed SQL |
| 1979 | The company that became Oracle releases a commercial SQL database |
| 1986 | SQL becomes an ANSI standard, and an ISO standard the year after |
| 1992 | SQL-92 adds explicit `JOIN` syntax |
| 1999 | SQL:1999 adds recursive queries and triggers |
| 2003 | SQL:2003 adds window functions and `MERGE` |
| 2016 | SQL:2016 adds JSON support |
| 2023 | SQL:2023 adds a JSON type and graph queries |

SQL is pronounced either "S-Q-L" or "sequel". Both are widely used.

### One standard, many dialects

No database implements the whole standard, and every one adds features of its own. Each version is called a **dialect**. The core, which covers `SELECT`, joins, grouping and basic changes, is nearly the same everywhere. Dates, text functions, automatic numbering and procedural code vary most.

```text
PostgreSQL, SQLite, MySQL    SELECT title FROM books LIMIT 3;
SQL Server                   SELECT TOP 3 title FROM books;
SQL standard                 SELECT title FROM books FETCH FIRST 3 ROWS ONLY;
```

PostgreSQL accepts the standard form as well as `LIMIT`.

## The five categories of commands

SQL commands are traditionally grouped by purpose:

```mermaid
flowchart TB
    SQL["SQL commands"]
    SQL --> DQL["<b>DQL</b><br/>Query<br/><br/>SELECT"]
    SQL --> DML["<b>DML</b><br/>Change data<br/><br/>INSERT<br/>UPDATE<br/>DELETE<br/>MERGE"]
    SQL --> DDL["<b>DDL</b><br/>Define structure<br/><br/>CREATE<br/>ALTER<br/>DROP<br/>TRUNCATE"]
    SQL --> DCL["<b>DCL</b><br/>Control access<br/><br/>GRANT<br/>REVOKE"]
    SQL --> TCL["<b>TCL</b><br/>Control transactions<br/><br/>BEGIN<br/>COMMIT<br/>ROLLBACK<br/>SAVEPOINT"]
```

| Category | Full name | Acts on | Example |
|---|---|---|---|
| **DQL** | Data Query Language | Nothing, it only reads | `SELECT title FROM books;` |
| **DML** | Data Manipulation Language | Rows | `DELETE FROM reviews WHERE review_id = 5;` |
| **DDL** | Data Definition Language | Tables and other objects | `ALTER TABLE books ADD COLUMN pages integer;` |
| **DCL** | Data Control Language | Permissions | `GRANT SELECT ON books TO analyst;` |
| **TCL** | Transaction Control Language | Groups of statements | `COMMIT;` |

These are teaching categories, and the edges are not agreed. Many authors count `SELECT` as DML. `TRUNCATE`, which empties a table, is commonly listed as DDL because of how it works in Oracle and MySQL, although PostgreSQL's documentation mentions it alongside data-modifying statements. In an interview, name the usual category and mention the exception.

### Why the categories matter: undoing a mistake

The categories have practical effects, and one of them differs sharply between databases. In PostgreSQL, structural changes can be rolled back just like data changes:

```sql
BEGIN;
CREATE TABLE wishlists (customer_id integer, book_id integer);
INSERT INTO wishlists VALUES (1, 4);
SELECT count(*) AS rows_inside_transaction FROM wishlists;
ROLLBACK;
SELECT to_regclass('wishlists') IS NULL AS table_is_gone;
```

```text
BEGIN
CREATE TABLE
INSERT 0 1
 rows_inside_transaction
-------------------------
                       1
(1 row)

ROLLBACK
 table_is_gone
---------------
 t
(1 row)
```

`BEGIN` starts a transaction and `ROLLBACK` cancels everything since, including the `CREATE TABLE`. The function `to_regclass` looks up a table by name and returns `NULL` when it does not exist.

> [!WARNING]
> MySQL and Oracle commit automatically before and after most DDL statements. There, `ROLLBACK` would not remove the table. Do not carry the PostgreSQL habit over to them.

## The anatomy of a statement

![A SELECT statement divided into SELECT, FROM, WHERE and ORDER BY clauses, with examples of keywords, identifiers, expressions and literals.](images/statement-anatomy.svg)

*Figure 1. The parts of a statement.*

| Part | What it is |
|---|---|
| **Statement** | A complete instruction, ended by a semicolon |
| **Clause** | A section of a statement that begins with a keyword, such as `WHERE price > 20` |
| **Expression** | Anything that produces a value: `price`, `price * 2`, `upper(title)` |
| **Predicate** | An expression that is true, false or unknown: `price > 20` |
| **Keyword** | A word with a fixed meaning in SQL: `SELECT`, `FROM` |
| **Identifier** | A name you or someone else chose: `books`, `title` |
| **Literal** | A value written directly in the query: `20`, `'London'` |

An expression does not need a table, which makes `SELECT` a handy calculator:

```sql
SELECT 7 * 6 AS answer,
       upper('sql') AS shouted,
       date '2025-03-01' - date '2025-02-01' AS days_in_february;
```

```text
 answer | shouted | days_in_february
--------+---------+------------------
     42 | SQL     |               28
(1 row)
```

## The writing rules

### Whitespace and semicolons

Spaces and line breaks do not affect meaning, so lay queries out for people to read. The semicolon ends a statement. Tools such as `psql` wait until they see one, and many application drivers do not require it.

### Quotes: single for values, double for names

This is the most common early mistake in PostgreSQL.

- **Single quotes** make a text value: `'Bread and Salt'`
- **Double quotes** make an identifier: `"books"`

Mixing them up produces an error that is puzzling until you know the rule:

```sql
SELECT book_id, title
FROM books
WHERE title = "Bread and Salt";
```

```text
ERROR:  column "Bread and Salt" does not exist
LINE 3: WHERE title = "Bread and Salt";
                      ^
```

PostgreSQL looked for a *column* named `Bread and Salt`. With single quotes, the query works:

```sql
SELECT book_id, title
FROM books
WHERE title = 'Bread and Salt';
```

```text
 book_id |     title
---------+----------------
       6 | Bread and Salt
(1 row)
```

To include a single quote in a value, double it:

```sql
SELECT 'It''s a bookstore' AS doubled_quote,
       $$It's a bookstore$$ AS dollar_quoted;
```

```text
  doubled_quote   |  dollar_quoted
------------------+------------------
 It's a bookstore | It's a bookstore
(1 row)
```

The second form, dollar quoting, is specific to PostgreSQL and useful for longer text.

### Letter case

Keywords and unquoted names ignore case. PostgreSQL converts unquoted names to lower case, so `Books`, `BOOKS` and `books` all mean `books`. Double quotes switch that off and make the name exact:

```sql
SELECT "Title" FROM books;
```

```text
ERROR:  column "Title" does not exist
LINE 1: SELECT "Title" FROM books;
               ^
HINT:  Perhaps you meant to reference the column "books.title".
```

The column is `title`, and `"Title"` is a different name. If someone creates a table with `CREATE TABLE "OrderLog"`, every later query must write `"OrderLog"` with the quotes. Avoid this by using lower-case names with underscores.

Comparisons of text *values* are case-sensitive in PostgreSQL by default. `'london'` and `'London'` are different. (`count(*) FILTER (WHERE ...)` counts only the rows that meet the condition.)

```sql
SELECT count(*) FILTER (WHERE city = 'london') AS lower_case,
       count(*) FILTER (WHERE city = 'London') AS exact_case
FROM customers;
```

```text
 lower_case | exact_case
------------+------------
          0 |          2
(1 row)
```

### Comments

```sql
-- A comment that runs to the end of the line
SELECT count(*) AS book_count   /* a comment inside a statement */
FROM books;
```

```text
 book_count
------------
         12
(1 row)
```

### Style used in this course

- Keywords in upper case, everything else in lower case
- `snake_case` names, with plural names for tables
- Each clause on its own line
- `AS` written out for column and table aliases

None of this is required by the database. Consistency within a team matters more than any particular rule.

## Differences in other databases

| Behaviour | PostgreSQL | MySQL | SQL Server | SQLite |
|---|---|---|---|---|
| Double quotes | Names only | Text by default | Names by default | Names, but falls back to text |
| Quoting a name | `"name"` | `` `name` `` | `[name]` or `"name"` | `"name"` |
| Comparing text | Case-sensitive | Usually ignores case | Usually ignores case | Case-sensitive |
| Rolling back `CREATE TABLE` | Yes | No | Yes | Yes |

"Usually" depends on the *collation*, the configured rules for comparing text, which [Module 3](../03-data-types/02-text-and-collations.md#collations-the-rules-for-order) covers.

## Common mistakes

- **Using double quotes around text.** Remember: single for values, double for names.
- **Creating mixed-case names with double quotes.** Everyone who uses the table afterwards has to quote them too.
- **Translating loops directly into SQL.** Look for the set of rows you want instead of the steps to visit them.
- **Assuming that a query working in one database works in another.** Quoting and date handling are the usual problems.
- **Treating SQL as only a query language.** It also defines structure, permissions and transactions.

## Interview questions

<details>
<summary><strong>1. What does it mean that SQL is declarative?</strong></summary>

You specify the result you want, not the procedure for computing it. The query planner chooses the procedure, based on the size and distribution of the data and on the indexes available. The same query can therefore be executed differently as the data changes, and can become faster without being rewritten.

</details>

<details>
<summary><strong>2. What are DDL, DML, DCL and TCL?</strong></summary>

DDL defines structure (`CREATE`, `ALTER`, `DROP`). DML changes rows (`INSERT`, `UPDATE`, `DELETE`, `MERGE`). DCL manages permissions (`GRANT`, `REVOKE`). TCL manages transactions (`BEGIN`, `COMMIT`, `ROLLBACK`, `SAVEPOINT`). `SELECT` is either placed in its own category, DQL, or counted as DML.

</details>

<details>
<summary><strong>3. Is <code>TRUNCATE</code> DDL or DML?</strong></summary>

It is usually classed as DDL. It empties a table by replacing its storage instead of deleting rows one at a time, and in Oracle and MySQL it commits implicitly, as other DDL does. PostgreSQL blurs the line: `TRUNCATE` can be rolled back and has its own type of trigger, but it takes the strongest table lock, as many DDL statements do.

</details>

<details>
<summary><strong>4. Can you roll back a <code>CREATE TABLE</code> or <code>DROP TABLE</code>?</strong></summary>

In PostgreSQL, SQL Server and SQLite, yes, if it ran inside a transaction that has not been committed. In MySQL and Oracle, no, because DDL commits implicitly. This matters for schema migrations: in PostgreSQL, a migration that fails halfway can usually be undone completely.

</details>

<details>
<summary><strong>5. What is the difference between <code>'name'</code> and <code>"name"</code>?</strong></summary>

In standard SQL and PostgreSQL, single quotes enclose a text value, and double quotes enclose an identifier such as a column name. A double-quoted identifier is also case-sensitive. MySQL differs by default: it treats both as text and uses backticks for identifiers.

</details>

## Exercises

**1.** Give the category of each statement: `REVOKE`, `ALTER TABLE`, `MERGE`, `SAVEPOINT`, `SELECT`, `DROP INDEX`.

<details>
<summary>Show answer</summary>

`REVOKE` is DCL, `ALTER TABLE` is DDL, `MERGE` is DML, `SAVEPOINT` is TCL, `SELECT` is DQL (or DML in some books), and `DROP INDEX` is DDL.

</details>

**2.** Predict what each expression returns, then run them: `SELECT 'price'`, `SELECT "price" FROM books LIMIT 1`, `SELECT PRICE FROM Books LIMIT 1`.

<details>
<summary>Show answer</summary>

The first returns the text `price`, because it is a literal and needs no table. The second and third both return a book's price. `"price"` is a quoted identifier that matches the real, lower-case column name, and the unquoted `PRICE` is folded to `price`.

</details>

**3.** Write this Java as a single SQL query:

```java
record NameAndCity(String firstName, String city) {}

List<NameAndCity> cities = new ArrayList<>();
for (Customer c : customers) {
    if (!c.joinedOn().isBefore(LocalDate.of(2025, 4, 1))) {
        cities.add(new NameAndCity(c.firstName(), c.city()));
    }
}
```

<details>
<summary>Show answer</summary>

```sql
SELECT first_name, city
FROM customers
WHERE joined_on >= '2025-04-01'
ORDER BY customer_id;
```

```text
 first_name |  city
------------+--------
 Grace      | London
 Hiro       | Tokyo
 Isabel     | Lisbon
 Jack       |
(4 rows)
```

The loop becomes `FROM`, the condition becomes `WHERE`, and the values collected become the `SELECT` list. The `ORDER BY` is there because SQL does not promise any order without it. Jack's city is `NULL`, which `psql` displays as an empty space.

</details>

## Summary

- SQL is declarative: describe the set of rows you want, and the planner decides how to get it.
- Queries read tables and return tables, so they can be combined.
- Commands fall into DQL, DML, DDL, DCL and TCL. In PostgreSQL most DDL can be rolled back.
- Single quotes are for values and double quotes are for names.
- Unquoted names are folded to lower case, so use `snake_case` and avoid quoting names.

---

Previous: [Databases and Database Management Systems](01-databases-and-dbms.md) | [Module 1 contents](README.md) | Next: [Environment Setup](03-environment-setup.md)
