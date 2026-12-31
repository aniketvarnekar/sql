# Multi-Table Joins

Previous: [Self and Cross Joins](03-self-and-cross-joins.md) | [Module 7 contents](README.md) | Next: [Semi and Anti Joins](05-semi-and-anti-joins.md)

Real questions often span four, five or more tables. No new syntax is needed, because a query with many joins is a series of simple ones. What is needed is a method: a way to find the path between tables, to build the query step by step, and to notice when a step goes wrong.

**You will learn to:**

- find the path from one table to another
- build a long query and check it at each step
- join across a many-to-many relationship
- combine left and inner joins without losing rows

## Joins happen one after another

Each join takes the result so far and adds one more table. "Which categories of books do customers in London buy?" goes through five tables:

```mermaid
flowchart LR
    C["customers<br/>city"] -->|customer_id| O["orders"]
    O -->|order_id| OI["order_items"]
    OI -->|book_id| B["books"]
    B -->|category_id| K["categories<br/>name"]
```

```sql
SELECT c.first_name, k.name AS category, sum(oi.quantity) AS copies
FROM customers AS c
JOIN orders AS o ON o.customer_id = c.customer_id
JOIN order_items AS oi ON oi.order_id = o.order_id
JOIN books AS b ON b.book_id = oi.book_id
JOIN categories AS k ON k.category_id = b.category_id
WHERE c.city = 'London'
GROUP BY c.customer_id, k.category_id
ORDER BY c.first_name, copies DESC, category;
```

```text
 first_name |    category     | copies
------------+-----------------+--------
 Ben        | Fiction         |      2
 Ben        | Algorithms      |      1
 Ben        | Databases       |      1
 Ben        | Software Design |      1
 Grace      | Databases       |      1
 Grace      | Software Design |      1
(6 rows)
```

`customers` and `categories` provide the names and the filter, and `order_items` the quantity. `orders` and `books` are needed only as links. To find such a path, follow the foreign keys, on an ER diagram or with `\d table` in `psql`.

A joined table can be used in any later condition, but not in an earlier one. The condition `b.book_id = oi.book_id`, for example, can only be written once `order_items` has been added.

## A method for building the query

Do not write six joins and then wonder why the result is empty. Add one table at a time, and check the number of rows:

| Step | Rows | Expected? |
|---|---|---|
| `customers` in London | 2 | Ben and Grace |
| `JOIN orders` | 3 | Yes: 2 orders by Ben, 1 by Grace |
| `JOIN order_items` | 6 | Yes, orders have several items |
| `JOIN books` | 6 | Yes, each item has exactly one book |
| `JOIN categories` | 6 | Yes, each book has exactly one category |

```sql
SELECT count(*) AS rows, count(DISTINCT o.order_id) AS orders
FROM customers AS c
JOIN orders AS o ON o.customer_id = c.customer_id
JOIN order_items AS oi ON oi.order_id = o.order_id
WHERE c.city = 'London';
```

```text
 rows | orders
------+--------
    6 |      3
(1 row)
```

Three rules help you to interpret the number:

- Joining **towards the "one" side**, as from item to book, must not change it. If it falls, some rows have no partner. If it rises, the condition is incomplete, or the column is not unique.
- Joining **towards the "many" side**, as from order to items, normally raises it. From here on, one row stands for something else, an *item* and no longer an *order*.
- Joining towards a **second "many" side** multiplies the rows. [Chapter 7](07-join-pitfalls-and-row-multiplication.md) deals with that.

## Many-to-many relationships

A book can have several authors, and an author several books. The table `book_authors` holds the pairs, so getting from books to authors takes two joins:

```sql
SELECT b.title, a.name AS author
FROM books AS b
JOIN book_authors AS ba ON ba.book_id = b.book_id
JOIN authors AS a ON a.author_id = ba.author_id
WHERE b.book_id IN (4, 9)
ORDER BY b.title, a.name;
```

```text
            title            |    author
-----------------------------+--------------
 Data Structures Illustrated | Hannah Weiss
 Data Structures Illustrated | Kenji Mori
 Designing Small Systems     | Olivia Grant
 Designing Small Systems     | Thomas Reed
(4 rows)
```

Each book appears once per author. To show one row per book, collect the authors:

```sql
SELECT b.title, string_agg(a.name, ' and ' ORDER BY a.name) AS authors
FROM books AS b
JOIN book_authors AS ba ON ba.book_id = b.book_id
JOIN authors AS a ON a.author_id = ba.author_id
WHERE b.book_id IN (4, 9)
GROUP BY b.book_id
ORDER BY b.title;
```

```text
            title            |           authors
-----------------------------+------------------------------
 Data Structures Illustrated | Hannah Weiss and Kenji Mori
 Designing Small Systems     | Olivia Grant and Thomas Reed
(2 rows)
```

> [!WARNING]
> Never add up a value of the book after joining to its authors. With two authors, its price, stock and sales would all be counted twice.

