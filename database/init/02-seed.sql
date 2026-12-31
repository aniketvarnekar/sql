-- Bookstore sample database: data.
-- All people, books and email addresses are fictional.

INSERT INTO customers (customer_id, first_name, last_name, email, city, joined_on) VALUES
    (1,  'Asha',   'Rao',     'asha.rao@example.com',       'Mumbai', '2025-01-10'),
    (2,  'Ben',    'Carter',  'ben.carter@example.com',     'London', '2025-01-15'),
    (3,  'Chloe',  'Martin',  'chloe.martin@example.com',   'Paris',  '2025-02-02'),
    (4,  'Daniel', 'Kim',     'daniel.kim@example.com',     'Seoul',  '2025-02-20'),
    (5,  'Elena',  'Petrova', 'elena.petrova@example.com',  NULL,     '2025-03-05'),
    (6,  'Farid',  'Khan',    'farid.khan@example.com',     'Dubai',  '2025-03-18'),
    (7,  'Grace',  'Miller',  'grace.miller@example.com',   'London', '2025-04-01'),
    (8,  'Hiro',   'Tanaka',  'hiro.tanaka@example.com',    'Tokyo',  '2025-04-22'),
    (9,  'Isabel', 'Santos',  'isabel.santos@example.com',  'Lisbon', '2025-05-09'),
    (10, 'Jack',   'Wilson',  'jack.wilson@example.com',    NULL,     '2025-06-30');

INSERT INTO categories (category_id, name, parent_id) VALUES
    (1,  'Fiction',         NULL),
    (2,  'Non-fiction',     NULL),
    (3,  'Mystery',         1),
    (4,  'Literary',        1),
    (5,  'Technology',      2),
    (6,  'Travel',          2),
    (7,  'Cooking',         2),
    (8,  'History',         2),
    (9,  'Databases',       5),
    (10, 'Software Design', 5),
    (11, 'Algorithms',      5),
    (12, 'Poetry',          1);

INSERT INTO authors (author_id, name, country) VALUES
    (1, 'Meera Nair',   'India'),
    (2, 'Thomas Reed',  'United Kingdom'),
    (3, 'Lucia Romano', 'Italy'),
    (4, 'Samuel Okoro', 'Nigeria'),
    (5, 'Hannah Weiss', 'Germany'),
    (6, 'Kenji Mori',   'Japan'),
    (7, 'Olivia Grant', 'United States'),
    (8, 'Pavel Novak',  NULL),
    (9, 'Ruth Adler',   'United States');

INSERT INTO books (book_id, title, category_id, price, published_year, stock) VALUES
    (1,  'The Silent Harbour',          3,  12.99, 2019, 40),
    (2,  'Queries in Practice',         9,  34.50, 2022, 25),
    (3,  'A Winter in Kyoto',           6,  18.00, 2020, 12),
    (4,  'Designing Small Systems',     10, 42.00, 2021, 18),
    (5,  'The Last Cartographer',       4,  14.50, 2018, 0),
    (6,  'Bread and Salt',              7,  22.00, 2023, 30),
    (7,  'Rivers of Lagos',             8,  18.00, 2017, 9),
    (8,  'The Glass Orchard',           4,  12.99, 2021, 22),
    (9,  'Data Structures Illustrated', 11, 38.00, 2020, 15),
    (10, 'Mountains Without Maps',      6,  16.75, 2024, 20),
    (11, 'Collected Folk Tales',        1,   9.99, NULL, 35),
    (12, 'The Quiet Algorithm',         5,  29.00, 2025, 50);

INSERT INTO book_authors (book_id, author_id) VALUES
    (1, 1), (2, 2), (3, 6), (4, 2), (4, 7), (5, 3), (6, 3),
    (7, 4), (8, 1), (9, 5), (9, 6), (10, 8), (12, 7);

INSERT INTO price_history (book_id, price, valid_from, valid_to) VALUES
    (1,  12.99, '2025-01-01', NULL),
    (2,  29.99, '2025-01-01', '2025-04-01'),
    (2,  34.50, '2025-04-01', NULL),
    (3,  18.00, '2025-01-01', NULL),
    (4,  42.00, '2025-01-01', NULL),
    (5,  14.50, '2025-01-01', NULL),
    (6,  24.00, '2025-01-01', '2025-05-01'),
    (6,  22.00, '2025-05-01', NULL),
    (7,  18.00, '2025-01-01', NULL),
    (8,  14.99, '2025-01-01', '2025-03-01'),
    (8,  12.99, '2025-03-01', NULL),
    (9,  38.00, '2025-01-01', NULL),
    (10, 16.75, '2025-01-01', NULL),
    (11,  9.99, '2025-01-01', NULL),
    (12, 29.00, '2025-06-01', NULL);

