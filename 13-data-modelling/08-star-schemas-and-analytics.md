# Star Schemas and Analytics

Previous: [History, Auditing and Soft Deletes](07-history-auditing-and-soft-deletes.md) | [Module 13 contents](README.md) | Next: [Versioned Migrations](../14-schema-migrations/01-versioned-migrations.md)

"Revenue by category and quarter, compared with last year, only for customers from London." The normalised bookstore can answer this, but the query has to join five tables, and to climb the tree of categories. If hundreds of such questions are asked every day, over years of data and by people who do not write SQL for a living, another structure is better: the **star schema**. It is the foundation of most data warehouses and reporting tools.

**You will learn to:**

- explain why analysis needs a different design
- define the grain of a fact table
- build a star schema from the bookstore
- handle dimensions that change over time

## Two worlds

| | Transactions (OLTP) | Analysis (OLAP) |
|---|---|---|
| Typical question | Show order 4711 | Revenue per month for five years |
| Rows per query | A few | Millions |
| Writes | Many small ones | Large loads, at intervals |
| Design goal | No contradictions | Simple and fast to query |
| Model | Normalised | Star schema |
| History | Current state | Complete |

Redundancy is dangerous where data is *edited*. In a warehouse, the data is only *loaded*, by a single process. Anomalies are therefore hardly a concern, and the advantages of simple tables prevail.

## Facts and dimensions

![A central fact table with keys and measures, surrounded by dimension tables.](images/star-schema.svg)

*Figure 1. A star schema for sales.*

- The **fact table** contains what happened: one row for each event, with numbers (*measures*) and keys to the dimensions. It is long and narrow.
- The **dimension tables** describe who, what, where and when. They are short and wide. Users filter and group by their columns.

Every query has the same form: join the fact table with the dimensions needed, filter, group, add up.

### The grain

The most important decision comes first: **what exactly does one row of the fact table stand for?** This is the *grain*. Here: "one row per order item". Not per order, because then the book would be lost. Not per book and day, because then the customer would be lost.

Choose the finest grain available. You can always add up, but never divide what has already been added up. And never mix two grains in one table. A column `shipping_cost` per *order* in a table with one row per *item* would be counted several times in every sum.

## Building one

```sql
BEGIN;
CREATE TEMP TABLE dim_date AS
SELECT to_char(d, 'YYYYMMDD')::int AS date_key, d::date AS day,
       extract(year FROM d)::int AS year, extract(quarter FROM d)::int AS quarter,
       to_char(d, 'YYYY-MM') AS month, extract(isodow FROM d) >= 6 AS is_weekend
FROM generate_series(date '2025-01-01', date '2025-12-31', interval '1 day') AS d;
ALTER TABLE dim_date ADD PRIMARY KEY (date_key);

CREATE TEMP TABLE dim_book AS
WITH RECURSIVE tree AS (
    SELECT category_id, name, name AS main_category FROM categories WHERE parent_id IS NULL
    UNION ALL
    SELECT c.category_id, c.name, t.main_category
    FROM categories AS c
    JOIN tree AS t ON c.parent_id = t.category_id
)
SELECT b.book_id AS book_key, b.title, t.name AS category, t.main_category
FROM books AS b
JOIN tree AS t ON t.category_id = b.category_id;
ALTER TABLE dim_book ADD PRIMARY KEY (book_key);

CREATE TEMP TABLE dim_customer AS
SELECT 0 AS customer_key, 'Guest' AS name, 'Unknown' AS city
UNION ALL
SELECT customer_id, first_name || ' ' || last_name, coalesce(city, 'Unknown') FROM customers;
ALTER TABLE dim_customer ADD PRIMARY KEY (customer_key);

CREATE TEMP TABLE fact_sales AS
SELECT to_char(o.ordered_at AT TIME ZONE 'UTC', 'YYYYMMDD')::int AS date_key,
       coalesce(o.customer_id, 0) AS customer_key,
       oi.book_id AS book_key,
       o.order_id, oi.quantity, oi.quantity * oi.unit_price AS amount
FROM order_items AS oi
JOIN orders AS o ON o.order_id = oi.order_id
WHERE o.status <> 'cancelled';

SELECT d.quarter, b.main_category, sum(f.quantity) AS copies, sum(f.amount) AS revenue
FROM fact_sales AS f
JOIN dim_date AS d ON d.date_key = f.date_key
JOIN dim_book AS b ON b.book_key = f.book_key
GROUP BY d.quarter, b.main_category
ORDER BY d.quarter, b.main_category;

SELECT c.city, count(DISTINCT f.order_id) AS orders, sum(f.amount) AS revenue
FROM fact_sales AS f
JOIN dim_customer AS c ON c.customer_key = f.customer_key
GROUP BY c.city
ORDER BY revenue DESC
LIMIT 3;
ROLLBACK;
```

