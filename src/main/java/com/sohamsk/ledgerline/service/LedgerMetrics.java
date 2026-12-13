package com.sohamsk.ledgerline.service;

import com.sohamsk.ledgerline.domain.OutboxStatus;
import com.sohamsk.ledgerline.repo.OutboxEventRepository;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;

/**
 * Registers the gauges that describe the health of the ledger over time.
 *
 * <p>The one that matters operationally is outbox lag: rows still PENDING are committed transfers
 * whose events have not reached the rest of the system yet. It counts pending rows, not every row ever
 * written, so a relay that is keeping up reads zero and a stalled relay climbs.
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
        Gauge.builder("ledgerline.outbox.unpublished", outbox,
                        repository -> repository.countByStatus(OutboxStatus.PENDING))
                .description("Outbox events committed but not yet relayed")
                .register(registry);
    }
}
