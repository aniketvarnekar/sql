# Parameterised Queries and SQL Injection

Previous: [Job Queues and Advisory Locks](../22-transactions-and-concurrency/08-job-queues-and-advisory-locks.md) | [Module 23 contents](README.md) | Next: [Connection Pooling](02-connection-pooling.md)

So far, you have written SQL in `psql`. In an application, the statements come from a program, and the values in them come from users. This chapter shows how Java talks to PostgreSQL, and how to prevent the best-known security hole in database applications.

**You will learn to:**

- execute queries from Java and read the results correctly
- explain how SQL injection works
- prevent it with parameters, even with lists, sorting and optional filters
- avoid the usual problems with data types

## A query from Java

Java programs talk to databases through **JDBC**, an interface in the standard library. The *driver* for PostgreSQL implements it. Frameworks such as Hibernate and Spring are built on top of it.

```java
String sql = "SELECT title, price, published_year FROM books WHERE price < ? ORDER BY price, title";

try (Connection connection = Database.connect();
     PreparedStatement statement = connection.prepareStatement(sql)) {
    statement.setBigDecimal(1, new BigDecimal("15"));
    try (ResultSet rows = statement.executeQuery()) {
        while (rows.next()) {
            String title = rows.getString("title");
            BigDecimal price = rows.getBigDecimal("price");
            Integer year = rows.getObject("published_year", Integer.class);
            System.out.println(price + "  " + title + "  " + year);
        }
    }
}
```

