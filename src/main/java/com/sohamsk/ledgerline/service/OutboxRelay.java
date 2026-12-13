package com.sohamsk.ledgerline.service;

import com.sohamsk.ledgerline.domain.OutboxEvent;

/**
 * The hand-off to whatever consumes ledger events. Anything thrown is treated as a failed relay and
 * retried with backoff, so an implementation must throw rather than swallow.
 */
@FunctionalInterface
public interface OutboxRelay {

    void relay(OutboxEvent event) throws Exception;
}
