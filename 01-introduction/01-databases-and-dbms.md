# Databases and Database Management Systems

[Module 1 contents](README.md) | Next: [SQL and Command Categories](02-sql-and-command-categories.md)

Most programs need to remember things after they stop running. This chapter explains why ordinary files stop being enough for that, what a database management system adds, and where relational databases fit among the alternatives.

**You will learn to:**

- explain which problems a database management system solves, and how
- use the terms *database*, *DBMS*, *server* and *client* correctly
- tell transactional work from analytical work, and row storage from column storage
- judge when a relational database is a good choice, and when it is not

## The problem with files

Suppose you are building an online bookstore. The simplest way to store stock levels is a JSON file:

```java
void sell(String bookId, int quantity) throws IOException {
    Path file = Path.of("stock.json");
    Map<String, Integer> stock = readJson(Files.readString(file));
    stock.merge(bookId, -quantity, Integer::sum);
    Files.writeString(file, writeJson(stock));
}
```

This works on your laptop. In production it fails in several ways.

**Two sales at once lose data.** Both processes read the file before either writes it back:

```mermaid
sequenceDiagram
    participant A as Process A
    participant F as stock.json
    participant B as Process B
    A->>F: read (stock is 10)
    B->>F: read (stock is 10)
    A->>F: write 9
    B->>F: write 9
    Note over F: Two books sold,<br/>but stock fell by one
```

This is called a **lost update**. It does not raise an error, and it appears only under load, so it is hard to find.

**A crash can destroy the file.** `Files.writeString` empties the file first. If the process stops before everything is written, the old data is gone and the new data is incomplete.

**Nothing checks the data.** The function will happily store a stock level of -3, or a sale of a book that does not exist.

**Every question needs a program.** "Which books sold best in June?" means writing a new loop, and that loop reads the whole file even if the answer needs only a few entries.

You could fix each of these with file locks, temporary files, validation code and hand-made indexes. By the end you would have written a small, unreliable database.

## What a DBMS provides

A **database** is an organised collection of data. A **database management system** (DBMS) is the software that stores it, controls access to it and answers questions about it. PostgreSQL, MySQL, Oracle and SQLite are all DBMSs. In conversation people call both of these "the database", and the meaning is usually clear from context.

| Problem with files | What a DBMS does about it | Covered in |
|---|---|---|
| Simultaneous changes overwrite each other | **Concurrency control** coordinates them | [Module 22](../22-transactions-and-concurrency/README.md) |
| A crash leaves half-written data | **Durability and recovery** use a log to restore a consistent state | [Module 18](../18-storage-internals/06-write-ahead-log-and-checkpoints.md) |
| Related changes can be half done | **Transactions** apply all of them or none | [Module 22](../22-transactions-and-concurrency/02-transactions-and-savepoints.md) |
| Invalid data can be stored | **Constraints** reject it | [Module 11](../11-tables-and-constraints/04-unique-check-and-not-null.md) |
| Every question needs new code | **A query language** describes the answer you want | [Modules 4](../04-query-fundamentals/README.md) to [10](../10-query-patterns/README.md) |
| Searching means reading everything | **Indexes** find rows quickly | [Module 19](../19-indexes/01-b-tree-structure.md) |
| Anyone with the file can read all of it | **Access control** works per user and per table | [Module 24](../24-security/02-privileges-and-least-privilege.md) |

You can see one of these at work already. In this course's sample database, *The Last Cartographer* (book 5) is out of stock. If a program with a bug tries to sell a copy anyway, the database refuses:

```sql
UPDATE books
SET stock = stock - 1
WHERE book_id = 5;
```

```text
ERROR:  new row for relation "books" violates check constraint "books_stock_check"
DETAIL:  Failing row contains (5, The Last Cartographer, 4, 14.50, 2018, -1).
```

The rule "stock cannot be negative" is part of the table's definition. It applies to every program that ever connects, including the ones nobody has written yet. That is the main argument for keeping such rules in the database and not only in application code.

You do not need to run this yet. Setup is in [chapter 3](03-environment-setup.md).

## Clients and servers

Most DBMSs, PostgreSQL included, run as a **server**: a long-running program that owns the data files. Other programs, called **clients**, connect to it over a network connection and send it requests. No client ever opens the data files itself.

```mermaid
flowchart LR
    subgraph clients["Clients"]
        A["Web application"]
        B["psql terminal"]
        C["Reporting tool"]
    end
    subgraph server["PostgreSQL server"]
        S["Checks permissions,<br/>coordinates changes,<br/>runs queries"]
    end
    D[("Data files")]
    A -->|SQL| S
    B -->|SQL| S
    C -->|SQL| S
    S <--> D
```

Because everything passes through one place, the server can order conflicting changes, enforce rules and keep recently used data in memory for everyone.

Some vocabulary you will meet in documentation:

