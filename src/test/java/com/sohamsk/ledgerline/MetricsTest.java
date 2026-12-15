package com.sohamsk.ledgerline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sohamsk.ledgerline.api.AccountResponse;
import com.sohamsk.ledgerline.api.TransferRequest;
import com.sohamsk.ledgerline.domain.OutboxEvent;
import com.sohamsk.ledgerline.repo.AccountRepository;
import com.sohamsk.ledgerline.repo.LedgerEntryRepository;
import com.sohamsk.ledgerline.repo.OutboxEventRepository;
import com.sohamsk.ledgerline.repo.TransferRepository;
import com.sohamsk.ledgerline.service.LedgerException;
import com.sohamsk.ledgerline.service.TransferService;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@ActiveProfiles("test")
class MetricsTest {

    @Autowired
    private TransferService service;
    @Autowired
    private MeterRegistry registry;
    @Autowired
    private AccountRepository accounts;
    @Autowired
    private TransferRepository transfers;
    @Autowired
    private LedgerEntryRepository entries;
    @Autowired
    private OutboxEventRepository outbox;

    private AccountResponse alice;
    private AccountResponse bob;

    @BeforeEach
    void reset() {
        outbox.deleteAll();
        entries.deleteAll();
        transfers.deleteAll();
        accounts.deleteAll();
        alice = service.createAccount("Alice", "INR", 100_000);
        bob = service.createAccount("Bob", "INR", 0);
    }

    private double counter(String name) {
        return registry.get(name).counter().count();
    }

    @Test
    @DisplayName("each outcome increments its own counter so replay rate is observable")
    void countersTrackOutcomes() {
        double completed = counter("ledgerline.transfers.completed");
        double replayed = counter("ledgerline.transfers.replayed");
        double conflicts = counter("ledgerline.transfers.conflict");
        double insufficient = counter("ledgerline.transfers.insufficient_funds");

        service.transfer(new TransferRequest(alice.id(), bob.id(), 1_000, "INR", "one"), "metric-1");
        service.transfer(new TransferRequest(alice.id(), bob.id(), 1_000, "INR", "one"), "metric-1");

        assertThat(counter("ledgerline.transfers.completed") - completed).isEqualTo(1.0);
        assertThat(counter("ledgerline.transfers.replayed") - replayed).isEqualTo(1.0);

        assertThatThrownBy(() -> service.transfer(
                new TransferRequest(alice.id(), bob.id(), 2_000, "INR", "different"), "metric-1"))
                .isInstanceOf(LedgerException.IdempotencyConflict.class);
        assertThat(counter("ledgerline.transfers.conflict") - conflicts).isEqualTo(1.0);

        assertThatThrownBy(() -> service.transfer(
                new TransferRequest(alice.id(), bob.id(), 999_999, "INR", "too much"), "metric-2"))
                .isInstanceOf(LedgerException.InsufficientFunds.class);
        assertThat(counter("ledgerline.transfers.insufficient_funds") - insufficient).isEqualTo(1.0);
    }

    @Test
    @DisplayName("the dead gauge counts events that need a human, and a replay brings it back down")
    void deadGaugeCountsEventsNeedingAHuman() {
        OutboxEvent event = new OutboxEvent(UUID.randomUUID(), "transfer.completed", "{\"id\":\"t-dead\"}");
        for (int attempt = 0; attempt < 5; attempt++) {
            event.markFailed("broker down", Instant.now(), 5);
        }
        outbox.saveAndFlush(event);

        assertThat(registry.get("ledgerline.outbox.dead").gauge().value()).isEqualTo(1.0);

        event.reopen();
        outbox.saveAndFlush(event);

        assertThat(registry.get("ledgerline.outbox.dead").gauge().value()).isZero();
    }

    @Test
    @DisplayName("the outbox gauge reports events that were committed but not yet relayed")
    void outboxGaugeReportsLag() {
        service.transfer(new TransferRequest(alice.id(), bob.id(), 1_000, "INR", "lag"), "metric-3");

        assertThat(registry.get("ledgerline.outbox.unpublished").gauge().value()).isEqualTo(1.0);
    }
}
