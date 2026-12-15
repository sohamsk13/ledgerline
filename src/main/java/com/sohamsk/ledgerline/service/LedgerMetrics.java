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
 * <p>Two of them matter operationally. Outbox lag: rows still PENDING are committed transfers whose
 * events have not reached the rest of the system yet; it counts pending rows, not every row ever
 * written, so a relay that is keeping up reads zero and a stalled relay climbs. Dead events: rows that
 * used up the retry budget and now need a human, so anything above zero is a page rather than a trend.
 * Both are gauges over the table, so a replay that puts a dead row back also brings the dead count down.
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
        Gauge.builder("ledgerline.outbox.dead", outbox,
                        repository -> repository.countByStatus(OutboxStatus.DEAD))
                .description("Outbox events that used up their retry budget and need a human")
                .register(registry);
    }
}
