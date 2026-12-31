# The Bookstore Database

The course uses one small database for an online bookstore. Most tables are short enough to read in full, so you can check any result by eye. All people, books and email addresses are fictional.

To start it, see [Environment Setup](../01-introduction/03-environment-setup.md).

## Table relationships

The tables are shown in three groups. A table from another group appears with only its key.

`PK` marks a primary key, `FK` a foreign key and `UK` a unique column. At the ends of each line, the fork means "many", the bar means "one" and the circle means "possibly none".

### Customers and sales

```mermaid
erDiagram
    customers |o--o{ orders : places
    orders ||--o{ order_items : contains
    orders ||--o{ payments : "paid by"
    books ||--o{ order_items : "sold in"

    customers {
        integer customer_id PK
        text first_name
        text last_name
        text email UK
        text city
        date joined_on
    }
    orders {
        integer order_id PK
        integer customer_id FK
        timestamptz ordered_at
        text status
    }
    order_items {
        integer order_id PK, FK
        integer book_id PK, FK
        integer quantity
        numeric unit_price
    }
    payments {
        integer payment_id PK
        integer order_id FK
        numeric amount
        text method
        text status
        timestamptz processed_at
    }
    books {
        integer book_id PK
    }
```

### Catalogue

```mermaid
erDiagram
    books ||--o{ price_history : "priced by"
    books ||--o{ book_authors : "written by"
    authors ||--o{ book_authors : writes
    categories ||--o{ books : groups
    categories |o--o{ categories : contains

    categories {
        integer category_id PK
        text name UK
        integer parent_id FK
    }
    books {
        integer book_id PK
        text title
        integer category_id FK
        numeric price
        integer published_year
        integer stock
    }
    price_history {
        integer book_id PK, FK
        numeric price
        date valid_from PK
        date valid_to
    }
    book_authors {
        integer book_id PK, FK
        integer author_id PK, FK
    }
    authors {
        integer author_id PK
        text name
        text country
    }
```

### Reviews, stock and staff

```mermaid
erDiagram
    customers ||--o{ reviews : writes
    orders |o--o{ stock_movements : causes
    books ||--o{ reviews : receives
    books ||--o{ stock_movements : "tracked by"
    employees |o--o{ employees : manages

    reviews {
        integer review_id PK
        integer book_id FK
        integer customer_id FK
        integer rating
        text comment
        date created_on
    }
    stock_movements {
        integer movement_id PK
        integer book_id FK
        integer order_id FK
        integer change
        text reason
        timestamptz moved_at
    }
    employees {
        integer employee_id PK
        text first_name
        text last_name
        text job_title
        text department
        integer manager_id FK
        numeric salary
        date hired_on
    }
    customers {
        integer customer_id PK
    }
    books {
        integer book_id PK
    }
    orders {
        integer order_id PK
    }
```

## Tables

| Table | One row is | Notes |
|---|---|---|
| `customers` | A registered customer | `city` can be `NULL` |
| `categories` | A category | `parent_id` is the category it sits inside, or `NULL` at the top level |
| `authors` | An author | `country` can be `NULL` |
| `books` | A book for sale | `price` is the current price. `published_year` can be `NULL` |
| `book_authors` | One author credited on one book | Links books and authors, because either can have several of the other |
| `price_history` | One price of one book, and when it applied | `valid_to` is the first day the price no longer applied, or `NULL` for the current price |
| `orders` | One order | `customer_id` is `NULL` for guest checkout. `status` is `pending`, `shipped`, `delivered` or `cancelled` |
| `order_items` | One book within an order | `unit_price` is the price at the time of sale |
| `payments` | One payment attempt or refund | `status` is `paid`, `failed` or `refunded`. An order can have several |
| `reviews` | One customer's review of one book | `rating` is 1 to 5. `comment` can be `NULL` |
| `stock_movements` | One change in the stock of a book | `change` is negative for a sale. The changes for a book add up to `books.stock` |
| `employees` | A member of staff | `manager_id` is another employee, or `NULL` for the head of the company |

To confirm that everything loaded, count the rows:

```sql
SELECT 'authors' AS table_name, count(*) AS row_count FROM authors
UNION ALL SELECT 'book_authors',    count(*) FROM book_authors
UNION ALL SELECT 'books',           count(*) FROM books
UNION ALL SELECT 'categories',      count(*) FROM categories
UNION ALL SELECT 'customers',       count(*) FROM customers
UNION ALL SELECT 'employees',       count(*) FROM employees
UNION ALL SELECT 'order_items',     count(*) FROM order_items
UNION ALL SELECT 'orders',          count(*) FROM orders
UNION ALL SELECT 'payments',        count(*) FROM payments
UNION ALL SELECT 'price_history',   count(*) FROM price_history
UNION ALL SELECT 'reviews',         count(*) FROM reviews
UNION ALL SELECT 'stock_movements', count(*) FROM stock_movements;
```

