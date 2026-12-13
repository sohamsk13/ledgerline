package com.sohamsk.ledgerline.domain;

public enum OutboxStatus {
    /** Committed with the transfer, waiting to be relayed. */
    PENDING,
    /** Handed off downstream. */
    RELAYED,
    /** Failed more times than the retry budget allows. Needs a human. */
    DEAD
}
