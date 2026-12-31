# ORMs and the N+1 Problem

Previous: [Connection Pooling](02-connection-pooling.md) | [Module 23 contents](README.md) | Next: [Retries and Idempotency](04-retries-and-idempotency.md)

An ORM (*object-relational mapper*) turns rows into objects and changes to objects into SQL. In Java, this is usually Hibernate, behind the standard interface JPA. It saves a lot of work, and hides the SQL so well that slow pages often go unnoticed for a long time. Anyone who knows SQL has a great advantage here.

**You will learn to:**

- explain what an ORM does, and when it executes SQL
- recognise the N+1 problem, and solve it in several ways
- write and read many rows efficiently
- avoid lost updates and other traps

## What an ORM does

A class is mapped to a table, and a field to a column:

```java
@Entity(name = "Customer")
@Table(name = "customers")
static class Customer {
    @Id
    @Column(name = "customer_id")
    Integer id;

    @Column(name = "first_name")
    String firstName;

    @OneToMany(mappedBy = "customer")
    List<Order> orders;
}
```

The `Session` (in JPA, the `EntityManager`) remembers every object it has loaded. At the end of the transaction, it compares them with their original state and writes the differences. This is called *dirty checking*. No `save()` is needed: changing a field is enough.

| Advantage | Price |
|---|---|
| Less repetitive code | You no longer see the SQL |
| Objects refer to each other, like `order.customer` | Accessing a field can execute a query |
| Changes are recorded automatically | The entire row is loaded, even if you need two columns |
| Parameters are used throughout | Reports and special features of PostgreSQL are cumbersome |

## The N+1 problem

This method counts the orders of all customers:

```java
static long total(List<Customer> customers) {
    long orders = 0;
    for (Customer customer : customers) {
        orders += customer.orders.size();
    }
    return orders;
}
```

It looks like a loop in memory. But `orders` is loaded *lazily*, only on first access. So each pass executes a query:

```mermaid
sequenceDiagram
    participant J as Java
    participant D as PostgreSQL
    J->>D: SELECT ... FROM customers
    D-->>J: 10 customers
    J->>D: SELECT ... FROM orders WHERE customer_id = 1
    D-->>J: orders of customer 1
    J->>D: SELECT ... FROM orders WHERE customer_id = 2
    D-->>J: orders of customer 2
    Note over J,D: ... and 8 more
```

One query for the list, and N for the N entries: hence **N+1**. The program [`NPlusOne.java`](examples/src/main/java/NPlusOne.java) counts the statements, once for the naive version and for three remedies:

```bash
mvn -q compile exec:java -Dexec.mainClass=NPlusOne
```

```text
Lazy loading in a loop          11 statements, 12 orders
join fetch                       1 statements, 12 orders
Projection to a record           1 statements, 12 orders
Lazy loading with batch size 50  2 statements, 12 orders
```

With ten customers, nobody notices. I loaded 1,000 orders with the email address of each customer from the large tables, using plain JDBC:

| | Statements | Time |
|---|---|---|
| One query per order | 1,001 | about 540 ms |
| One query with a join | 1 | about 5 ms |

No single one of these queries is slow. Each takes well under a millisecond. The time is spent on the way there and back, which takes about 0.5 ms here, on the same computer. If the database is in another data centre with 2 ms, it is over two seconds.

> [!IMPORTANT]
> An index does not help against N+1, because every single query already uses one. You only see the problem if you look at the **number** of statements.

### Remedies

**Load it together.** `join fetch` creates a join and fills the list:

```java
count(factory, "join fetch", session -> total(
        session.createSelectionQuery(
                "from Customer c left join fetch c.orders order by c.id", Customer.class).getResultList()));
```

**Load in groups.** With `hibernate.default_batch_fetch_size`, Hibernate loads the lists of up to 50 customers at once, instead of one. The code stays the same, and from N+1 it becomes N/50+1. As a general precaution, this is a very good setting.

**Load only what is needed.** For a list or a report, you often do not need any entities, but only a few values. A *projection* returns simple records:

