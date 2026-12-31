-- Small practice tables for Modules 22 and 23 (concurrency, application integration),
-- also used by single examples in Modules 25 and 26.
-- Run this file to create them, and again to return to the starting state:
--     \i /concurrency/reset.sql
-- When you have finished these modules: DROP SCHEMA lab CASCADE;

\set QUIET on
SET client_min_messages = warning;

DROP SCHEMA IF EXISTS lab CASCADE;
CREATE SCHEMA lab;

CREATE TABLE lab.accounts (
    account_id integer PRIMARY KEY,
    owner      text NOT NULL,
    balance    numeric(10, 2) NOT NULL CHECK (balance >= 0)
);
INSERT INTO lab.accounts VALUES (1, 'Amira', 100), (2, 'Ben', 100), (3, 'Chloe', 100);

CREATE TABLE lab.transfers (
    transfer_id  integer GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    account_id   integer NOT NULL REFERENCES lab.accounts,
    amount       numeric(10, 2) NOT NULL
);

CREATE TABLE lab.doctors (
    name    text PRIMARY KEY,
    on_call boolean NOT NULL
);
INSERT INTO lab.doctors VALUES ('Amira', true), ('Ben', true);

CREATE TABLE lab.bookings (
    booking_id integer GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    room       text NOT NULL,
    day        date NOT NULL
);

CREATE TABLE lab.jobs (
    job_id     integer GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    task       text NOT NULL,
    status     text NOT NULL DEFAULT 'waiting',
    attempts   integer NOT NULL DEFAULT 0,
    started_at timestamptz
);
INSERT INTO lab.jobs (task)
VALUES ('send invoice 1'), ('send invoice 2'), ('send invoice 3'), ('send invoice 4');

-- The following tables are used in Module 23.
CREATE TABLE lab.charges (
    request_id text PRIMARY KEY,
    account_id integer NOT NULL REFERENCES lab.accounts,
    amount     numeric(10, 2) NOT NULL,
    charged_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE lab.orders (
    order_id  integer GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    book      text NOT NULL,
    status    text NOT NULL DEFAULT 'new'
);

CREATE TABLE lab.outbox (
    event_id   bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    event_type text NOT NULL,
    payload    jsonb NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    sent_at    timestamptz
);
CREATE INDEX outbox_unsent ON lab.outbox (event_id) WHERE sent_at IS NULL;

RESET client_min_messages;
\set QUIET off
