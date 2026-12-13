package com.sohamsk.ledgerline.service;

import com.sohamsk.ledgerline.domain.OutboxEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Stand-in for a real broker producer. It logs the event; swap it for a Kafka or SQS producer without
 * touching the publisher.
 */
@Component
public class LoggingOutboxRelay implements OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(LoggingOutboxRelay.class);

    @Override
    public void relay(OutboxEvent event) {
        log.info("relaying {} for aggregate {}: {}", event.getEventType(), event.getAggregateId(),
                event.getPayload());
    }
}