## Mixing left and inner joins

Show all books from 10 on, with their authors, including books without one. This attempt looks reasonable:

```sql
SELECT b.title, a.name AS author
FROM books AS b
LEFT JOIN book_authors AS ba ON ba.book_id = b.book_id
JOIN authors AS a ON a.author_id = ba.author_id
WHERE b.book_id >= 10
ORDER BY b.book_id;
```

```text
         title          |    author
------------------------+--------------
 Mountains Without Maps | Pavel Novak
 The Quiet Algorithm    | Olivia Grant
(2 rows)
```

"Collected Folk Tales" is missing. The left join kept it, with `NULL` in `ba.author_id`. Then the inner join looked for an author with that `NULL` and found none, and the row was dropped.

**Once a table is optional, everything that is reached through it must be optional too.** Continue with left joins:

```sql
\pset null '(null)'
SELECT b.title, a.name AS author
FROM books AS b
LEFT JOIN book_authors AS ba ON ba.book_id = b.book_id
LEFT JOIN authors AS a ON a.author_id = ba.author_id
WHERE b.book_id >= 10
ORDER BY b.book_id;
```

```text
Null display is "(null)".
         title          |    author
------------------------+--------------
 Mountains Without Maps | Pavel Novak
 Collected Folk Tales   | (null)
 The Quiet Algorithm    | Olivia Grant
(3 rows)
```

### Grouping joins with parentheses

Sometimes the optional part is a *combination* of tables. Take "all customers, with the books they ordered in delivered orders". Parentheses join that part first, and attach it as a whole:

```sql
SELECT c.first_name, d.order_id, oi.book_id
FROM customers AS c
LEFT JOIN (
    orders AS d
    JOIN order_items AS oi ON oi.order_id = d.order_id
) ON d.customer_id = c.customer_id AND d.status = 'delivered'
WHERE c.customer_id IN (3, 7, 9)
ORDER BY c.customer_id, oi.book_id;
```

```text
 first_name | order_id | book_id
------------+----------+---------
 Chloe      |        4 |       3
 Chloe      |        4 |      10
 Grace      |          |
 Isabel     |          |
(4 rows)
```

Grace's only order has been shipped but not delivered, and Isabel has never ordered. Both are kept. A subquery in place of the parentheses does the same, and many people find it easier to read.

## Joining the same table twice

A table can play two roles in one query. Give each role its own alias. Here, `categories` serves as both the category of the book and its parent:

```sql
SELECT b.title, k.name AS category, p.name AS parent_category
FROM books AS b
JOIN categories AS k ON k.category_id = b.category_id
LEFT JOIN categories AS p ON p.category_id = k.parent_id
WHERE b.book_id IN (1, 2, 11)
ORDER BY b.book_id;
```

```text
        title         | category  | parent_category
----------------------+-----------+-----------------
 The Silent Harbour   | Mystery   | Fiction
 Queries in Practice  | Databases | Technology
 Collected Folk Tales | Fiction   |
(3 rows)
```

The same technique handles an order with a delivery address and a billing address, or a match with a home team and an away team.

## Does the order of joins matter?

