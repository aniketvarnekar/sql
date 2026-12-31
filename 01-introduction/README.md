# Module 1: Introduction

This module explains what a database system does for you, sets up a working environment, and gives you a first picture of what happens when a query runs. Later modules rely on that picture.

**Before you start:** you should be able to program. The few examples of application code are in Java. No database knowledge is needed.

## Topics

| # | Topic | What it covers |
|---|---|---|
| 1 | [Databases and Database Management Systems](01-databases-and-dbms.md) | Why files are not enough, clients and servers, kinds of database, OLTP and OLAP |
| 2 | [SQL and Command Categories](02-sql-and-command-categories.md) | Declarative thinking, dialects, DDL to TCL, the rules for quoting and letter case |
| 3 | [Environment Setup](03-environment-setup.md) | Running PostgreSQL with Docker or directly, connecting, troubleshooting |
| 4 | [psql and the Sample Database](04-psql-and-sample-database.md) | Reading the prompt, exploring tables, a tour of the bookstore |
| 5 | [The Life of a Query](05-life-of-a-query.md) | Parsing, planning and execution, a first look at `EXPLAIN`, server processes |

Read them in order. If you only want to start writing queries, do topics 3 and 4 first and return to the others later.

## Terms that are easy to confuse

| Terms | The difference |
|---|---|
| Database and DBMS | The data, and the software that manages it |
| Database and schema | A schema is a named group of tables *inside* a database |
| Cluster, in PostgreSQL and elsewhere | In PostgreSQL, all the databases of one server. Elsewhere, usually several machines |
| `'text'` and `"name"` | Single quotes make a value, double quotes make an identifier |
| SQL statement and meta-command | The server runs SQL. `psql` handles commands that start with a backslash |
| `docker compose down` and `down -v` | The first keeps your data, the second deletes it |
| `EXPLAIN` and `EXPLAIN ANALYZE` | The first only plans the statement, the second also runs it |

## Check yourself

You are ready to move on if you can answer these without looking:

1. Two programs change the same stock level at the same moment. What goes wrong with a file, and what does a DBMS do about it?
2. Why does `WHERE title = "Bread and Salt"` fail in PostgreSQL?
3. Your `psql` prompt shows `bookstore-#` and nothing happens. What should you do?
4. Which stage reports a misspelled column name, and which reports a misspelled keyword?
5. Why can the same query run differently after the table has grown?

[Back to course contents](../README.md) | Next: [Module 2, The Relational Model](../02-relational-model/README.md)