```text
BEGIN
SELECT 365
ALTER TABLE
SELECT 12
ALTER TABLE
SELECT 11
ALTER TABLE
SELECT 22
 quarter | main_category | copies | revenue
---------+---------------+--------+---------
       1 | Fiction       |      3 |   38.97
       1 | Non-fiction   |      2 |   71.99
       2 | Fiction       |      4 |   47.47
       2 | Non-fiction   |     10 |  267.75
       3 | Fiction       |      2 |   22.98
       3 | Non-fiction   |      6 |  139.75
(6 rows)

  city  | orders | revenue
--------+--------+---------
 London |      3 |  210.98
 Mumbai |      3 |   86.96
 Seoul  |      1 |   81.99
(3 rows)

ROLLBACK
```

Some decisions deserve an explanation:

- **`dim_book` is not normalised.** The category and the main category are repeated for each book. In exchange, no query needs recursion. If you normalise the dimensions, you get a *snowflake schema*. This saves little space, and makes queries more complicated.
- **Guests get a row of their own**, with key 0. Fact tables avoid `NULL` in keys, so that every inner join keeps all rows and the total is always right.
- **The date is a dimension.** Weekends, quarters, financial years and holidays are prepared once, rather than calculated differently in each report.
- **Cancelled orders were left out** when loading. The alternative is a status dimension, as in Figure 1, with a `status_key` in the fact table. It lets the user decide. In either case, document the decision.
- **`order_id` is in the fact table without a dimension.** This is called a *degenerate dimension*. It makes it possible to count orders.

## Which measures can be added up?

| Kind | Example | Over time? |
|---|---|---|
| Additive | Revenue, quantity | Yes |
| Semi-additive | Stock level, account balance | No. The stock in January plus the stock in February makes no sense |
| Non-additive | Average price, percentage, number of different customers | No. Calculate it from its parts |

Store the parts of a ratio, not the ratio itself. With revenue and quantity, you can calculate the average price for any group. The average of averages is wrong ([Aggregate Functions](../06-aggregation/01-aggregate-functions.md)).

## Types of fact table

| Type | One row per | Example |
|---|---|---|
| Transaction | Event | An item sold |
| Periodic snapshot | Object and period | Stock of each book at the end of each day |
| Accumulating snapshot | Process, updated as it progresses | An order, with dates for ordered, paid, shipped, delivered |

The third type answers questions about duration: how long is it on average from payment to dispatch?

## When dimensions change

Elena moves from Sofia to Lisbon. Should last year's sales now count for Lisbon? There are several answers, known as *slowly changing dimensions* (SCD):

| Type | What happens | Effect |
|---|---|---|
| 1 | Overwrite the value | All sales count for Lisbon, including old ones |
| 2 | Add a new row with its own key and a period | Old sales stay with Sofia, and new ones go to Lisbon |
| 3 | Additional column `previous_city` | Both views, but only one step back |

Type 2 is the most important. It is the reason that a warehouse has surrogate keys of its own. One customer has several rows in the dimension:

