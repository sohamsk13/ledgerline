package com.sohamsk.ledgerline.domain;

public enum TransferStatus {
    COMPLETED,
    /** The transfer was reversed by a compensating transfer; both stay in the ledger. */
    REVERSED
}