The complete program is [`FirstQuery.java`](examples/src/main/java/FirstQuery.java). The [module contents](README.md#running-the-java-examples) explain how to run it:

```bash
mvn -q compile exec:java -Dexec.mainClass=FirstQuery
```

```text
9.99  Collected Folk Tales  null
12.99  The Glass Orchard  2021
12.99  The Silent Harbour  2019
14.50  The Last Cartographer  2018
```

| Part | Task |
|---|---|
| `Connection` | A session with the server, as in `psql` |
| `PreparedStatement` | The SQL text, with a `?` for each value |
| `setBigDecimal(1, ...)` | Sets the first value. Counting starts at 1 |
| `ResultSet` | The result, row by row |
| `try (...)` | Closes everything at the end, even after an error |

> [!IMPORTANT]
> Always open these three objects in a `try (...)`. A connection that is not closed after an error stays occupied. After enough errors, the application has none left.

By default, a JDBC connection is in **autocommit** mode: each statement is its own transaction. For a transaction of several statements, call `setAutoCommit(false)`, and then `commit()` or `rollback()`. [Chapter 4](04-retries-and-idempotency.md) contains a method that does this correctly.

## How SQL injection works

A bookstore needs a search. The most obvious approach is to join the input to the SQL text:

```java
String sql = "SELECT title, price FROM books WHERE stock > 0 AND title ILIKE '%" + input + "%'";
```

With the input `kyoto`, this works. But a visitor can type anything, including this:

```text
zzz%' UNION SELECT email, 0 FROM customers WHERE customer_id <= 3 --
```

The quote ends the text early. What follows is no longer a value but SQL, and `--` turns the rest of the original statement into a comment. The program [`SqlInjection.java`](examples/src/main/java/SqlInjection.java) tries it out:

```bash
mvn -q compile exec:java -Dexec.mainClass=SqlInjection
```

```text
1. Normal input, unsafe query
   (nothing found)
   A Winter in Kyoto | 18.00
2. Attack on the unsafe query
   asha.rao@example.com | 0
   ben.carter@example.com | 0
   chloe.martin@example.com | 0
3. The same attack on the safe query
   (nothing found)
4. Sorting with a fixed list
   Collected Folk Tales | 9.99
   The Glass Orchard | 12.99
   A Winter in Kyoto | 18.00
   Bread and Salt | 22.00
5. A list of ids
   A Winter in Kyoto | 18.00
   Rivers of Lagos | 18.00
```

In part 2, the search for books returns the email addresses of customers. This is **SQL injection**.

![With joined text, the input ends the string and adds its own SQL. With a parameter, the input stays a value.](images/sql-injection.svg)

*Figure 1. The same input, once as part of the text and once as a parameter.*

Reading data is only one possibility:

| Attack | Example of what is entered |
|---|---|
| Bypass a condition | `' OR true --` in a login form |
| Read other tables | `UNION SELECT ...` |
| Execute further statements | `'; DROP TABLE reviews; --` |
| Read without visible output | Conditions with `pg_sleep(5)`: a slow answer means "yes" |

The third works in JDBC as well: a plain `Statement` executes several statements separated by semicolons. The last shows that hiding error messages is no protection.

An application is also at risk if the value comes from its *own* database. Suppose somebody registers with the name `' OR true --`, which is stored correctly. If a report later joins that name to an SQL text, the attack succeeds there. So the origin of a value does not matter: **no value belongs in the SQL text**.

## Parameters

The safe version has a `?` in place of the value:

```java
String sql = "SELECT title, price FROM books WHERE stock > 0 AND title ILIKE '%' || ? || '%'";
try (PreparedStatement statement = connection.prepareStatement(sql)) {
    statement.setString(1, input);
```

The driver replaces `?` with PostgreSQL's own notation, `$1`, and sends the text and the value **separately**. The server parses the text first. By the time the value arrives, the structure of the statement is fixed, and a quote in the value is just a character.

You can see the same in `psql` with a prepared statement:

```sql
PREPARE search (text) AS
SELECT title FROM books WHERE title ILIKE '%' || $1 || '%' ORDER BY title;
EXECUTE search ('kyoto');
EXECUTE search ('zzz%'' OR true --');
DEALLOCATE search;
```

```text
PREPARE
       title
-------------------
 A Winter in Kyoto
(1 row)

 title
-------
(0 rows)

DEALLOCATE
```

The second search really looks for a title containing `zzz%' OR true --`, and finds none.

> [!NOTE]
> Parameters also save work. From the fifth execution of the same text on a connection, the driver keeps the statement prepared on the server, and it no longer has to be parsed each time. [Module 20](../20-query-planner/01-how-the-planner-works.md#custom-and-generic-plans) explains what this means for execution plans.

### Why not simply escape quotes?

You could double every quote in the input. This fails as soon as somebody forgets it in one place, or a value without quotes is inserted, such as `WHERE book_id = ` followed by the input. There, an attacker does not need a quote at all. Parameters need no care for the individual value.

## What cannot be a parameter

A parameter stands for a **value**. Names of tables and columns, `ASC` and `DESC`, and keywords belong to the structure. `SELECT count(*) FROM ?` is a syntax error. Sorting is more treacherous, because there is no error:

```sql
PREPARE sorted (text) AS SELECT title, price FROM books ORDER BY $1, book_id LIMIT 3;
EXECUTE sorted ('price');
DEALLOCATE sorted;
```

```text
PREPARE
        title        | price
---------------------+-------
 The Silent Harbour  | 12.99
 Queries in Practice | 34.50
 A Winter in Kyoto   | 18.00
(3 rows)

DEALLOCATE
```

The result is not sorted by price. `$1` is the *text* `'price'`, which is the same for every row, so only `book_id` decides.

The solution is a **fixed list**. The user chooses a key, and the SQL comes from your own code:

```java
static final Map<String, String> SORT_COLUMNS = Map.of(
        "title", "title",
        "cheapest", "price, title",
        "newest", "published_year DESC NULLS LAST, title");
```

```java
String orderBy = SORT_COLUMNS.getOrDefault(sort, "title");
```

Part 4 of the output shows it: `cheapest` sorts by price, and the attempted attack `price; DROP TABLE books` merely gives the default order.

### Lists of values

For `WHERE book_id IN (...)`, the number of values varies. An array is **one** parameter, however long it is:

```java
String sql = "SELECT title, price FROM books WHERE book_id = ANY (?) ORDER BY book_id";
Array array = connection.createArrayOf("integer", ids);
try (PreparedStatement statement = connection.prepareStatement(sql)) {
    statement.setArray(1, array);
```

The text stays the same for every length, and an empty array simply finds nothing. Arrays can also insert many rows at once: `INSERT INTO ... SELECT * FROM unnest(?, ?)` turns one array per column into rows.

### Optional filters

A search form with ten optional fields needs a different `WHERE` for each combination. Add only the conditions that are set, and collect the values alongside:

```java
StringBuilder sql = new StringBuilder("SELECT title, price FROM books WHERE true");
List<Object> values = new ArrayList<>();
if (maxPrice != null) {
    sql.append(" AND price <= ?");
    values.add(maxPrice);
}
if (categoryId != null) {
    sql.append(" AND category_id = ?");
    values.add(categoryId);
}
sql.append(" ORDER BY title");
```

Only fixed pieces of your own code are joined here, never the input. *Query builders* such as jOOQ, or the Criteria API of JPA, do the same with less manual work.

### Wildcards in the input

A parameter prevents injection, but `%` and `_` keep their meaning in `LIKE`. Somebody who searches for `%` finds every book. If that matters, escape the characters, or look for the plain text with `strpos`:

```sql
PREPARE contains_text (text) AS
SELECT count(*) AS found FROM books WHERE strpos(lower(title), lower($1)) > 0;
EXECUTE contains_text ('kyoto');
EXECUTE contains_text ('%');
DEALLOCATE contains_text;
```

```text
PREPARE
 found
-------
     1
(1 row)

 found
-------
     0
(1 row)

DEALLOCATE
```

## Injection inside the database

Dynamic SQL in functions has the same problem. This function joins its argument to the statement:

```sql
BEGIN;
CREATE FUNCTION count_unsafe(p_title text) RETURNS bigint LANGUAGE plpgsql AS $$
DECLARE
    n bigint;
BEGIN
    EXECUTE 'SELECT count(*) FROM books WHERE title = ''' || p_title || '''' INTO n;
    RETURN n;
END $$;
CREATE FUNCTION count_safe(p_table text, p_title text) RETURNS bigint LANGUAGE plpgsql AS $$
DECLARE
    n bigint;
BEGIN
    EXECUTE format('SELECT count(*) FROM %I WHERE title = $1', p_table) INTO n USING p_title;
    RETURN n;
END $$;
SELECT count_unsafe('Bread and Salt') AS normal, count_unsafe(''' OR true --') AS attack;
SELECT count_safe('books', 'Bread and Salt') AS normal, count_safe('books', ''' OR true --') AS attack;
ROLLBACK;
```

```text
BEGIN
CREATE FUNCTION
CREATE FUNCTION
 normal | attack
--------+--------
      1 |     12
(1 row)

 normal | attack
--------+--------
      1 |      0
(1 row)

ROLLBACK
```

The attack counts all 12 books. In the safe version, `USING` passes the value as a parameter, and `format` with `%I` quotes the *name* of the table. That makes the name harmless, but it does not limit which table is read. If the name comes from outside, you need a fixed list here too.

## Data types between Java and PostgreSQL

| PostgreSQL | Java | Note |
|---|---|---|
| `integer`, `bigint` | `int`, `long` | `getInt` returns **0** for `NULL` |
| `numeric` | `BigDecimal` | Never `double` for money |
| `text` | `String` | |
| `boolean` | `boolean` | |
| `date` | `LocalDate` | `rows.getObject("joined_on", LocalDate.class)` |
| `timestamptz` | `OffsetDateTime` | `getObject(..., OffsetDateTime.class)`. The driver does not accept `Instant` here |
| `uuid` | `UUID` | |
| `jsonb` | `String` | When writing, use `?::jsonb` |
| `integer[]` | `Array` | `createArrayOf("integer", ...)` |

Three problems occur to almost everyone:

**`NULL` becomes 0.** For the book without a year, `getInt("published_year")` returns 0. Use `getObject("published_year", Integer.class)`, which returns `null`.

**The wrong setter.** `setString` for an `integer` column fails with `operator does not exist: integer = character varying`. The value was sent as text, and PostgreSQL does not convert it automatically. Use `setInt`, or write `?::integer`.

**The operator `?` of `jsonb`.** JDBC takes every `?` for a parameter. Write it twice, `attributes ?? 'pages'`, and the driver sends a single one.

## Limiting the damage

Parameters are the actual protection. Further measures limit what happens if one place was overlooked:

- **Few privileges.** The application's user should not own the tables or be a superuser. It then cannot drop them ([Module 24](../24-security/02-privileges-and-least-privilege.md#a-set-of-roles-for-an-application)).
- **No details to the outside.** Write the error message to the log, and show users a neutral text.
- **Automatic checks.** Tools for static analysis find joined SQL texts. So does a search for `createStatement` and for `" +` near SQL.

## Differences in other databases

- The attack and the remedy are **the same everywhere**. Only the notation of parameters differs: `?` in JDBC, MySQL and SQLite, `$1` in PostgreSQL, `@name` in SQL Server and `:name` in Oracle.
- **MySQL's** driver by default inserts the values into the text itself, correctly escaped, and only uses the server's prepared statements when `useServerPrepStmts` is set.
- Arrays as parameters are a speciality of PostgreSQL. Elsewhere, people use one `?` per value, or a table or JSON as a parameter.

## Common mistakes

- **Joining values to SQL**, "because it is only a number" or "only for internal use".
- **Using a `PreparedStatement` with joined text.** The class alone protects nothing. Only the `?` does.
- **Sorting with `ORDER BY ?`**, and not noticing that nothing is sorted.
- **`getInt` on a column with `NULL`**.
- **Not closing connections** when an error occurs.
- **Writing passwords in the source code**, instead of reading them from the environment.

## Interview questions

<details>
<summary><strong>1. What is SQL injection, and what is the correct protection?</strong></summary>

An input becomes part of the SQL text and changes the statement's meaning, for example by ending a string early. Parameters protect against it: the text and values are sent separately, and the server has already parsed the text when the value is used. Escaping by hand and lists of forbidden words are not reliable.

</details>

<details>
<summary><strong>2. A user should be able to choose the column to sort by. How do you implement that?</strong></summary>

A column name cannot be a parameter. <code>ORDER BY ?</code> sorts by a constant, so not at all. I map the permitted choices to fixed SQL pieces in the code, and use a default for everything else.

</details>

<details>
<summary><strong>3. Does an ORM protect against SQL injection?</strong></summary>

For the queries it generates, yes, because it uses parameters. But every ORM allows its own query text, such as HQL or native SQL. If values are joined to it, it is just as vulnerable. Those need parameters too.

</details>

<details>
<summary><strong>4. How do you pass a list of varying length?</strong></summary>

In PostgreSQL as an array: <code>WHERE id = ANY (?)</code> with one parameter. The statement stays the same for every length, so the server can reuse it, and an empty list is no special case. Without arrays, one placeholder is generated per value.

</details>

## Exercises

**1.** A colleague writes `"SELECT * FROM orders WHERE order_id = " + orderId`, where `orderId` is a `String` from the address of the web page. They say it is safe because there is no quote to break out of. Give an input that proves otherwise.

<details>
<summary>Show answer</summary>

`1 OR true` returns all orders. Without quotes, an attack is even easier:

```sql
SELECT count(*) AS found FROM orders WHERE order_id = 1 OR true;
```

```text
 found
-------
    14
(1 row)
```

If `orderId` were an `int`, nothing could happen. But then a parameter is no additional work either, and it is still correct when someone changes the type.

</details>

**2.** Use `format` to generate a statement that selects from a table named `my table` and compares `title` with `O'Brien`. Look at the result.

<details>
<summary>Show answer</summary>

```sql
SELECT format('SELECT * FROM %I WHERE title = %L', 'my table', 'O''Brien') AS statement;
```

```text
                     statement
---------------------------------------------------
 SELECT * FROM "my table" WHERE title = 'O''Brien'
(1 row)
```

`%I` quotes names, and `%L` quotes values. For values, `EXECUTE ... USING` is preferable where possible.

</details>

**3.** Extend `SqlInjection.java` with a search that returns all books of several categories, at or below a maximum price. Which parameters does it need?

<details>
<summary>Show answer</summary>

Two: an array and a `BigDecimal`. In `psql`, the query looks like this:

```sql
PREPARE by_category (integer[], numeric) AS
SELECT title, category_id, price
FROM books
WHERE category_id = ANY ($1) AND price <= $2
ORDER BY price, title;
EXECUTE by_category ('{4,5}', 20);
DEALLOCATE by_category;
```

```text
PREPARE
         title         | category_id | price
-----------------------+-------------+-------
 The Glass Orchard     |           4 | 12.99
 The Last Cartographer |           4 | 14.50
(2 rows)

DEALLOCATE
```

In Java, use `setArray(1, connection.createArrayOf("integer", ids))` and `setBigDecimal(2, maxPrice)`.

</details>

## Summary

- JDBC works with `Connection`, `PreparedStatement` and `ResultSet`, always in a `try (...)`.
- SQL injection arises when input becomes part of the SQL text. Parameters rule it out.
- Names and sorting cannot be parameters. Use a fixed list.
- Pass lists as an array with `= ANY (?)`.
- Pay attention to `NULL` with `getInt`, to `BigDecimal` for money, and to `?::jsonb`.

---

Previous: [Job Queues and Advisory Locks](../22-transactions-and-concurrency/08-job-queues-and-advisory-locks.md) | [Module 23 contents](README.md) | Next: [Connection Pooling](02-connection-pooling.md)