```java
record CustomerSummary(String firstName, long orders) {}
```

```java
"select c.firstName, count(o) from Customer c left join c.orders o group by c.id, c.firstName",
```

Here, the database does the counting, and only ten small rows travel over the network.

| Situation | Recommendation |
|---|---|
| Show a list or report | Projection |
| Change an object together with its children | `join fetch` |
| Two or more lists per object | `join fetch` for one, batches for the other |
| As a precaution everywhere | `default_batch_fetch_size` |

### Two lists at once

If you join a customer's orders *and* reviews in one query, each order appears with each review. Ten orders and ten reviews become 100 rows. This is the [multiplication from joins](../07-joins/07-join-pitfalls-and-row-multiplication.md) again. Hibernate refuses this for two lists, with a `MultipleBagFetchException`. Changing the type from `List` to `Set` makes the message disappear, but not the 100 rows.

In SQL, you can build nested results directly, with one query and without multiplication:

```sql
SELECT o.order_id, o.status,
       (SELECT jsonb_agg(jsonb_build_object('title', b.title, 'quantity', oi.quantity) ORDER BY b.title)
        FROM order_items AS oi
        JOIN books AS b USING (book_id)
        WHERE oi.order_id = o.order_id) AS items
FROM orders AS o
WHERE o.order_id <= 3
ORDER BY o.order_id;
```

```text
 order_id |  status   |                                               items
----------+-----------+---------------------------------------------------------------------------------------------------
        1 | delivered | [{"title": "Queries in Practice", "quantity": 1}, {"title": "The Silent Harbour", "quantity": 1}]
        2 | delivered | [{"title": "Designing Small Systems", "quantity": 1}]
        3 | delivered | [{"title": "The Glass Orchard", "quantity": 2}]
(3 rows)
```

### How to find it

- **In a test:** count the statements, as the example does with `getStatistics().getPrepareStatementCount()`. A test that fails with more than three statements prevents the problem from coming back.
- **In development:** log the SQL. When the same statement appears twenty times in a row, you have found it.
- **In production:** `pg_stat_statements` ([Module 21](../21-query-tuning/01-finding-slow-queries.md)). A short query with an enormous number of `calls` is typical.

> [!WARNING]
> The setting `FetchType.EAGER` on the relationship is not a remedy. It always loads the data, even where nobody needs it, and with queries it often leads to N+1 all the same. Leave relationships `LAZY`, and decide for each query. Note that `@ManyToOne` is `EAGER` by default.

Lazy loading needs an open session. Afterwards, there is a `LazyInitializationException`. Spring Boot avoids it by default by keeping the session open until the web page has been created (*open session in view*). The exception is gone, but N+1 now also arises in the page's template, and the connection can stay occupied for longer. Many teams switch this off with `spring.jpa.open-in-view=false`.

## Writing many rows

The same principle applies to writing: the way there and back is what costs time. [`BatchInsert.java`](examples/src/main/java/BatchInsert.java) inserts 10,000 rows in four ways, each in one transaction:

| Method | Time |
|---|---|
| One `executeUpdate()` per row | about 4,800 ms |
| JDBC batch: `addBatch()`, `executeBatch()` every 1,000 rows | 60 to 100 ms |
| The same with `reWriteBatchedInserts=true` in the URL | 20 to 30 ms |
| `COPY` through the driver | about 7 ms |

With the third method, the driver combines the individual statements into `INSERT`s with several rows. Only a parameter in the URL has to be added.

Hibernate does not send batches by default. Set `hibernate.jdbc.batch_size`, for example to 50. It does not work with `GenerationType.IDENTITY`, because Hibernate then needs the generated number after every single row. `GenerationType.SEQUENCE` does not have this restriction.

To change many rows according to a rule, do not load them at all. One statement is enough:

```java
session.createMutationQuery("update Book b set b.price = b.price * 1.05 where b.category.id = 5").executeUpdate();
```

Objects that are already loaded do not notice this change.

## Reading many rows

