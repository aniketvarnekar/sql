# Foreign Data Wrappers

Previous: [Sharding](02-sharding.md) | [Module 26 contents](README.md) | Next: [Extensions](04-extensions.md)

The warehouse has its own database, and you need its stock levels in a report on books. You could export both and combine them in a program. Or you could make the other database's table visible in yours, and write a join. This is what *foreign data wrappers* (FDW) are for. They are the implementation of an SQL standard called SQL/MED.

**You will learn to:**

- connect tables of another PostgreSQL server
- see in the plan what the other server does, and what is transferred
- avoid slow and risky uses
- read files as tables

## The lab

This chapter uses a [lab](README.md#the-lab) of its own with several servers, in the folder `26-scaling-and-ecosystem/lab`:

```bash
docker compose --profile shards up -d --wait
shop() { docker compose exec -T shop psql -X -U student -d bookstore "$@" < /dev/null; }
warehouse() { docker compose exec -T warehouse psql -X -U student -d bookstore "$@" < /dev/null; }
```

The server `shop` contains the bookstore. The server `warehouse` belongs to another system, and has a table `shelves` with 50,000 rows.

## Connecting

Four steps are necessary:

```bash
shop -c "CREATE EXTENSION postgres_fdw" \
     -c "CREATE SERVER warehouse FOREIGN DATA WRAPPER postgres_fdw
         OPTIONS (host 'warehouse', dbname 'bookstore', fetch_size '10000')" \
     -c "CREATE USER MAPPING FOR student SERVER warehouse
         OPTIONS (user 'student', password 'student')" \
     -c "CREATE SCHEMA warehouse" \
     -c "IMPORT FOREIGN SCHEMA public LIMIT TO (shelves) FROM SERVER warehouse INTO warehouse"
```

```text
CREATE EXTENSION
CREATE SERVER
CREATE USER MAPPING
CREATE SCHEMA
IMPORT FOREIGN SCHEMA
```

| Object | Meaning |
|---|---|
| Extension | The program that can speak to the other system |
| Server | Where it is |
| User mapping | Which account is used there |
| Foreign table | Name and columns. `IMPORT FOREIGN SCHEMA` creates them automatically |

From now on, the table can be used like any other:

```bash
shop -c "SELECT b.title, sum(s.quantity) AS in_warehouse
         FROM books AS b
         JOIN warehouse.shelves AS s ON s.book_id = b.book_id
         GROUP BY b.title
         ORDER BY in_warehouse DESC
         LIMIT 3"
```

```text
          title          | in_warehouse
-------------------------+--------------
 Queries in Practice     |       104193
 Designing Small Systems |       104181
 Bread and Salt          |       104169
(3 rows)
```

The data is not copied. Each query fetches the current state.

```mermaid
flowchart LR
    Q["Query"] --> P["Planner on<br/>the shop"]
    P --> L["Scan of<br/>books"]
    P --> F["Foreign Scan"]
    F -->|"Remote SQL"| W["Warehouse server"]
    W -->|rows| F
```

## What does the other server do?

This question decides about speed. `EXPLAIN (VERBOSE)` shows the query sent to the other server as `Remote SQL`:

```bash
shop -c "EXPLAIN (VERBOSE, COSTS OFF)
         SELECT count(*) FROM warehouse.shelves WHERE book_id = 3 AND quantity < 5"
```

```text
                                          QUERY PLAN
----------------------------------------------------------------------------------------------
 Foreign Scan
   Output: (count(*))
   Relations: Aggregate on (warehouse.shelves)
   Remote SQL: SELECT count(*) FROM public.shelves WHERE ((quantity < 5)) AND ((book_id = 3))
(4 rows)
```

Everything happens there. Filter and calculation were *pushed down*, and a single row crosses the network. The join from above looks different:

```bash
shop -c "EXPLAIN (VERBOSE, COSTS OFF)
         SELECT b.title, sum(s.quantity)
         FROM books AS b
         JOIN warehouse.shelves AS s ON s.book_id = b.book_id
         GROUP BY b.title"
```

```text
                                  QUERY PLAN
------------------------------------------------------------------------------
 GroupAggregate
   Output: b.title, sum(s.quantity)
   Group Key: b.title
   ->  Sort
         Output: b.title, s.quantity
         Sort Key: b.title
         ->  Hash Join
               Output: b.title, s.quantity
               Inner Unique: true
               Hash Cond: (s.book_id = b.book_id)
               ->  Foreign Scan on warehouse.shelves s
                     Output: s.shelf_id, s.aisle, s.book_id, s.quantity
                     Remote SQL: SELECT book_id, quantity FROM public.shelves
               ->  Hash
                     Output: b.title, b.book_id
                     ->  Seq Scan on public.books b
                           Output: b.title, b.book_id
(17 rows)
```

`books` is on this side, so the join must also take place here. For this, **all 50,000 rows** are transferred. With 50 million, that would be a disaster. If you first calculate the totals there, only 12 rows are transferred:

```bash
shop -c "EXPLAIN (VERBOSE, COSTS OFF)
         WITH stock AS MATERIALIZED (
             SELECT book_id, sum(quantity) AS quantity FROM warehouse.shelves GROUP BY book_id
         )
         SELECT b.title, s.quantity FROM books AS b JOIN stock AS s ON s.book_id = b.book_id"
```

```text
                                     QUERY PLAN
------------------------------------------------------------------------------------
 Hash Join
   Output: b.title, s.quantity
   Inner Unique: true
   Hash Cond: (s.book_id = b.book_id)
   CTE stock
     ->  Foreign Scan
           Output: shelves.book_id, (sum(shelves.quantity))
           Relations: Aggregate on (warehouse.shelves)
           Remote SQL: SELECT book_id, sum(quantity) FROM public.shelves GROUP BY 1
   ->  CTE Scan on stock s
         Output: s.book_id, s.quantity
   ->  Hash
         Output: b.title, b.book_id
         ->  Seq Scan on public.books b
               Output: b.title, b.book_id
(15 rows)
```

What can be pushed down?

| Is pushed down | Stays here |
|---|---|
| Filters with built-in operators and functions | Filters with your own functions |
| Joins between two tables on the **same** foreign server | Joins with local tables |
| `GROUP BY`, `ORDER BY`, `LIMIT` | Anything after a step that has to be done here |
| `UPDATE` and `DELETE` with simple conditions | The same with a local join |

A function of your own in the `WHERE` clause is enough for everything to be transferred. In my test with `quantity < 5`, the count took 2 ms. With the same condition inside a PL/pgSQL function, it took 69 ms, because 50,000 rows were transferred to keep 5,000.

### Two settings

- **`fetch_size`** determines how many rows are fetched at a time. The default is 100. Reading all 50,000 rows took me 47 ms with it, and 15 ms with 10,000. The greater the distance between the servers, the greater the difference.
- **Statistics.** The planner knows nothing about the foreign table. For `book_id = 3`, it estimated 6 rows. After `ANALYZE warehouse.shelves`, it was 4,225, with 4,167 being correct. Autovacuum does **not** do this for foreign tables, so schedule it yourself. Alternatively, `use_remote_estimate 'true'` asks the other server each time.

## Transactions

Changes work as well, and they are part of your transaction. Here, the second statement violates a constraint:

```bash
shop -c "BEGIN;
         UPDATE warehouse.shelves SET quantity = 999 WHERE shelf_id = 2;
         UPDATE books SET stock = -5 WHERE book_id = 1;
         COMMIT"
warehouse -c "SELECT quantity FROM shelves WHERE shelf_id = 2"
```

```text
BEGIN
UPDATE 1
ERROR:  new row for relation "books" violates check constraint "books_stock_check"
DETAIL:  Failing row contains (1, The Silent Harbour, 3, 12.99, 2019, -5).
 quantity
----------
       14
(1 row)
```

The change in the warehouse was rolled back too. But this is no complete guarantee. At the `COMMIT`, the wrapper first completes the transaction on the other server, and then your own. If your server crashes exactly in between, only one of the two is saved. `postgres_fdw` does not support two-phase commit.

> [!IMPORTANT]
> Read through an FDW as you like, but do not build business processes on writing through it. Use the [outbox pattern](../23-application-integration/05-listen-notify-and-the-outbox-pattern.md) for this.

## If the other server is missing

```bash
docker compose stop warehouse
```

```bash
shop -c "SELECT count(*) FROM warehouse.shelves"
shop -c "SELECT count(*) FROM books"
```

```text
ERROR:  could not connect to server "warehouse"
DETAIL:  could not translate host name "warehouse" to address: Name or service not known
 count
-------
    12
(1 row)
```

Your own tables continue to work, but every query with the foreign table fails. If it fails *slowly*, for example because of a firewall that swallows packets, sessions wait and block the pool. So set `connect_timeout '3'` in the server's options.

If a copy is sufficient that is a few minutes old, a [materialised view](../15-views/03-materialised-views.md) over the foreign table solves several problems at once: it is fast, can have indexes, and also works if the warehouse is unavailable.

```bash
docker compose --profile shards up -d --wait
```

```bash
shop -c "CREATE MATERIALIZED VIEW warehouse_stock AS
         SELECT book_id, sum(quantity) AS quantity FROM warehouse.shelves GROUP BY book_id" \
     -c "CREATE UNIQUE INDEX ON warehouse_stock (book_id)" \
     -c "SELECT * FROM warehouse_stock ORDER BY book_id LIMIT 2"
```

```text
SELECT 12
CREATE INDEX
 book_id | quantity
---------+----------
       1 |    99974
       2 |   104193
(2 rows)
```

## Files as tables

`file_fdw` reads CSV files that are on the server. A supplier sends price lists:

```bash
shop -q -c "CREATE EXTENSION file_fdw" \
     -c "CREATE SERVER files FOREIGN DATA WRAPPER file_fdw" \
     -c "CREATE FOREIGN TABLE supplier_prices (supplier text, book_id integer, price numeric(8, 2))
         SERVER files OPTIONS (filename '/files/supplier-prices.csv', format 'csv', header 'true')" \
     -c "SELECT b.title, p.supplier, p.price
         FROM supplier_prices AS p JOIN books AS b USING (book_id)
         ORDER BY b.title, p.price"
```

```text
         title         |    supplier     | price
-----------------------+-----------------+-------
 A Winter in Kyoto     | Harbour Books   | 10.90
 A Winter in Kyoto     | Northwind Print | 11.20
 The Glass Orchard     | Harbour Books   |
 The Last Cartographer | Northwind Print |  9.80
(4 rows)
```

The file is read anew with each query. This is practical for checking and importing with `INSERT ... SELECT`. For loading once, `COPY` is simpler.

## Shards with built-in means

A [partition](../21-query-tuning/05-table-partitioning.md) may be a foreign table. This gives simple sharding without an extension. The servers `shard1` and `shard2` each receive a table, and `shop` receives the partitioned one:

```bash
for n in 1 2; do
  docker compose exec -T shard$n psql -X -q -U student -d bookstore < /dev/null -c "
    CREATE TABLE events (
        customer_id integer NOT NULL,
        event_id    uuid    NOT NULL DEFAULT uuidv7(),
        kind        text    NOT NULL,
        PRIMARY KEY (customer_id, event_id)
    )"
done
shop -q -c "CREATE TABLE events (
                customer_id integer NOT NULL,
                event_id    uuid    NOT NULL DEFAULT uuidv7(),
                kind        text    NOT NULL
            ) PARTITION BY HASH (customer_id)"
for n in 1 2; do
  shop -q -c "CREATE SERVER shard$n FOREIGN DATA WRAPPER postgres_fdw
              OPTIONS (host 'shard$n', dbname 'bookstore', async_capable 'true')" \
          -c "CREATE USER MAPPING FOR student SERVER shard$n OPTIONS (user 'student', password 'student')" \
          -c "CREATE FOREIGN TABLE events_$n PARTITION OF events
              FOR VALUES WITH (MODULUS 2, REMAINDER $((n - 1)))
              SERVER shard$n OPTIONS (table_name 'events')"
done
```

```bash
shop -c "INSERT INTO events (customer_id, kind)
         SELECT n % 1000 + 1, 'view' FROM generate_series(1, 20000) AS n"
shop -c "SELECT tableoid::regclass AS partition, count(*) FROM events GROUP BY partition ORDER BY partition"
shop -c "EXPLAIN (VERBOSE, COSTS OFF) SELECT kind FROM events WHERE customer_id = 42"
shop -c "EXPLAIN (VERBOSE, COSTS OFF) SELECT DISTINCT kind FROM events"
```

```text
INSERT 0 20000
 partition | count
-----------+-------
 events_1  | 10700
 events_2  |  9300
(2 rows)

                               QUERY PLAN
-------------------------------------------------------------------------
 Foreign Scan on public.events_1 events
   Output: events.kind
   Remote SQL: SELECT kind FROM public.events WHERE ((customer_id = 42))
(3 rows)

                        QUERY PLAN
----------------------------------------------------------
 HashAggregate
   Output: events.kind
   Group Key: events.kind
   ->  Append
         ->  Async Foreign Scan on public.events_1
               Output: events_1.kind
               Remote SQL: SELECT kind FROM public.events
         ->  Async Foreign Scan on public.events_2
               Output: events_2.kind
               Remote SQL: SELECT kind FROM public.events
(10 rows)
```

The rows are distributed. A query with the shard key asks only one server, and one without it asks both, at the same time (`Async Foreign Scan`, thanks to `async_capable`).

This also shows the limits: every query goes through `shop`, which becomes the bottleneck and single point of failure. A primary key on the main table is not possible, and tables have to be created on each server by hand. For real sharding, use Citus or the application. The method is very suitable, however, for moving old partitions to a cheaper server.

```bash
docker compose --profile shards down -v
```

## Security

- The password in the user mapping is stored in plain text. Superusers and the user it belongs to can read it. Use a separate role on the other server, which can only read the tables required.
- With SCRAM, version 18 can pass on the login of the current user (`use_scram_passthrough`), so that no password has to be saved.
- Whoever may use the foreign table acts on the other server with the assigned account. Grant the rights to it as carefully as for your own tables.
- With row-level security there, the policy of the *assigned* role applies, and not that of your user.

## When is it suitable?

| Task | Suitable? | Alternative |
|---|---|---|
| Occasional reports over two systems | Yes | Data warehouse |
| Moving data once | Yes | `pg_dump`, logical replication |
| Archive on a cheaper server | Yes | |
| Access with every request of an application | Rarely | Logical replication, or an interface of the other system |
| Writing to two systems | No | Outbox |

Direct access to somebody else's tables also has an organisational disadvantage: the other team can no longer change its schema without breaking your queries. Agree on a view as a fixed interface.

## Differences in other databases

- There are wrappers for many systems: `mysql_fdw`, `oracle_fdw`, `tds_fdw` (SQL Server), `mongo_fdw`, and others for Parquet files and S3. How much they push down varies greatly.
- PostgreSQL also has the older **`dblink`**, which sends a query as text. It is still used to execute something outside your own transaction.
- **SQL Server** has *linked servers*, and **Oracle** has *database links* (`table@link`), both with distributed transactions.
- **MySQL** has the `FEDERATED` engine, which is limited and switched off by default. Within one server, however, you can join across databases directly.
- **Trino** and **DuckDB** specialise in querying many sources together.

## Common mistakes

- **Not looking at `Remote SQL`.**
- **Your own functions in the filter**, which prevent pushing down.
- **Forgetting `ANALYZE`** for foreign tables.
- **Leaving `fetch_size` at 100** with large results.
- **Relying on common transactions.**
- **Accessing a foreign system with every page view**, and thereby taking on its outages.

## Interview questions

<details>
<summary><strong>1. A query with a foreign table is slow. What do you look at?</strong></summary>

<code>EXPLAIN (ANALYZE, VERBOSE)</code>, and there the <code>Remote SQL</code> and the number of rows of the <code>Foreign Scan</code>. If filter or aggregation are missing in the remote query, too much is transferred. Causes are functions of your own, joins with local tables, or missing statistics. Then I rewrite the query, or copy the data into a materialised view.

</details>

<details>
<summary><strong>2. Are changes on two servers through postgres_fdw atomic?</strong></summary>

Usually, but not guaranteed. If a statement fails, both are rolled back. During the commit, however, the servers are completed one after the other. If something fails in between, one has saved and the other has not, because two-phase commit is not supported.

</details>

<details>
<summary><strong>3. FDW or logical replication?</strong></summary>

An FDW fetches current data for each query, needs no storage, and depends on the other server's availability and speed. Logical replication keeps a local copy, which is fast, has its own indexes and survives an outage, but is slightly behind and has to be operated. For frequent access, replication is better, and for occasional access, an FDW.

</details>

<details>
<summary><strong>4. What does "pushdown" mean?</strong></summary>

Parts of the query, such as filters, sorting, joins and aggregates, are executed on the foreign server, so that only the result is transferred. PostgreSQL only does this if it is sure that the other server returns the same result, for example not with your own functions.

</details>

## Exercises

**1.** Will the filter in this query be pushed down: `SELECT * FROM warehouse.shelves WHERE shop_is_small(quantity)`, where `shop_is_small` is a PL/pgSQL function? How do you improve it?

<details>
<summary>Show answer</summary>

No. The function only exists here, so all rows are transferred and checked afterwards. Write the condition directly: `WHERE quantity < 5`. A simple function in `LANGUAGE sql` can also work, because PostgreSQL can replace it with its content when planning.

</details>

**2.** You need the ten books with the lowest stock in the warehouse, with titles. Write a query that transfers as little as possible.

<details>
<summary>Show answer</summary>

```text
WITH lowest AS MATERIALIZED (
    SELECT book_id, sum(quantity) AS quantity
    FROM warehouse.shelves
    GROUP BY book_id
    ORDER BY quantity
    LIMIT 10
)
SELECT b.title, l.quantity
FROM lowest AS l
JOIN books AS b ON b.book_id = l.book_id
ORDER BY l.quantity;
```

Grouping, sorting and `LIMIT` can take place there, and ten rows are transferred. Check the `Remote SQL` to be sure. (Books without any shelf are missing here. For these, start from `books` with a `LEFT JOIN`.)

</details>

**3.** The product page should show the warehouse stock. It is opened 500 times per second. A colleague suggests a join with the foreign table. What do you think?

<details>
<summary>Show answer</summary>

Every page view would then cause a query on the warehouse server, which is not prepared for it. If it is slow or unavailable, the product page is too. A materialised view that is refreshed every minute, or logical replication of the table, separates the two systems. A stock level that is one minute old is good enough for display.

</details>

## Summary

- `postgres_fdw` makes tables on another server usable as if they were your own.
- `Remote SQL` in the plan shows what the other server does. Transfer as little as possible.
- Run `ANALYZE` yourself, and increase `fetch_size` for large results.
- Transactions across servers are not completely safe, and outages are passed on.
- For frequent access, keep a copy: a materialised view or logical replication.

---

Previous: [Sharding](02-sharding.md) | [Module 26 contents](README.md) | Next: [Extensions](04-extensions.md)
