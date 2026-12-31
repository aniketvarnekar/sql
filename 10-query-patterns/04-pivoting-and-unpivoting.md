# Pivoting and Unpivoting

Previous: [Gaps and Islands](03-gaps-and-islands.md) | [Module 10 contents](README.md) | Next: [Cohorts and Funnels](05-cohorts-and-funnels.md)

Databases like long tables with few columns. People like wide tables, with months across the top and products down the side. **Pivoting** turns rows into columns, and **unpivoting** turns columns back into rows. You need the first for reports, and the second for data that arrives from spreadsheets.

**You will learn to:**

- turn the values of a column into columns of their own
- deal with columns that are not known in advance
- convert a wide table into a long one
- recognise a table that should have been long from the start

## Long and wide

![The long form has one row for each month and method. The wide form has one row per month and a column for each method.](images/pivot.svg)

*Figure 1. The same data in two forms. Bank transfers are left out to keep it small.*

| | Long | Wide |
|---|---|---|
| A new value, such as a payment method | Is a new row | Needs a new column |
| Filtering, grouping, joining | Easy | Awkward |
| Comparing side by side | Awkward | Easy |
| Best for | Storage and queries | Display and export |

## From rows to columns

There is no `PIVOT` keyword in PostgreSQL. You group by what should become the rows, and write one conditional aggregate for each column ([FILTER and Conditional Aggregation](../06-aggregation/04-filter-and-conditional-aggregation.md)):

```sql
SELECT to_char(processed_at AT TIME ZONE 'UTC', 'YYYY-MM') AS month,
       count(*) FILTER (WHERE method = 'card') AS card,
       count(*) FILTER (WHERE method = 'wallet') AS wallet,
       count(*) FILTER (WHERE method NOT IN ('card', 'wallet')) AS other,
       count(*) AS total
FROM payments
GROUP BY month
ORDER BY month;
```

```text
  month  | card | wallet | other | total
---------+------+--------+-------+-------
 2025-03 |    2 |      1 |     0 |     3
 2025-04 |    2 |      0 |     0 |     2
 2025-05 |    2 |      1 |     1 |     4
 2025-06 |    2 |      1 |     0 |     3
 2025-07 |    2 |      1 |     0 |     3
(5 rows)
```

The columns `other` and `total` are a safeguard. If a new payment method is introduced, it appears under `other`, and does not disappear unnoticed.

With `count`, empty combinations show 0. With `sum`, `max` or `avg` they show `NULL`. Use `coalesce(..., 0)` if a missing value means zero.

### Attributes stored as rows

Some systems store properties as rows of name and value. Pivoting brings them into a readable form. As there is only one value for each cell, `max` just picks it:

```sql
\pset null '(null)'
WITH attributes (product, name, value) AS (
    VALUES ('Lamp', 'colour', 'white'), ('Lamp', 'power', '9 W'),
           ('Chair', 'colour', 'oak'), ('Chair', 'weight', '6 kg')
)
SELECT product,
       max(value) FILTER (WHERE name = 'colour') AS colour,
       max(value) FILTER (WHERE name = 'power') AS power,
       max(value) FILTER (WHERE name = 'weight') AS weight
FROM attributes
GROUP BY product
ORDER BY product;
```

```text
Null display is "(null)".
 product | colour | power  | weight
---------+--------+--------+--------
 Chair   | oak    | (null) | 6 kg
 Lamp    | white  | 9 W    | (null)
(2 rows)
```