By default, the PostgreSQL driver loads the **entire** result into memory before you see the first row. For a million orders, this took 210 MB in my test, and 0.4 seconds until the first row. With a *cursor*, it fetches only a part at a time:

```java
connection.setAutoCommit(false);
try (PreparedStatement statement = connection.prepareStatement("SELECT order_id, total FROM large.orders")) {
    statement.setFetchSize(1_000);
```

```bash
mvn -q compile exec:java -Dexec.mainClass=LargeResult
```

```text
1000000 rows, total 102495115.00
```

The first row now arrived after 2 ms, and the memory needed was under 1 MB. Both `setAutoCommit(false)` and `setFetchSize` are required. In autocommit mode, the driver silently ignores the fetch size, because a cursor only lives as long as its transaction.

The price is a long transaction, with [all its consequences](../22-transactions-and-concurrency/02-transactions-and-savepoints.md). For work that takes minutes, [keyset batches](../04-query-fundamentals/06-limit-offset-and-keyset-pagination.md) with short transactions are better.

## Lost updates with an ORM

An ORM's normal way of working is exactly the pattern that [Module 22](../22-transactions-and-concurrency/04-read-anomalies-and-write-skew.md) warns about: load, change in Java, write. For a change of the balance, Hibernate executes:

```text
select ... from lab.accounts where account_id=?
update lab.accounts set balance=?,owner=? where account_id=?
```

The new balance was calculated in Java. If another transaction changed it in the meantime, that change is lost. In addition, the statement sets **all** columns, including `owner`, and so also overwrites changes to other fields. (`@DynamicUpdate` limits it to the changed ones.)

The usual remedy is a version column:

```java
@Version
int version;
```

Hibernate then adds it to the condition, `where id=? and version=?`. If nobody else has changed the row, the statement matches it and increases the version. If somebody has, it matches no row, and Hibernate throws an `OptimisticLockException`. The application must repeat the transaction, or tell the user. Every important entity should have such a field.

For counters and balances, a direct statement is simpler: `update ... set balance = balance - ? where ...`.

## When SQL is the better choice

It is not a decision for or against an ORM. Most applications use both:

| ORM | SQL |
|---|---|
| Create, change and delete individual objects | Reports, aggregation, window functions |
| Forms and simple lists | `INSERT ... ON CONFLICT`, `SKIP LOCKED`, `jsonb` |
| Business rules on objects | Changes to many rows |

Hibernate executes SQL with `createNativeQuery`. Alternatives that are closer to SQL are jOOQ, Jdbi, MyBatis and Spring's `JdbcClient`. With all of them, you decide for yourself which statement is executed.

Do not have the tables created by the ORM in production (`hibernate.hbm2ddl.auto=update`). It does not know about renamed columns, large tables or locks. [Versioned migrations](../14-schema-migrations/01-versioned-migrations.md) are the right place for that. `validate` is useful, because it only checks whether the classes and tables match.

## Differences in other databases

- The **N+1 problem** is independent of the database. SQLite is the exception: it runs within the program, so there is no way there and back, and many small queries are not a problem.
- Other languages have the same remedies under different names: `select_related` and `prefetch_related` in Django, `includes` in Rails, `Include` in Entity Framework.
- **MySQL's** driver also loads everything into memory by default. Its option for combined inserts is called `rewriteBatchedStatements`.
- **Oracle** always reads in portions, but by default in portions of only 10 rows.

## Common mistakes

- **Accessing relationships in a loop** without checking the number of statements.
- **Setting everything to `EAGER`.**
- **Testing with ten rows**, and only discovering N+1 in production.
- **Inserting rows individually**, instead of as a batch.
- **Setting a fetch size without switching off autocommit.**
- **Omitting `@Version`**, and thereby losing updates unnoticed.
- **Loading entities for a list** that only shows two columns.

## Interview questions

<details>
<summary><strong>1. What is the N+1 problem, and how do you solve it?</strong></summary>