INSERT INTO orders (order_id, customer_id, ordered_at, status) VALUES
    (1,  1,    '2025-03-02 10:15:00+00', 'delivered'),
    (2,  2,    '2025-03-05 18:40:00+00', 'delivered'),
    (3,  1,    '2025-03-20 09:05:00+00', 'delivered'),
    (4,  3,    '2025-04-03 14:30:00+00', 'delivered'),
    (5,  4,    '2025-04-11 08:20:00+00', 'cancelled'),
    (6,  2,    '2025-05-06 20:10:00+00', 'delivered'),
    (7,  NULL, '2025-05-14 11:55:00+00', 'delivered'),
    (8,  5,    '2025-05-28 16:45:00+00', 'delivered'),
    (9,  6,    '2025-06-09 07:35:00+00', 'delivered'),
    (10, 7,    '2025-06-21 13:00:00+00', 'shipped'),
    (11, 1,    '2025-07-04 19:25:00+00', 'shipped'),
    (12, 8,    '2025-07-15 05:50:00+00', 'shipped'),
    (13, NULL, '2025-07-19 21:15:00+00', 'pending'),
    (14, 4,    '2025-07-22 12:40:00+00', 'pending');

INSERT INTO order_items (order_id, book_id, quantity, unit_price) VALUES
    (1,  1,  1, 12.99),
    (1,  2,  1, 29.99),
    (2,  4,  1, 42.00),
    (3,  8,  2, 12.99),
    (4,  3,  1, 18.00),
    (4,  10, 1, 16.75),
    (5,  9,  1, 38.00),
    (6,  2,  1, 34.50),
    (6,  9,  1, 38.00),
    (6,  11, 2,  9.99),
    (7,  6,  1, 22.00),
    (8,  1,  1, 12.99),
    (8,  5,  1, 14.50),
    (9,  6,  2, 22.00),
    (9,  7,  1, 18.00),
    (10, 2,  1, 34.50),
    (10, 4,  1, 42.00),
    (11, 3,  1, 18.00),
    (12, 3,  2, 18.00),
    (12, 10, 1, 16.75),
    (13, 11, 1,  9.99),
    (14, 2,  2, 34.50),
    (14, 8,  1, 12.99);

INSERT INTO payments (payment_id, order_id, amount, method, status, processed_at) VALUES
    (1,  1,  42.98, 'card',          'paid',     '2025-03-02 10:16:00+00'),
    (2,  2,  42.00, 'card',          'paid',     '2025-03-05 18:41:00+00'),
    (3,  3,  25.98, 'wallet',        'paid',     '2025-03-20 09:05:30+00'),
    (4,  4,  34.75, 'card',          'paid',     '2025-04-03 14:32:00+00'),
    (5,  5,  38.00, 'card',          'refunded', '2025-04-12 09:00:00+00'),
    (6,  6,  92.48, 'card',          'failed',   '2025-05-06 20:11:00+00'),
    (7,  6,  92.48, 'card',          'paid',     '2025-05-06 20:14:00+00'),
    (8,  7,  22.00, 'wallet',        'paid',     '2025-05-14 11:56:00+00'),
    (9,  8,  27.49, 'bank_transfer', 'paid',     '2025-05-29 10:00:00+00'),
    (10, 9,  50.00, 'wallet',        'paid',     '2025-06-09 07:36:00+00'),
    (11, 9,  12.00, 'card',          'paid',     '2025-06-09 07:36:30+00'),
    (12, 10, 76.50, 'card',          'paid',     '2025-06-21 13:01:00+00'),
    (13, 11, 18.00, 'wallet',        'paid',     '2025-07-04 19:25:30+00'),
    (14, 12, 52.75, 'card',          'paid',     '2025-07-15 05:52:00+00'),
    (15, 13,  9.99, 'card',          'failed',   '2025-07-19 21:16:00+00');

INSERT INTO reviews (review_id, book_id, customer_id, rating, comment, created_on) VALUES
    (1,  1,  1, 5, 'Could not put it down.',                 '2025-03-15'),
    (2,  2,  1, 4, 'Clear examples.',                        '2025-03-18'),
    (3,  4,  2, 5, NULL,                                     '2025-03-25'),
    (4,  3,  3, 4, 'Beautiful photographs.',                 '2025-04-19'),
    (5,  10, 3, 3, NULL,                                     '2025-04-19'),
    (6,  2,  2, 5, 'The best introduction I have read.',     '2025-05-20'),
    (7,  9,  2, 4, 'Good diagrams.',                         '2025-05-27'),
    (8,  1,  5, 3, 'Slow start, strong ending.',             '2025-06-12'),
    (9,  6,  6, 5, 'The focaccia recipe alone is worth it.', '2025-06-24'),
    (10, 7,  6, 4, NULL,                                     '2025-06-30'),
    (11, 2,  7, 4, 'Helpful exercises.',                     '2025-07-08'),
    (12, 3,  8, 2, 'Too few maps.',                          '2025-07-28');