For **inner joins**, no. PostgreSQL works out which order is cheapest, whatever you write. For queries with very many tables, it stops trying every combination: beyond 8 items in `FROM`, it partly follows the order as written (the setting `join_collapse_limit`, covered in [Module 20](../20-query-planner/01-how-the-planner-works.md#the-order-of-the-joins)), so for large queries the order can affect speed.

For **outer joins**, the order can change the result, as shown above. PostgreSQL reorders them only when it can prove that the result stays the same.

So write the query for the reader. Start with the table that the question is about, and continue along the path.

## Keeping long queries readable

- Start with the table whose rows define the result: "one row per *customer*".
- Use short, consistent aliases, and put them in front of every column.
- Put each join on its own line, with the new table's column first in the condition: `JOIN books AS b ON b.book_id = oi.book_id`.
- Leave out tables you do not need. To count items per book *id*, you do not need `books`.
- Name steps with common table expressions when the query no longer fits on a screen ([Module 8](../08-subqueries-ctes-and-set-operations/05-common-table-expressions.md)).

## Common mistakes

- **Writing all joins at once**, then searching for the error.
- **Following a left join with an inner join through the optional table.**
- **Adding up a value from the "one" side** after joining the "many" side.
- **Joining tables that contribute nothing.**
- **Reusing one alias for two roles.**

## Interview questions

<details>
<summary><strong>1. How do you query a many-to-many relationship?</strong></summary>

Through the junction table, with two joins: from the first table to the junction table on its key, and from there to the second table. The result has one row per pair. To get one row per item of the first table, group by its key and collect the others with `string_agg` or `array_agg`.

</details>

<details>
<summary><strong>2. A query uses <code>a LEFT JOIN b ... JOIN c ON c.id = b.c_id</code>. What is wrong?</strong></summary>

The inner join to `c` requires a value in `b.c_id`. For rows of `a` without a partner in `b` it is `NULL`, so they are removed, and the left join has no effect. Use a left join for `c` as well, or join `b` and `c` first and attach the combination to `a` with a left join.

</details>

<details>
<summary><strong>3. Does the order in which you write joins affect performance?</strong></summary>

Normally not for inner joins, because the planner chooses the order from its statistics. It can matter when the number of tables exceeds `join_collapse_limit` (8 by default), and outer joins restrict which orders are possible. If a query is slow, look at the plan and the row estimates before rearranging the text.

</details>

<details>
<summary><strong>4. A query with six joins returns no rows. How do you find the cause?</strong></summary>

Start with the first table and its filter, and add one join at a time while watching the row count. The join at which it falls to zero is the one to examine. Typical causes are a condition on the wrong column, `NULL` keys, a filter that contradicts the data, and an inner join where a partner is optional. Replacing that join with a left join shows the rows that find no partner.

</details>

## Exercises

**1.** List the authors whose books were bought by Ben (customer 2).

<details>
<summary>Show answer</summary>

```sql
SELECT DISTINCT a.name
FROM orders AS o
JOIN order_items AS oi ON oi.order_id = o.order_id
JOIN book_authors AS ba ON ba.book_id = oi.book_id
JOIN authors AS a ON a.author_id = ba.author_id
WHERE o.customer_id = 2
ORDER BY a.name;
```

```text
     name
--------------
 Hannah Weiss
 Kenji Mori
 Olivia Grant
 Thomas Reed
(4 rows)
```

Neither `customers` nor `books` is needed. `order_items` and `book_authors` can be joined directly on `book_id`. `DISTINCT` is justified here: Ben may have bought several books by the same author. Book 11 has no author, and does not appear.

</details>

**2.** Show the total value of sold items per *main* category, such as Fiction, for all orders that were not cancelled. A book's category can be a main category itself, or lie one or two levels below one.

<details>
<summary>Show answer</summary>

```sql
SELECT coalesce(g.name, p.name, k.name) AS main_category,
       sum(oi.quantity * oi.unit_price) AS sales
FROM order_items AS oi
JOIN orders AS o ON o.order_id = oi.order_id
JOIN books AS b ON b.book_id = oi.book_id
JOIN categories AS k ON k.category_id = b.category_id
LEFT JOIN categories AS p ON p.category_id = k.parent_id
LEFT JOIN categories AS g ON g.category_id = p.parent_id
WHERE o.status <> 'cancelled'
GROUP BY main_category
ORDER BY sales DESC;
```

```text
 main_category | sales
---------------+--------
 Non-fiction   | 479.49
 Fiction       | 109.42
(2 rows)
```

`categories` plays three roles: the book's category, its parent and its grandparent. `coalesce` takes the highest level that exists. With only one step up, books on databases would be listed under "Technology", which is itself below Non-fiction. This works because the tree has at most three levels. For a tree of any depth, use a recursive query ([Module 8](../08-subqueries-ctes-and-set-operations/06-recursive-ctes.md#adding-up-a-tree)).

</details>

**3.** List all books in Fiction (category 1) and its direct sub-categories, with title, author names in one column, and the number of reviews. Include books without authors or reviews.

<details>
<summary>Show answer</summary>

```sql
\pset null '(null)'
SELECT b.title,
       string_agg(DISTINCT a.name, ', ') AS authors,
       count(DISTINCT r.review_id) AS reviews
FROM books AS b
JOIN categories AS k ON k.category_id = b.category_id
LEFT JOIN book_authors AS ba ON ba.book_id = b.book_id
LEFT JOIN authors AS a ON a.author_id = ba.author_id
LEFT JOIN reviews AS r ON r.book_id = b.book_id
WHERE k.category_id = 1 OR k.parent_id = 1
GROUP BY b.book_id
ORDER BY b.title;
```

```text
Null display is "(null)".
         title         |   authors    | reviews
-----------------------+--------------+---------
 Collected Folk Tales  | (null)       |       0
 The Glass Orchard     | Meera Nair   |       0
 The Last Cartographer | Lucia Romano |       0
 The Silent Harbour    | Meera Nair   |       2
(4 rows)
```

Authors and reviews are two independent "many" sides, so they multiply each other. `DISTINCT` inside the aggregates corrects this for lists and counts. It would not work for a sum or an average, as chapter 7 explains.

</details>

## Summary

- A query with many joins is a series of single joins. Build and check it one table at a time.
- Joining to the "one" side must not change the number of rows.
- Many-to-many relationships need two joins, through the junction table.
- What is reached through an optional table must be optional too.
- For inner joins, PostgreSQL chooses the order. Write for the reader.

---

Previous: [Self and Cross Joins](03-self-and-cross-joins.md) | [Module 7 contents](README.md) | Next: [Semi and Anti Joins](05-semi-and-anti-joins.md)
