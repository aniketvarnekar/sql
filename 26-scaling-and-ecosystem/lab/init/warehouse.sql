-- The database of the warehouse: a system of its own, with its own names.
CREATE TABLE shelves (
    shelf_id  integer PRIMARY KEY,
    aisle     text    NOT NULL,
    book_id   integer NOT NULL,
    quantity  integer NOT NULL CHECK (quantity >= 0)
);

INSERT INTO shelves (shelf_id, aisle, book_id, quantity)
SELECT n, 'A' || (n % 20 + 1), n % 12 + 1, n * 7 % 50
FROM generate_series(1, 50000) AS n;

CREATE INDEX shelves_book_id_idx ON shelves (book_id);
ANALYZE shelves;
