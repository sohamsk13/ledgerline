package com.sohamsk.ledgerline.service;

import com.sohamsk.ledgerline.repo.OutboxEventRepository;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;

/**
 * Registers the gauges that describe the health of the ledger over time.
 *
 * <p>The one that matters operationally is outbox lag: unpublished rows mean committed transfers whose
 * events have not reached the rest of the system yet. A number that keeps climbing is a stalled relay,
 * not a quiet period.
 */
@Component
public class LedgerMetrics {

    private final MeterRegistry registry;
    private final OutboxEventRepository outbox;

    public LedgerMetrics(MeterRegistry registry, OutboxEventRepository outbox) {
        this.registry = registry;
        this.outbox = outbox;
    }

    @PostConstruct
    void registerGauges() {
        Gauge.builder("ledgerline.outbox.unpublished", outbox, OutboxEventRepository::count)
                .description("Outbox events committed but not yet relayed")
                .register(registry);
    }
}
