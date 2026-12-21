package com.sohamsk.ledgerline.service;

import com.sohamsk.ledgerline.domain.OutboxEvent;
import com.sohamsk.ledgerline.repo.OutboxEventRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Relays committed outbox rows.
 *
 * <p>The relay is at-least-once: a row is marked published only after the downstream hand-off, so a
 * crash between the two re-sends rather than drops. A failing hand-off is retried with exponential
 * backoff, and after the retry budget the row is marked DEAD instead of being retried forever or
 * thrown away, which keeps the event and the transfer it describes recoverable.
 */
@Component
public class OutboxPublisher {

    private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);

    private final OutboxEventRepository outbox;
    private final OutboxRelay relay;
    private final MeterRegistry registry;
    private final int maxAttempts;
    private final Duration baseBackoff;

    public OutboxPublisher(OutboxEventRepository outbox, OutboxRelay relay, MeterRegistry registry,
                           @Value("${ledgerline.outbox.max-attempts:5}") int maxAttempts,
                           @Value("${ledgerline.outbox.base-backoff-ms:1000}") long baseBackoffMs) {
        this.outbox = outbox;
        this.relay = relay;
        this.registry = registry;
        this.maxAttempts = maxAttempts;
        this.baseBackoff = Duration.ofMillis(baseBackoffMs);
    }

    @Scheduled(fixedDelayString = "${ledgerline.outbox.publish-interval-ms:5000}")
    @Transactional
    public int publishPending() {
        Instant now = Instant.now();
        List<OutboxEvent> due = outbox.findDue(now, PageRequest.of(0, 100));
        for (OutboxEvent event : due) {
            try {
                relay.relay(event);
                event.markPublished();
                counter("ledgerline.outbox.relayed").increment();
            } catch (Exception failure) {
                boolean dead = event.markFailed(failure.getMessage(), nextAttempt(now, event.getAttempts()),
                        maxAttempts);
                counter(dead ? "ledgerline.outbox.dead_lettered" : "ledgerline.outbox.retried").increment();
                log.warn("relay of {} for aggregate {} failed on attempt {}{}: {}", event.getEventType(),
                        event.getAggregateId(), event.getAttempts(), dead ? " and is now dead" : "",
                        failure.getMessage());
            }
        }
        return due.size();
    }

    /**
     * The wait after a failed attempt: one base delay for the first retry, doubling for each attempt
     * already spent. The count passed in is the attempts before this failure, so the first retry
     * waits the configured base delay rather than twice it.
     */
    private Instant nextAttempt(Instant now, int previousAttempts) {
        long multiplier = 1L << Math.min(previousAttempts, 10);
        return now.plusMillis(baseBackoff.toMillis() * multiplier);
    }

    private Counter counter(String name) {
        return Counter.builder(name).register(registry);
    }
}