```sql
BEGIN;
CREATE TEMP TABLE dim_customer (
    customer_key int PRIMARY KEY,
    customer_id  int NOT NULL,
    name         text NOT NULL,
    city         text NOT NULL,
    valid_from   date NOT NULL,
    valid_to     date
);
INSERT INTO dim_customer VALUES
    (501, 5, 'Elena', 'Sofia', '2024-01-01', '2025-06-01'),
    (502, 5, 'Elena', 'Lisbon', '2025-06-01', NULL);
CREATE TEMP TABLE sales (customer_id int, day date, amount numeric);
INSERT INTO sales VALUES (5, '2025-03-10', 30), (5, '2025-05-20', 20), (5, '2025-07-01', 50);

SELECT c.city, sum(s.amount) AS revenue
FROM sales AS s
JOIN dim_customer AS c
  ON c.customer_id = s.customer_id
 AND s.day >= c.valid_from
 AND (s.day < c.valid_to OR c.valid_to IS NULL)
GROUP BY c.city
ORDER BY c.city;

SELECT c.name, sum(s.amount) AS revenue
FROM sales AS s
JOIN dim_customer AS c ON c.customer_id = s.customer_id AND c.valid_to IS NULL
GROUP BY c.name;
ROLLBACK;
```

```text
BEGIN
CREATE TABLE
INSERT 0 2
CREATE TABLE
INSERT 0 3
  city  | revenue
--------+---------
 Lisbon |      50
 Sofia  |      50
(2 rows)

 name  | revenue
-------+---------
 Elena |     100
(1 row)

ROLLBACK
```

In a real warehouse, the join by period happens only once, when loading. The fact row then stores `customer_key` 501 or 502, and queries need no condition on dates.

## How the data gets there

```mermaid
flowchart LR
    A["Bookstore<br/>normalised"] -->|"extract"| B["Staging"]
    C["Files, other systems"] -->|"extract"| B
    B -->|"clean, assign keys"| D["Star schema"]
    D --> E["Reports, dashboards"]
```

Traditionally, data was transformed *before* loading (ETL). Today it is often loaded first and transformed with SQL inside the warehouse (ELT), for example with the tool dbt. The techniques are those of [Module 12](../12-modifying-data/README.md): `COPY` into staging tables, then `INSERT ... SELECT`, upsert or `MERGE`. Loading should be repeatable without creating duplicates.

## Is PostgreSQL enough?

