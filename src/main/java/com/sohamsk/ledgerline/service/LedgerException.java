package com.sohamsk.ledgerline.service;

/** Base type for domain failures that map to a 4xx response. */
public class LedgerException extends RuntimeException {

    private final String code;

    public LedgerException(String code, String message) {
        super(message);
        this.code = code;
    }

    public String getCode() {
        return code;
    }

    public static class AccountNotFound extends LedgerException {
        public AccountNotFound(String message) {
            super("account_not_found", message);
        }
    }

    public static class TransferNotFound extends LedgerException {
        public TransferNotFound(String message) {
            super("transfer_not_found", message);
        }
    }

    public static class InsufficientFunds extends LedgerException {
        public InsufficientFunds(String message) {
            super("insufficient_funds", message);
        }
    }

    public static class CurrencyMismatch extends LedgerException {
        public CurrencyMismatch(String message) {
            super("currency_mismatch", message);
        }
    }

    public static class IdempotencyConflict extends LedgerException {
        public IdempotencyConflict(String message) {
            super("idempotency_conflict", message);
        }
    }

    public static class NotAccountOwner extends LedgerException {
        public NotAccountOwner(String message) {
            super("not_account_owner", message);
        }
    }

    public static class AlreadyReversed extends LedgerException {
        public AlreadyReversed(String message) {
            super("already_reversed", message);
        }
    }

    public static class OutboxEventNotFound extends LedgerException {
        public OutboxEventNotFound(String message) {
            super("outbox_event_not_found", message);
        }
    }

    public static class OutboxNotReplayable extends LedgerException {
        public OutboxNotReplayable(String message) {
            super("outbox_not_replayable", message);
        }
    }

    /** A request parameter the endpoint cannot honour, before any ledger rule is involved. */
    public static class InvalidRequest extends LedgerException {
        public InvalidRequest(String message) {
            super("invalid_request", message);
        }
    }

    public static class InvalidTransfer extends LedgerException {
        public InvalidTransfer(String message) {
            super("invalid_transfer", message);
        }
    }
}
