# Common Anti-Patterns

Previous: [Query Rewriting](02-query-rewriting.md) | [Module 21 contents](README.md) | Next: [Counting and Reporting Queries](04-counting-and-reporting-queries.md)

Most slow applications do not have an unusual problem, but one of about a dozen ordinary ones. If you know them, you will recognise them in a code review before they reach production. This chapter collects them, with their cost and their remedy.

**You will learn to:**

- recognise the most common causes of slowness in queries and application code
- estimate how much each of them costs
- check your own code with a list

## Too many small statements

### Row by row

![Inserting 10,000 rows: 1,608 ms individually, 32 ms with one statement, 22 ms with COPY.](images/insert-methods.svg)

*Figure 1. The same 10,000 rows in four ways, measured inside the container.*

Each statement costs a round trip, parsing and planning. Each transaction of its own additionally waits until its change log is safely on the disk. Over a network with 1 ms delay, 10,000 round trips alone take 10 seconds.

The same applies to reading. A loop that fetches the customer for each of 100 orders sends 101 queries where one join would be enough. This is called the *N+1 problem*, and [Module 23](../23-application-integration/03-orms-and-the-n-plus-one-problem.md#the-n1-problem) covers it in detail.

**Remedy:** work with sets. `INSERT` with many rows, `COPY`, `UPDATE ... FROM`, `= ANY($1)` with a list, or a join.

```sql
BEGIN;
UPDATE books AS b
SET price = n.price
FROM (VALUES (1, 13.49), (5, 14.99), (11, 10.49)) AS n (book_id, price)
WHERE b.book_id = n.book_id
RETURNING b.book_id, b.title, b.price;
ROLLBACK;
```

```text
BEGIN
 book_id |         title         | price
---------+-----------------------+-------
       1 | The Silent Harbour    | 13.49
       5 | The Last Cartographer | 14.99
      11 | Collected Folk Tales  | 10.49
(3 rows)

UPDATE 3
ROLLBACK
```

### A query in a function, called for each row

A function such as `order_count(customer_id)` looks tidy. In a query with 10,000 customers, it executes 10,000 queries. The planner cannot look inside a PL/pgSQL function. I measured 40 ms, compared to 10 ms for the join, and that was with an index. Without one, each call would read the whole table.

**Remedy:** a view, a join, or a [function in the language SQL](../16-functions-procedures-and-triggers/01-sql-functions.md), which can be inserted into the query under certain conditions.

## Fetching too much

### SELECT *

It costs more than you see:

- Wide columns are fetched from the [TOAST area](../18-storage-internals/05-toast-and-large-values.md) and transferred.
- An index-only scan becomes impossible.
- Sorts and hash tables need more memory.
- A new column changes the behaviour of existing code.

**Remedy:** name the columns you need. In `psql`, for looking around, `*` is of course fine.

### Everything, and then filtering in the application

Loading a million rows to count them, or to show the first 20, moves work to where it is most expensive. **Remedy:** filter, sort, count and limit in the database. If you really have to process all rows, use a cursor, or go through them [in sections](../04-query-fundamentals/06-limit-offset-and-keyset-pagination.md#processing-every-row).

### Deep pages with OFFSET

`OFFSET 500000` reads and discards half a million rows: 28 ms compared to 0.02 ms with [keyset pagination](../04-query-fundamentals/06-limit-offset-and-keyset-pagination.md#keyset-pagination).

## Conditions that cannot use an index

| Pattern | Problem | Remedy |
|---|---|---|
| `date_trunc('day', d) = ...` | Function on the column | [Range](02-query-rewriting.md#leave-the-column-alone) |
| `customer_id = 77::numeric` | Different type, so the column is converted | The right type for the parameter |
| `name LIKE '%word%'` | No fixed beginning | [Trigram index](../17-json-and-text-search/05-fuzzy-search-with-trigrams.md) or full-text search |
| `status <> 'done'` | "Not equal" cannot be searched for | [Partial index](../19-indexes/04-partial-and-expression-indexes.md) |
| `a.x = 1 OR b.y = 2` | Two tables | [`UNION`](02-query-rewriting.md#or-across-two-tables) |
| `NOT IN (SELECT ...)` | No anti join possible | [`NOT EXISTS`](../20-query-planner/04-join-algorithms.md#semi-and-anti-joins) |

The second line surprises many people. The application passes a number with the wrong type, and the index is ignored:

```sql
BEGIN;
CREATE INDEX oc ON large.orders (customer_id);
EXPLAIN (COSTS OFF) SELECT total FROM large.orders WHERE customer_id = 77;
EXPLAIN (COSTS OFF) SELECT total FROM large.orders WHERE customer_id = 77::numeric;
ROLLBACK;
```

```text
BEGIN
CREATE INDEX
               QUERY PLAN
----------------------------------------
 Bitmap Heap Scan on orders
   Recheck Cond: (customer_id = 77)
   ->  Bitmap Index Scan on oc
         Index Cond: (customer_id = 77)
(4 rows)

                     QUERY PLAN
----------------------------------------------------
 Seq Scan on orders
   Filter: ((customer_id)::numeric = '77'::numeric)
(2 rows)

ROLLBACK
```

It happens, for example, if a driver sends all numbers as `numeric`. You recognise it in the plan by the conversion of the column in the `Filter`.

## Random rows

`ORDER BY random() LIMIT 5` gives every row a random number, and sorts all of them: 142 ms for a million rows. A sample took 0.2 ms:

```text
SELECT * FROM large.orders TABLESAMPLE SYSTEM (0.1) ORDER BY random() LIMIT 5;
```

`SYSTEM` picks random *pages*. Neighbouring rows therefore come together, and it is not a perfectly random selection. For "a few examples", this is enough. `BERNOULLI` picks individual rows, but reads the whole table for this.

## DISTINCT as a plaster

If a query suddenly returns duplicates, `DISTINCT` makes them disappear. But the cause is usually a join that multiplies rows. The unnecessary rows are still produced and then sorted out, and sums over them are wrong. **Remedy:** find the join that multiplies, and use [`EXISTS` or a grouped subquery](../07-joins/07-join-pitfalls-and-row-multiplication.md).

## Too many or too few indexes

- **No index on a foreign key**: slow joins, and slow deletion of the parent row.
- **An index on every column**: each write maintains all of them, HOT updates become impossible, and still none of them fits a query with three conditions.

**Remedy:** design indexes [for queries](../19-indexes/02-composite-indexes-and-skip-scan.md#a-method-for-designing), and [remove unused ones](../19-indexes/08-index-maintenance.md).

## Long transactions

A transaction that stays open for minutes, because the application calls another service or waits for a user, holds locks and [prevents the cleaning up of old versions](../18-storage-internals/03-vacuum-bloat-and-wraparound.md). Then *all* queries on frequently changed tables become slower.

**Remedy:** keep transactions short, and make no network calls in them. Set `idle_in_transaction_session_timeout`.

## Everything into one query

The opposite also exists. A query with 15 joins, for a page with five independent sections, is hard to plan and to maintain. If several one-to-many relationships are joined at the same time, the rows multiply. **Remedy:** one query per section, or `json_agg` in subqueries. The aim is not "as few queries as possible", but "no number of queries that grows with the data".

## An overview

| Anti-pattern | Measured here | Better | Factor |
|---|---|---|---|
| 10,000 single inserts | 1,608 ms | 32 ms | 50 × |
| Function on the date column | 89 ms | 1.1 ms | 80 × |
| `count(*) > 0` | 46 ms | 0.02 ms | 2,000 × |
| `OFFSET 500000` | 28 ms | 0.02 ms | 1,000 × |
| `OR` across tables | 162 ms | 0.1 ms | 1,000 × |
| `ORDER BY random()` | 142 ms | 0.2 ms | 700 × |
| `UNION` without need | 150 ms | 18 ms | 8 × |

Apart from the inserts (10,000 rows) and `UNION` (400,000 rows), the factors apply to a million rows. With a larger table, most of them increase further.

## A checklist for code reviews

- [ ] Does the number of queries depend on the number of rows?
- [ ] Are only the necessary columns and rows fetched?
- [ ] Does every list have a `LIMIT`?
- [ ] Do the columns stand alone in the conditions?
- [ ] Does each frequent condition have a suitable index?
- [ ] Do parameter and column have the same type?
- [ ] Is there a reason for each `DISTINCT`?
- [ ] Is the transaction short, without calls to other services?
- [ ] Was the plan checked with a realistic amount of data?

## Differences in other databases

- In **MySQL**, comparing a text column with a number is a frequent trap: the index is not used. PostgreSQL reports an error in such cases.
- **SQL Server** has the same problem with `varchar` and `nvarchar`. There, it is one of the most frequent causes of slow queries from applications.
- **Oracle** caches the results of functions if they are declared accordingly (`RESULT_CACHE`).
- Row-by-row work, fetching too much, and functions on columns are expensive everywhere.

## Common mistakes

- **Treating the list as dogma.** For 50 rows, `ORDER BY random()` is perfect.
- **Optimising code that is executed once a day.**
- **Making queries unreadable for a gain of 5%.**
- **Introducing a cache before the query has been looked at.**

## Interview questions

<details>
<summary><strong>1. Name five typical causes of slow database access in applications.</strong></summary>

One query per row (N+1), missing or unsuitable indexes, functions on filtered columns, fetching too many columns or rows, deep pages with `OFFSET`. Also: single inserts in place of batches, and transactions that are open for a long time.

</details>

<details>
<summary><strong>2. Why is <code>SELECT *</code> discouraged in applications?</strong></summary>

It transfers columns nobody needs, including large ones from the TOAST area, prevents index-only scans, and increases the memory for sorting. It also couples the code to the table's structure.

</details>

<details>
<summary><strong>3. Why are 10,000 single <code>INSERT</code> statements so slow?</strong></summary>

Each one costs a network round trip, parsing and planning, and, if not combined into a transaction, waiting for the disk at `COMMIT`. A statement with many rows or `COPY` avoids almost all of this.

</details>

<details>
<summary><strong>4. An index exists on the column, the condition is <code>column = $1</code>, and it is still not used. Why?</strong></summary>

Possibly the parameter has a different type, so that the column is converted. Or the value is so frequent that a full scan is cheaper, the table is small, the statistics are wrong, or the index is invalid or partial. The plan shows the conversion in the `Filter`.

</details>

## Exercises

**1.** Which anti-patterns do you find?

```java
BigDecimal total = BigDecimal.ZERO;
for (Order order : queryOrders("SELECT * FROM orders WHERE extract(year FROM ordered_at) = 2025")) {
    for (Item item : queryItems("SELECT * FROM order_items WHERE order_id = " + order.id())) {
        total = total.add(item.unitPrice().multiply(BigDecimal.valueOf(item.quantity())));
    }
}
```

<details>
<summary>Show answer</summary>

`SELECT *`, a function on the column, one query per order, calculating in the application, and a value inserted into the SQL text, which is also a security risk ([Module 23](../23-application-integration/01-parameterised-queries-and-sql-injection.md#how-sql-injection-works)). Everything together is one query:

```sql
SELECT sum(i.quantity * i.unit_price) AS total
FROM orders AS o
JOIN order_items AS i USING (order_id)
WHERE o.ordered_at >= '2025-01-01' AND o.ordered_at < '2026-01-01';
```

```text
 total
--------
 626.91
(1 row)
```

</details>

**2.** Set the stock of books 3, 4 and 7 to 20, 15 and 30, with one statement.

<details>
<summary>Show answer</summary>

```sql
BEGIN;
UPDATE books AS b
SET stock = n.stock
FROM unnest(ARRAY[3, 4, 7], ARRAY[20, 15, 30]) AS n (book_id, stock)
WHERE b.book_id = n.book_id
RETURNING b.book_id, b.stock;
ROLLBACK;
```

```text
BEGIN
 book_id | stock
---------+-------
       3 |    20
       4 |    15
       7 |    30
(3 rows)

UPDATE 3
ROLLBACK
```

`unnest` with two arrays is practical, because the application always passes exactly two parameters, however many rows there are.

</details>

**3.** A page shows a customer with their orders, reviews and addresses. A developer writes one query with three `LEFT JOIN`s. What is the problem?

<details>
<summary>Show answer</summary>

With 20 orders, 10 reviews and 3 addresses, 600 rows are produced, because each is combined with each. Three separate queries, with a total of 33 rows, are better and simpler. The number of queries stays constant at three, so it is not an N+1 problem.

</details>

## Summary

- Work with sets, and not row by row. The number of queries must not grow with the data.
- Fetch only what you need: columns, rows, pages.
- Conditions need a column that stands alone, with the right type.
- `DISTINCT` often hides a wrong join.
- Keep transactions short.

---

Previous: [Query Rewriting](02-query-rewriting.md) | [Module 21 contents](README.md) | Next: [Counting and Reporting Queries](04-counting-and-reporting-queries.md)