INSERT INTO employees (employee_id, first_name, last_name, job_title, department, manager_id, salary, hired_on) VALUES
    (1,  'Priya',  'Menon',    'Chief Executive',     'Executive',   NULL, 150000, '2019-02-01'),
    (2,  'Marcus', 'Bell',     'Head of Engineering', 'Engineering', 1,    120000, '2019-06-17'),
    (3,  'Sofia',  'Lindgren', 'Head of Operations',  'Operations',  1,    105000, '2020-01-13'),
    (4,  'Tomas',  'Rivera',   'Senior Developer',    'Engineering', 2,     95000, '2020-09-01'),
    (5,  'Yuki',   'Sato',     'Developer',           'Engineering', 2,     78000, '2022-03-14'),
    (6,  'Amara',  'Diallo',   'Developer',           'Engineering', 2,     78000, '2023-05-08'),
    (7,  'Nina',   'Kowalski', 'Warehouse Manager',   'Operations',  3,     64000, '2020-04-20'),
    (8,  'Leo',    'Brandt',   'Warehouse Assistant', 'Operations',  7,     38000, '2023-11-06'),
    (9,  'Fatima', 'Haddad',   'Warehouse Assistant', 'Operations',  7,     39500, '2022-08-22'),
    (10, 'Callum', 'Reid',     'Support Agent',       'Operations',  3,     42000, '2024-02-05');

-- Stock movements are derived from the orders above, so that they always agree.
-- 1. The opening purchase of each book: what is in stock now plus what has been sold.
INSERT INTO stock_movements (book_id, change, reason, moved_at)
SELECT b.book_id,
       b.stock + coalesce(sum(oi.quantity) FILTER (WHERE o.status <> 'cancelled'), 0),
       'purchase',
       CASE WHEN b.book_id = 12 THEN '2025-06-01 08:00:00+00'::timestamptz
            ELSE '2025-01-01 08:00:00+00'::timestamptz END
FROM books AS b
LEFT JOIN order_items AS oi ON oi.book_id = b.book_id
LEFT JOIN orders AS o ON o.order_id = oi.order_id
GROUP BY b.book_id
ORDER BY b.book_id;

-- 2. One sale for each order item.
INSERT INTO stock_movements (book_id, order_id, change, reason, moved_at)
SELECT oi.book_id, o.order_id, -oi.quantity, 'sale', o.ordered_at
FROM orders AS o
JOIN order_items AS oi ON oi.order_id = o.order_id
ORDER BY o.ordered_at, oi.book_id;

-- 3. A return for each item in a cancelled order.
INSERT INTO stock_movements (book_id, order_id, change, reason, moved_at)
SELECT oi.book_id, o.order_id, oi.quantity, 'return', o.ordered_at + interval '1 day'
FROM orders AS o
JOIN order_items AS oi ON oi.order_id = o.order_id
WHERE o.status = 'cancelled'
ORDER BY oi.book_id;

-- The rows above set most IDs explicitly, so move each ID generator past them.
SELECT setval(pg_get_serial_sequence('customers',  'customer_id'), (SELECT max(customer_id) FROM customers));
SELECT setval(pg_get_serial_sequence('categories', 'category_id'), (SELECT max(category_id) FROM categories));
SELECT setval(pg_get_serial_sequence('authors',    'author_id'),   (SELECT max(author_id)   FROM authors));
SELECT setval(pg_get_serial_sequence('books',      'book_id'),     (SELECT max(book_id)     FROM books));
SELECT setval(pg_get_serial_sequence('orders',     'order_id'),    (SELECT max(order_id)    FROM orders));
SELECT setval(pg_get_serial_sequence('payments',   'payment_id'),  (SELECT max(payment_id)  FROM payments));
SELECT setval(pg_get_serial_sequence('reviews',    'review_id'),   (SELECT max(review_id)   FROM reviews));
SELECT setval(pg_get_serial_sequence('employees',  'employee_id'), (SELECT max(employee_id) FROM employees));

-- Collect statistics now, so that the query planner knows the size of each table.
ANALYZE;