[Module 13](../13-data-modelling/06-hierarchies-and-polymorphic-relationships.md#flexible-attributes) explains why this way of storing data causes trouble, and what to do about it.

## When the columns are not known in advance

SQL must know the columns of a result before it runs. A query cannot return "one column for each category that happens to exist". There are four ways to handle this.

**1. Leave the pivoting to the application.** Return the long form, sorted, and let the program or spreadsheet arrange it. This is usually the best answer.

**2. Return one JSON object per row.** It can contain any number of keys:

```sql
SELECT month, jsonb_object_agg(method, payments ORDER BY method) AS payments_by_method
FROM (
    SELECT to_char(processed_at AT TIME ZONE 'UTC', 'YYYY-MM') AS month, method, count(*) AS payments
    FROM payments
    GROUP BY month, method
) AS p
GROUP BY month
ORDER BY month;
```

```text
  month  |              payments_by_method
---------+----------------------------------------------
 2025-03 | {"card": 2, "wallet": 1}
 2025-04 | {"card": 2}
 2025-05 | {"card": 2, "wallet": 1, "bank_transfer": 1}
 2025-06 | {"card": 2, "wallet": 1}
 2025-07 | {"card": 2, "wallet": 1}
(5 rows)
```

**3. Use `psql`.** For a quick look, the command `\crosstabview` displays a long result as a table:

```sql
SELECT c.name AS category, r.rating, count(*) AS reviews
FROM reviews AS r
JOIN books AS b ON b.book_id = r.book_id
JOIN categories AS c ON c.category_id = b.category_id
GROUP BY c.name, r.rating
ORDER BY c.name, r.rating
\crosstabview category rating reviews rating
```

```text
    category     | 2 | 3 | 4 | 5
-----------------+---+---+---+---
 Algorithms      |   |   | 1 |
 Cooking         |   |   |   | 1
 Databases       |   |   | 2 | 1
 History         |   |   | 1 |
 Mystery         |   | 1 |   | 1
 Software Design |   |   |   | 1
 Travel          | 1 | 1 | 1 |
(7 rows)
```

The arguments are the column for the rows, the column for the headings, the values, and the column by which the headings are sorted. `\crosstabview` takes the place of the semicolon.

**4. Generate the SQL.** The application first queries the distinct values and then builds the statement. If you do this, quote the names with `format('%I', ...)` and the values with `%L`, or you open the door to SQL injection.

The extension `tablefunc` contains a function `crosstab`. It also requires a written list of columns, and silently puts values in the wrong column if some are missing and you use its simple form. `FILTER` is clearer in nearly every case.

## From columns to rows

Data from a spreadsheet often has a column for each month. To store or analyse it, convert it to the long form. A lateral join with `VALUES` does this ([Lateral Joins](../07-joins/06-lateral-joins.md)):

```sql
WITH budget (department, jan, feb, mar) AS (
    VALUES ('Engineering', 100, 120, 110), ('Operations', 80, NULL, 95)
)
SELECT b.department, m.month, m.amount
FROM budget AS b
CROSS JOIN LATERAL (
    VALUES (1, b.jan), (2, b.feb), (3, b.mar)
) AS m (month, amount)
WHERE m.amount IS NOT NULL
ORDER BY b.department, m.month;
```

```text
 department  | month | amount
-------------+-------+--------
 Engineering |     1 |    100
 Engineering |     2 |    120
 Engineering |     3 |    110
 Operations  |     1 |     80
 Operations  |     3 |     95
(5 rows)
```

Each row of the table is expanded into three. The table is read only once, unlike the older solution with one `SELECT` for each column, joined by `UNION ALL`.

You decide about empty cells: leave them out, as here, or keep them, if "no budget was entered" is information.

### Any number of columns

If a table has very many columns, or they differ from file to file, convert the row to JSON and split it into pairs:

```sql
WITH budget (department, jan, feb, mar) AS (
    VALUES ('Engineering', 100, 120, 110), ('Operations', 80, NULL, 95)
)
SELECT b.department, e.key AS month, e.value::int AS amount
FROM budget AS b
CROSS JOIN LATERAL jsonb_each_text(to_jsonb(b) - 'department') AS e
ORDER BY b.department, e.key;
```

```text
 department  | month | amount
-------------+-------+--------
 Engineering | feb   |    120
 Engineering | jan   |    100
 Engineering | mar   |    110
 Operations  | feb   |
 Operations  | jan   |     80
 Operations  | mar   |     95
(6 rows)
```

`to_jsonb(b)` turns the entire row into an object, and `- 'department'` removes the column that should stay. The names arrive as text, so the months are sorted alphabetically here, and values must be converted back to their type.

This technique also compares two versions of a row column by column, which is useful for audit logs.

## A table that is too wide

Unpivoting is often needed because a table was designed like a spreadsheet: `phone1, phone2, phone3`, or `sales_jan, sales_feb`. The signs are numbered columns, queries that repeat the same condition for each column, and a new column every year. Such data belongs in a separate table with one row per value ([Module 13](../13-data-modelling/03-first-to-third-normal-form.md#first-normal-form)).

## Differences in other databases

- **SQL Server**, **Oracle**, **Snowflake**, **BigQuery** and **DuckDB** have `PIVOT` and `UNPIVOT`. In most of them, the columns must still be listed. DuckDB and Snowflake can determine them automatically.
- `FILTER` is missing in MySQL, SQL Server and Oracle. Use `sum(CASE WHEN ... THEN 1 ELSE 0 END)`.
- In **SQL Server**, `CROSS APPLY (VALUES ...)` is the counterpart of the lateral join.

## Common mistakes

- **Leaving out a column for "other"**, so that new values vanish.
- **Grouping by too many columns**, which gives several rows with holes in place of one complete row.
- **Building column names from data without quoting.**
- **Pivoting in the database what the application displays anyway.**
- **Storing data in the wide form** because the report needs it.

## Interview questions

<details>
<summary><strong>1. How do you pivot rows into columns?</strong></summary>

Group by the column that identifies the resulting row, and write a conditional aggregate for each new column: `sum(amount) FILTER (WHERE month = 1) AS jan`, or `sum(CASE WHEN month = 1 THEN amount END)` where `FILTER` is not available. Some systems have a `PIVOT` clause for the same purpose.

</details>

<details>
<summary><strong>2. How do you pivot when the values are not known in advance?</strong></summary>

A statement's columns are fixed before it runs, so there is no purely static solution. Return the long form and pivot in the application, return a JSON object per row, or generate the statement from the distinct values, with proper quoting.

</details>

<details>
<summary><strong>3. How do you turn columns into rows?</strong></summary>

With `CROSS JOIN LATERAL (VALUES ('jan', t.jan), ('feb', t.feb)) AS m (month, amount)` in PostgreSQL, `CROSS APPLY` in SQL Server, or `UNPIVOT`. `UNION ALL` with one query per column works everywhere, but reads the table several times.

</details>

<details>
<summary><strong>4. A pivot query returns several rows per product, each with only one value filled. What is wrong?</strong></summary>

The `GROUP BY` contains a column that it should not, typically the one that is being pivoted, or the value. Group only by the columns that identify a row of the result.

</details>

## Exercises

**1.** Show the number of orders per month with one column for each of the statuses delivered, shipped, pending and cancelled.

<details>
<summary>Show answer</summary>

```sql
SELECT to_char(ordered_at AT TIME ZONE 'UTC', 'YYYY-MM') AS month,
       count(*) FILTER (WHERE status = 'delivered') AS delivered,
       count(*) FILTER (WHERE status = 'shipped') AS shipped,
       count(*) FILTER (WHERE status = 'pending') AS pending,
       count(*) FILTER (WHERE status = 'cancelled') AS cancelled,
       count(*) AS total
FROM orders
GROUP BY month
ORDER BY month;
```

```text
  month  | delivered | shipped | pending | cancelled | total
---------+-----------+---------+---------+-----------+-------
 2025-03 |         3 |       0 |       0 |         0 |     3
 2025-04 |         1 |       0 |       0 |         1 |     2
 2025-05 |         3 |       0 |       0 |         0 |     3
 2025-06 |         1 |       1 |       0 |         0 |     2
 2025-07 |         0 |       2 |       2 |         0 |     4
(5 rows)
```

The four status columns add up to `total`, so no status was forgotten.

</details>

**2.** For books 1 and 2, turn the columns `price`, `stock` and `published_year` into rows with a name and a value.

<details>
<summary>Show answer</summary>

```sql
SELECT b.title, v.property, v.value
FROM books AS b
CROSS JOIN LATERAL (
    VALUES ('price', b.price::text), ('stock', b.stock::text), ('published_year', b.published_year::text)
) AS v (property, value)
WHERE b.book_id <= 2
ORDER BY b.book_id, v.property;
```

```text
        title        |    property    | value
---------------------+----------------+-------
 The Silent Harbour  | price          | 12.99
 The Silent Harbour  | published_year | 2019
 The Silent Harbour  | stock          | 40
 Queries in Practice | price          | 34.50
 Queries in Practice | published_year | 2022
 Queries in Practice | stock          | 25
(6 rows)
```

All values in a column must have the same type, so they are converted to text. This loss of types is the price of storing properties as rows.

</details>

**3.** A table `sensor_day` has the columns `sensor_id`, `day` and `h00` to `h23`, one for each hour. Name three problems, and describe a better design.

<details>
<summary>Show answer</summary>

Calculating the average of a day means adding 24 columns and handling `NULL` in each. A question such as "all hours above 30 degrees" needs 24 conditions. Changing to quarter-hours would need 96 columns. It is better to store one row for each reading: `(sensor_id, measured_at, value)`, with a primary key on the first two. The report can pivot when needed.

</details>

## Summary

- Pivot with `GROUP BY` and one conditional aggregate for each column.
- Unknown columns call for the application, JSON or generated SQL.
- Unpivot with a lateral `VALUES`, or with `jsonb_each_text` for many columns.
- Store data in the long form, and widen it for display.

---

Previous: [Gaps and Islands](03-gaps-and-islands.md) | [Module 10 contents](README.md) | Next: [Cohorts and Funnels](05-cohorts-and-funnels.md)
