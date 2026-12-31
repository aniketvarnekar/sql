-- Large practice tables for the modules on performance (from Module 19).
-- They are separate from the bookstore, in a schema of their own.
-- Running this file again creates them from scratch.
\set ON_ERROR_STOP on
SET client_min_messages = warning;
DROP SCHEMA IF EXISTS large CASCADE;
CREATE SCHEMA large;

CREATE TABLE large.customers (
    customer_id integer     PRIMARY KEY,
    email       text        NOT NULL,
    city        text        NOT NULL,
    joined_on   date        NOT NULL
);

CREATE TABLE large.orders (
    order_id    integer        PRIMARY KEY,
    customer_id integer        NOT NULL,
    status      text           NOT NULL,
    ordered_at  timestamptz    NOT NULL,
    total       numeric(10, 2) NOT NULL
) WITH (parallel_workers = 0);   -- keeps the plans simple, see Module 20

CREATE TABLE large.products (
    product_id  integer PRIMARY KEY,
    name        text    NOT NULL,
    tags        text[]  NOT NULL,
    attributes  jsonb   NOT NULL
);

-- The values are calculated, and not random, so everyone gets the same data.
INSERT INTO large.customers
SELECT n,
       'user' || n || '@example.com',
       (ARRAY['Mumbai', 'London', 'Paris', 'Seoul', 'Dubai', 'Tokyo', 'Lisbon', 'Berlin', 'Lagos', 'Lima'])[1 + (n * 7919 % 100) / 10],
       date '2020-01-01' + n % 1800
FROM generate_series(1, 100000) AS n;

INSERT INTO large.orders
SELECT n,
       1 + (n::bigint * 7919 % 100000)::int,
       CASE WHEN n % 100 = 0 THEN 'pending'
            WHEN n % 50 = 1 THEN 'shipped'
            WHEN n % 40 = 3 THEN 'cancelled'
            ELSE 'delivered' END,
       timestamptz '2023-01-01 00:00:00+00' + n * interval '90 seconds',
       (500 + n::bigint * 104729 % 19500) / 100.0
FROM generate_series(1, 1000000) AS n;

INSERT INTO large.products
SELECT n,
       'Product ' || n,
       ARRAY['tag' || n % 1000, 'tag' || (n * 31 + 7) % 1000, 'group' || n % 10],
       jsonb_build_object(
           'colour', (ARRAY['red', 'green', 'blue', 'black', 'white'])[1 + n % 5],
           'weight', n % 500,
           'supplier', 'S' || n % 2000
       )
FROM generate_series(1, 100000) AS n;

VACUUM (ANALYZE) large.customers, large.orders, large.products;