```text
   table_name    | row_count
-----------------+-----------
 authors         |         9
 book_authors    |        13
 books           |        12
 categories      |        12
 customers       |        10
 employees       |        10
 order_items     |        23
 orders          |        14
 payments        |        15
 price_history   |        15
 reviews         |        12
 stock_movements |        36
(12 rows)
```

### The category tree

```text
Fiction
├── Mystery
├── Literary
└── Poetry
Non-fiction
├── Technology
│   ├── Databases
│   ├── Software Design
│   └── Algorithms
├── Travel
├── Cooking
└── History
```

### The company structure

```text
Priya Menon, Chief Executive
├── Marcus Bell, Head of Engineering
│   ├── Tomas Rivera, Senior Developer
│   ├── Yuki Sato, Developer
│   └── Amara Diallo, Developer
└── Sofia Lindgren, Head of Operations
    ├── Nina Kowalski, Warehouse Manager
    │   ├── Leo Brandt, Warehouse Assistant
    │   └── Fatima Haddad, Warehouse Assistant
    └── Callum Reid, Support Agent
```

## Deliberate edge cases

The data includes awkward cases on purpose, because real data does too.

| Case | Where to find it |
|---|---|
| Customers with no orders | Isabel Santos (9) and Jack Wilson (10) |
| Orders with no customer | Guest orders 7 and 13 |
| A book nobody has ordered or reviewed | *The Quiet Algorithm* (12) |
| Books that sold but have no reviews | Books 5, 8 and 11 |
| A book with no author | *Collected Folk Tales* (11) |
| An author with no books | Ruth Adler (9) |
| Books with two authors | Books 4 and 9 |
| A category with no books and no subcategories | Poetry (12) |
| Books placed directly in a category that has subcategories | Book 11 in Fiction, book 12 in Technology |
| Different books at the same price | Books 1 and 8 (12.99), books 3 and 7 (18.00) |
| A sale at an older price | Book 2, sold at 29.99 in order 1 and now 34.50 |
| A book that is out of stock | *The Last Cartographer* (5) |
| A failed payment followed by a successful one | Order 6 |
| An order paid in two parts | Order 9 |
| A cancelled and refunded order | Order 5 |
| Orders not paid for | Order 13, whose payment failed, and order 14, with no payment |
| Employees on the same salary | Yuki Sato (5) and Amara Diallo (6) |

## Large practice tables

From [Module 19](../19-indexes/README.md), the course also uses three larger tables, in a schema called `large`. They are needed for the modules on performance, and for one example in [Module 23](../23-application-integration/README.md). Load them when you get there:

```bash
docker compose up -d --wait
docker compose exec db psql -q -U student -d bookstore -f /performance/large-tables.sql
```

| Table | Rows | One row is |
|---|---|---|
| `large.customers` | 100,000 | A customer with `email`, `city` and `joined_on` |
| `large.orders` | 1,000,000 | An order with `customer_id`, `status`, `ordered_at` and `total` |
| `large.products` | 100,000 | A product with `tags` (array) and `attributes` (`jsonb`) |

They take up about 110 MB. To remove them, run `DROP SCHEMA large CASCADE`. A reset of the database removes them too, so load them again afterwards.

## Files

- [`init/01-schema.sql`](init/01-schema.sql) creates the tables.
- [`init/02-seed.sql`](init/02-seed.sql) inserts the data.
- [`performance/large-tables.sql`](performance/large-tables.sql) creates the large practice tables. It is not run automatically.
- [`concurrency/reset.sql`](concurrency/reset.sql) creates small practice tables for [Module 22](../22-transactions-and-concurrency/README.md) and [Module 23](../23-application-integration/README.md), in a schema called `lab`. Single examples in Modules 25 and 26 use them too. It is not run automatically either.
- [`security/setup.sql`](security/setup.sql) creates roles and tables for [Module 24](../24-security/README.md), in a schema called `shop`, and [`security/remove.sql`](security/remove.sql) removes them.

Docker runs the two files in `init` only when the database is first created. To undo your changes, or apply an edit to these files, reset the database:

```bash
docker compose down -v
docker compose up -d --wait
```

> [!WARNING]
> `down -v` deletes the whole database, including anything you added.

[Back to course contents](../README.md)