| Term | Meaning in PostgreSQL |
|---|---|
| **Server** or **instance** | One running PostgreSQL, listening on one port (5432 by default) |
| **Cluster** | All the databases managed by one server. It does *not* mean several machines |
| **Database** | A named, separate collection of data. One server can hold many |
| **Schema** | A named group of tables inside a database |
| **Table** | Rows of data that share the same columns |
| **Client** | Any program that connects to the server |

> [!NOTE]
> "Schema" has a second meaning: the overall design of a database, as in "our schema has twelve tables". Both uses are common.

**Embedded databases** are the exception. SQLite is a library that runs inside your program and stores everything in a single file. There is no server to install, which is why it is so common in phones and browsers. In exchange, it allows only one writer at a time per database file.

## What makes a database relational

A **relational** database stores data in tables and connects them by shared values. An order does not contain a copy of the customer's details. It contains the customer's number:

```sql
SELECT order_id, customer_id, status
FROM orders
WHERE order_id IN (1, 2, 3)
ORDER BY order_id;
```

```text
 order_id | customer_id |  status
----------+-------------+-----------
        1 |           1 | delivered
        2 |           2 | delivered
        3 |           1 | delivered
(3 rows)
```

```sql
SELECT customer_id, first_name, city
FROM customers
WHERE customer_id IN (1, 2)
ORDER BY customer_id;
```

```text
 customer_id | first_name |  city
-------------+------------+--------
           1 | Asha       | Mumbai
           2 | Ben        | London
(2 rows)
```

Orders 1 and 3 both belong to customer 1, Asha. The city is stored once, so if Asha moves, one row changes and every order still points to the right person.

The connection is made when you ask a question, not when you store the data. You can therefore ask questions the designer never planned for. This idea comes from Edgar F. Codd, who published it in 1970, and it has outlasted many proposed replacements. [Module 2](../02-relational-model/01-relations-tuples-and-keys.md) covers the model properly.

## Other kinds of database

"NoSQL" is a loose name for databases that use a different model. Each gives something up in order to be better at something else.

| Kind | Stores data as | Good at | Weaker at | Examples |
|---|---|---|---|---|
| **Relational** | Tables linked by keys | Varied questions, strict correctness | Spreading writes over many machines | PostgreSQL, MySQL, SQL Server |
| **Key-value** | One value per key | Very fast lookup by key | Any question not about the key | Redis, DynamoDB |
| **Document** | Nested JSON-like documents | Data read and written as one unit | Relationships between documents | MongoDB, Couchbase |
| **Wide-column** | Rows partitioned by key | Very high write volume | Queries not planned in advance | Cassandra, ScyllaDB |
| **Graph** | Nodes and connections | Following many links | Bulk totals and reports | Neo4j |
| **Columnar** | Tables, stored by column | Totals over billions of rows | Changing single rows | ClickHouse, BigQuery, Snowflake |

The borders are blurred. The columnar systems in the table are relational too, and differ mainly in how they store the data. PostgreSQL stores and indexes JSON documents ([Module 17](../17-json-and-text-search/01-querying-jsonb.md)), and several "NoSQL" systems have added SQL-like languages and transactions. Choose by the work to be done, not by the label.

## Two kinds of work: OLTP and OLAP

Database work falls into two broad patterns.

| | OLTP (online transaction processing) | OLAP (online analytical processing) |
|---|---|---|
| **Typical request** | "Record this order" | "Revenue by category and month for three years" |
| **Rows touched** | A few | Millions |
| **Columns touched** | Most of the row | A few |
| **Mix** | Many small reads and writes | Few, large reads |
| **Users** | Customers, through an application | Analysts and dashboards |
| **What matters** | Response in milliseconds, correctness | Throughput over large data |

The two patterns favour different layouts on disk.

