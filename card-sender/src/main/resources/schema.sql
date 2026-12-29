-- Runs every time the sender starts, so each statement must be safe to repeat.
-- To keep the setup small, both services use one PostgreSQL. The sender keeps its own
-- tables in its own schema and never reads the ledger.
CREATE SCHEMA IF NOT EXISTS sender;

-- One row for each purchase the sender has promised to deliver. The state is WAITING until
-- the posting service answers, then CHARGED, or REFUSED if it said no.
CREATE TABLE IF NOT EXISTS sender.queued_purchase (
    id          TEXT        PRIMARY KEY,
    customer    TEXT        NOT NULL,
    shop        TEXT        NOT NULL,
    cents       BIGINT      NOT NULL,
    state       TEXT        NOT NULL DEFAULT 'WAITING' CHECK (state IN ('WAITING', 'CHARGED', 'REFUSED')),
    tries       INT         NOT NULL DEFAULT 0,
    saved_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    next_try_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- The sender looks for waiting purchases ten times a second, so that must be fast.
CREATE INDEX IF NOT EXISTS queued_purchase_waiting ON sender.queued_purchase (next_try_at) WHERE state = 'WAITING';

-- The outage page lists one customer's purchases.
CREATE INDEX IF NOT EXISTS queued_purchase_customer ON sender.queued_purchase (customer);

-- The last balance the posting service gave for an account, and when the sender asked for it.
CREATE TABLE IF NOT EXISTS sender.saved_balance (
    account  TEXT        PRIMARY KEY,
    cents    BIGINT      NOT NULL,
    saved_at TIMESTAMPTZ NOT NULL
);