For up to some hundreds of millions of rows, it generally is, with a separate schema or a standby server for reports so that they do not disturb the shop. These help: [`GROUP BY` with `ROLLUP`](../06-aggregation/05-grouping-sets-rollup-and-cube.md), materialised views ([Module 15](../15-views/03-materialised-views.md)), BRIN indexes for the date column ([Module 19](../19-indexes/07-brin-and-hash-indexes.md)), parallel queries ([Module 20](../20-query-planner/06-sorting-memory-and-parallelism.md#parallel-execution)) and partitions by month ([Module 21](../21-query-tuning/05-table-partitioning.md)).

Beyond that, **column stores** have an advantage. They keep each column separately, so a query for two of thirty columns reads only those two, and similar values are compressed effectively. Examples are ClickHouse, DuckDB, BigQuery, Snowflake and Redshift. In such systems, one very wide table (*one big table*) is often used in place of a star. The question of the grain remains the same.

## Differences in other databases

The star schema works in all systems. Large commercial databases have special optimisations for it, such as bitmap joins in Oracle and columnstore indexes in SQL Server.

## Common mistakes

- **Not defining the grain**, or mixing two in one table.
- **Storing percentages and averages** in the fact table.
- **`NULL` as a key**, so that inner joins lose rows.
- **Adding up semi-additive values** such as stock over time.
- **Using the shop's keys as the only keys**, which makes type 2 impossible.
- **Building a warehouse too early.** A few good views on the normalised tables are often sufficient for a long time.

## Interview questions

<details>
<summary><strong>1. What is a star schema?</strong></summary>

A central fact table with keys and measures, surrounded by denormalised dimension tables that describe date, product, customer and so on. Queries join the fact table with a few dimensions, filter, group and add up. It is simple to understand and can be queried efficiently.

</details>

<details>
<summary><strong>2. What does "grain" mean, and why is it important?</strong></summary>

It specifies what one row of the fact table stands for, such as one order item. It determines which questions can be answered, and prevents double counting. It should be as fine as possible and the same for all rows.

</details>

<details>
<summary><strong>3. Explain slowly changing dimensions of type 1 and type 2.</strong></summary>

Type 1 overwrites the old value, so the history is lost and old facts appear with the new value. Type 2 adds a new row with its own surrogate key and period of validity, so that old facts keep their former description. Type 2 needs keys that are independent of the source system.

</details>

<details>
<summary><strong>4. Star or snowflake schema?</strong></summary>

In a star schema, dimensions are denormalised, in a snowflake they are normalised into several tables. The star needs fewer joins and is easier to use. The snowflake saves some space and avoids repetition in the dimensions. The star is usually preferred.

</details>

## Exercises

**1.** Define grain, dimensions and measures for the reviews of the bookstore.

<details>
<summary>Show answer</summary>

Grain: one row per review. Dimensions: date, book, customer. Measures: the rating as a sum, with the number of reviews available by counting rows. The average is calculated in the query. The rating can also serve as a dimension, to show how many reviews have five stars.

</details>

**2.** Build a periodic snapshot from `stock_movements`: the stock of books 3 and 10 at the end of each month from March to July 2025.

<details>
<summary>Show answer</summary>

```sql
WITH months AS (
    SELECT m::date AS month_start, (m + interval '1 month')::date AS next_month
    FROM generate_series(date '2025-03-01', date '2025-07-01', interval '1 month') AS m
)
SELECT to_char(m.month_start, 'YYYY-MM') AS month, b.book_id, coalesce(sum(s.change), 0) AS stock_at_end
FROM months AS m
CROSS JOIN (VALUES (3), (10)) AS b (book_id)
LEFT JOIN stock_movements AS s
  ON s.book_id = b.book_id AND s.moved_at < m.next_month::timestamp AT TIME ZONE 'UTC'
GROUP BY m.month_start, b.book_id
ORDER BY b.book_id, month;
```

```text
  month  | book_id | stock_at_end
---------+---------+--------------
 2025-03 |       3 |           16
 2025-04 |       3 |           15
 2025-05 |       3 |           15
 2025-06 |       3 |           15
 2025-07 |       3 |           12
 2025-03 |      10 |           22
 2025-04 |      10 |           21
 2025-05 |      10 |           21
 2025-06 |      10 |           21
 2025-07 |      10 |           20
(10 rows)
```

These values may be added up over books, but not over months.

</details>

**3.** The delivery costs are known per order. Management wants to see revenue and delivery costs by category. What do you do?

<details>
<summary>Show answer</summary>

Delivery costs have a different grain from the fact table. Either distribute them over the items, for example in proportion to the amount, which must be agreed with those who read the report. Or keep them in a second fact table with one row per order. This can be compared by date and customer, but not by category. Simply repeating the costs in each item would give wrong totals.

</details>

## Summary

- Analysis reads much and edits nothing, so denormalised dimensions are acceptable.
- Define the grain first, as fine as possible.
- Facts contain keys and additive measures. Dimensions contain what you filter and group by.
- Type 2 dimensions preserve the description that was valid at the time.
- PostgreSQL is sufficient for a long time. Column stores are for very large amounts of data.

---

Previous: [History, Auditing and Soft Deletes](07-history-auditing-and-soft-deletes.md) | [Module 13 contents](README.md) | Next: [Versioned Migrations](../14-schema-migrations/01-versioned-migrations.md)