![The same three-book table stored two ways. Row storage keeps each book's values together. Column storage keeps all prices together, so averaging prices reads one block.](images/row-and-column-storage.svg)

*Figure 1. The same table laid out by row and by column.*

**Row storage** keeps all of a row's values together, so reading or writing one order touches one place. **Column storage** keeps each column's values together, so an average over one column skips everything else. Similar values sitting side by side also compress well.

PostgreSQL uses row storage and is built mainly for OLTP. It handles moderate analytical work too, and many companies run both on it for years before adding a separate analytical system.

## When a relational database is the right choice

It is a sensible default when:

- your data has relationships, as most business data does
- being wrong is expensive, as with money, stock or bookings
- you cannot predict every question you will need to ask

Consider something else, usually *in addition*, when:

- you only need temporary data by key, such as sessions or a cache
- you store large files such as images or video. Keep them in object storage and put their location in the database
- one table takes in more writes than a single large machine can handle
- your work is almost entirely analytics over very large data

> [!TIP]
> Start with one relational database, and add a specialised system when you can name the problem it solves. Every extra system must be kept in step with the others, backed up and monitored.

## Why PostgreSQL

PostgreSQL began in 1986 as the POSTGRES research project at the University of California, Berkeley, led by Michael Stonebraker. It gained SQL support in the mid-1990s and took its present name in 1996. It is free, open source and not controlled by any single company.

It suits learning because it follows the SQL standard closely, gives clear error messages, and shows you how it runs a query. Most of what you learn here carries over to other systems. Differences are pointed out as they come up, and [Module 26](../26-scaling-and-ecosystem/05-sql-across-database-systems.md) gathers them together.

## Common misconceptions

| Misconception | Reality |
|---|---|
| "A spreadsheet is a database" | A spreadsheet holds data, but does not enforce types and relationships or coordinate many programs changing it |
| "NoSQL is faster than SQL" | Speed depends on whether the design fits the work. An indexed lookup by key is fast in both |
| "Relational databases cannot scale" | One well-tuned server handles very large workloads. [Replicas](../25-operations/04-replication.md), [partitioning](../21-query-tuning/05-table-partitioning.md) and [sharding](../26-scaling-and-ecosystem/02-sharding.md) go further (Modules 25, 21 and 26) |
| "The application validates the data, so constraints are redundant" | Scripts, migrations, other services and bugs all bypass the application's checks |

## Interview questions

<details>
<summary><strong>1. What is the difference between a database and a DBMS?</strong></summary>

A database is the organised data itself. A DBMS is the software that manages it: it stores the data, answers queries, coordinates simultaneous users, enforces rules and recovers after failures. PostgreSQL is a DBMS, and `bookstore` is a database it manages.

</details>

<details>
<summary><strong>2. Why not store application data in files?</strong></summary>

Files offer no coordination between writers, so updates can be lost. A crash in the middle of a write can corrupt the data. Nothing enforces valid values or relationships, there is no query language or indexing, and access control covers only whole files. A DBMS provides all of these. Files are still a good choice for configuration, logs and large binary content.

</details>

<details>
<summary><strong>3. Explain OLTP and OLAP, and why they favour different storage.</strong></summary>

OLTP consists of many small transactions that read or change a few whole rows, so storing each row together is efficient. OLAP consists of a few large queries that aggregate a few columns over many rows, so storing each column together avoids reading unneeded data and compresses better. Companies often run OLTP on a relational database and copy the data to a columnar system for analysis.

</details>

<details>
<summary><strong>4. When would you choose a document database over a relational one?</strong></summary>

When each document is read and written as a unit, its structure varies a great deal between records, and there are few relationships between documents. If only part of the data varies, a relational database with a JSON column is often simpler. "We might need flexibility later" is a weak reason, because the structure then still exists, but is spread through the application code instead of being declared in one place.

</details>

<details>
<summary><strong>5. What is the difference between SQLite and PostgreSQL?</strong></summary>

SQLite is a library embedded in the application, with the whole database in one file. PostgreSQL is a server that clients connect to. SQLite is simpler to deploy and suits devices, tests and single-machine tools, but allows one writer at a time. PostgreSQL supports many concurrent writers, user permissions, replication and stricter types.

</details>

## Exercises

**1.** For each task, decide whether it is OLTP or OLAP: (a) a customer changes their email address, (b) finding the average order value per country for each quarter, (c) checking out a basket, (d) finding which pairs of books are most often bought together.

<details>
<summary>Show answer</summary>

(a) OLTP: it changes one row. (b) OLAP: it scans many orders but few columns. (c) OLTP: a small transaction that must be correct. (d) OLAP: it compares many orders with each other.

</details>

**2.** A colleague fixes the lost update in `sell` by checking that stock is still 10 immediately before writing. Is the problem solved?

<details>
<summary>Show answer</summary>

No. The window is smaller but still there: another process can write between the check and the write. The check and the change must happen as one indivisible step. A single `UPDATE books SET stock = stock - 1 ...` achieves that, because PostgreSQL locks the row while changing it, and a second update waits and then starts from the new value.

</details>

**3.** Choose storage for each part of a food delivery service: customer accounts and orders, the live position of each courier (updated every second and only the latest matters), and photos of dishes.

<details>
<summary>Show answer</summary>

Accounts and orders belong in a relational database, since they are related and involve money. Live positions suit a key-value store such as Redis, because they are overwritten constantly and losing a few seconds is harmless. Photos belong in object storage, with their addresses in the relational database.

At small scale, a single relational database could hold the positions as well. Add the second system when the write load justifies it.

</details>

## Summary

- A DBMS adds safe concurrent access, crash recovery, enforced rules, a query language and fast searching to stored data.
- PostgreSQL is a server. Clients send it SQL and never touch the data files.
- Relational databases store each fact once and connect tables by shared values when you ask a question.
- OLTP touches a few whole rows and suits row storage. OLAP scans a few columns of many rows and suits column storage.
- A relational database is a good default. Add specialised systems for specific, known problems.

---

[Module 1 contents](README.md) | Next: [SQL and Command Categories](02-sql-and-command-categories.md)
