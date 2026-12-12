-- Reconciliation needs to know where an account started. Without this column the opening balance
-- looks like drift the first time balances are rebuilt from ledger entries.
ALTER TABLE accounts ADD COLUMN opening_balance_minor BIGINT NOT NULL DEFAULT 0;
UPDATE accounts SET opening_balance_minor = balance_minor;
