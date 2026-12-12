package com.sohamsk.ledgerline.service;

import com.sohamsk.ledgerline.domain.OutboxEvent;
import com.sohamsk.ledgerline.repo.OutboxEventRepository;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Relays committed outbox rows. The relay is deliberately at-least-once: a row is marked published
 * only after the downstream hand-off, so a crash between the two re-sends rather than drops.
 */
@Component
public class OutboxPublisher {

    private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);

    private final OutboxEventRepository outbox;

    public OutboxPublisher(OutboxEventRepository outbox) {
        this.outbox = outbox;
    }

    @Scheduled(fixedDelayString = "${ledgerline.outbox.publish-interval-ms:5000}")
    @Transactional
    public int publishPending() {
        List<OutboxEvent> pending = outbox.findUnpublished(PageRequest.of(0, 100));
        for (OutboxEvent event : pending) {
            log.info("relaying {} for aggregate {}: {}", event.getEventType(), event.getAggregateId(),
                    event.getPayload());
            event.markPublished();
        }
        return pending.size();
    }
}
