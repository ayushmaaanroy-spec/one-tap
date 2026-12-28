-- Runs every time the service starts, so each statement must be safe to repeat.
-- A table that already exists is left as it is. After changing one here, run
-- docker compose down and then docker compose up to start with a new database.

-- An entry can only point at an account listed here.
CREATE TABLE IF NOT EXISTS account (
    id TEXT PRIMARY KEY CHECK (length(id) BETWEEN 1 AND 100)
);

-- Outside stands for everywhere that is not one of our accounts. Deposits come from
-- there, so its balance goes below zero. Overdraft fees are paid into fees.
INSERT INTO account (id) VALUES ('outside'), ('fees') ON CONFLICT DO NOTHING;

-- One row each time money moves. A purchase must have an id. A deposit has none.
-- A fee points at its purchase, and a reversal or refund points at the movement it
-- undoes, in because_of. The UNIQUE line means none of them can happen twice.
CREATE TABLE IF NOT EXISTS movement (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    kind        TEXT NOT NULL,
    purchase_id TEXT,
    because_of  BIGINT REFERENCES movement (id),
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    CHECK (kind <> 'PURCHASE' OR purchase_id IS NOT NULL),
    CHECK (kind IN ('DEPOSIT', 'PURCHASE') OR because_of IS NOT NULL),
    UNIQUE (kind, because_of)
);

-- The two sides of a movement: minus for the account the money leaves,
-- plus for the account it reaches. Whole cents, so nothing gets rounded.
CREATE TABLE IF NOT EXISTS entry (
    movement_id  BIGINT NOT NULL REFERENCES movement (id),
    account_id   TEXT   NOT NULL REFERENCES account (id),
    amount_cents BIGINT NOT NULL CHECK (amount_cents <> 0),
    PRIMARY KEY (movement_id, account_id)
);

-- Balances are a sum over one account, so finding its entries must be fast.
CREATE INDEX IF NOT EXISTS entry_account ON entry (account_id);

-- One row for each purchase the fix has accepted. The primary key means the
-- same id cannot be saved twice.
CREATE TABLE IF NOT EXISTS accepted_purchase (
    id       TEXT   PRIMARY KEY,
    customer TEXT   NOT NULL,
    shop     TEXT   NOT NULL,
    cents    BIGINT NOT NULL
);