A query loads N objects, and then one more query runs for each of them, for example when accessing a lazily loaded relationship in a loop. The time is lost on the many round trips. Remedies are a join (<code>join fetch</code>), loading in groups with <code>IN</code> or an array, or a projection that returns only the values needed. I find it by counting statements.

</details>

<details>
<summary><strong>2. Why does an index not help against N+1?</strong></summary>

Because the individual queries are already fast. The time is spent on the network, in the driver and on parsing, multiplied by N. Only fewer queries help.

</details>

<details>
<summary><strong>3. Why does a Java program run out of memory with a simple SELECT, and what do you do?</strong></summary>

The PostgreSQL driver loads the entire result by default. With autocommit switched off and <code>setFetchSize</code>, it uses a cursor and fetches parts. Alternatively, I work through the table in keyset batches, which avoids a long transaction. Often it is even better to calculate in the database.

</details>

<details>
<summary><strong>4. How does optimistic locking with a version column work?</strong></summary>

The version is read along with the row. The <code>UPDATE</code> has <code>WHERE id = ? AND version = ?</code> and increases the version. If no row is affected, someone else has changed it in the meantime. The application then repeats the process or reports the conflict. No lock is held while the user thinks.

</details>

## Exercises

**1.** A page shows 20 books, and for each its authors and the average rating. The naive version loads the authors and ratings separately for each book. How many statements are there? Write one query that returns everything.

<details>
<summary>Show answer</summary>

1 + 20 + 20 = 41 statements. As one query, shown here for three books:

```sql
SELECT b.title,
       (SELECT string_agg(a.name, ', ' ORDER BY a.name)
        FROM book_authors AS ba JOIN authors AS a USING (author_id)
        WHERE ba.book_id = b.book_id) AS authors,
       (SELECT round(avg(r.rating), 1) FROM reviews AS r WHERE r.book_id = b.book_id) AS rating
FROM books AS b
ORDER BY b.book_id
LIMIT 3;
```

```text
        title        |   authors   | rating
---------------------+-------------+--------
 The Silent Harbour  | Meera Nair  |    4.0
 Queries in Practice | Thomas Reed |    4.3
 A Winter in Kyoto   | Kenji Mori  |    3.0
(3 rows)
```

Subqueries avoid the multiplication that two joins would cause.

</details>

**2.** The way to the database and back takes 1 ms. A page executes 300 statements of 0.1 ms each. How long does it take? What is the best possible result with a faster database server?

<details>
<summary>Show answer</summary>

300 × 1.1 ms = 330 ms. Even with an infinitely fast server, 300 ms remain, because they are spent on the network. With three statements, it would be just over 3 ms.

</details>

**3.** Simulate optimistic locking with a temporary table: read version 1, and execute the same `UPDATE` twice. What does the second report?

<details>
<summary>Show answer</summary>

```sql
BEGIN;
CREATE TEMP TABLE pages (page_id integer PRIMARY KEY, content text, version integer);
INSERT INTO pages VALUES (1, 'old', 1);
UPDATE pages SET content = 'from Amira', version = version + 1 WHERE page_id = 1 AND version = 1;
UPDATE pages SET content = 'from Ben', version = version + 1 WHERE page_id = 1 AND version = 1;
SELECT * FROM pages;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 1
UPDATE 1
UPDATE 0
 page_id |  content   | version
---------+------------+---------
       1 | from Amira |       2
(1 row)

ROLLBACK
```

`UPDATE 0`: the version is now 2, so the condition no longer matches. In Java, `executeUpdate()` returns this 0, and the program must react to it.

</details>

## Summary

- An ORM executes SQL when you access fields. Know which, and how many.
- N+1 means one query per object. Solve it with a join, batches or a projection, and count the statements in tests.
- Write in batches or with `COPY`. Read large results with a fetch size and without autocommit.
- `@Version` prevents lost updates.
- Use SQL directly for reports, bulk changes and PostgreSQL's special features.

---

Previous: [Connection Pooling](02-connection-pooling.md) | [Module 23 contents](README.md) | Next: [Retries and Idempotency](04-retries-and-idempotency.md)
