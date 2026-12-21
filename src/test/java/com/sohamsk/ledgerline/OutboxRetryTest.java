package com.sohamsk.ledgerline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;

import com.sohamsk.ledgerline.api.AccountResponse;
import com.sohamsk.ledgerline.api.TransferRequest;
import com.sohamsk.ledgerline.domain.OutboxEvent;
import com.sohamsk.ledgerline.domain.OutboxStatus;
import com.sohamsk.ledgerline.repo.AccountRepository;
import com.sohamsk.ledgerline.repo.LedgerEntryRepository;
import com.sohamsk.ledgerline.repo.OutboxEventRepository;
import com.sohamsk.ledgerline.repo.TransferRepository;
import com.sohamsk.ledgerline.service.OutboxPublisher;
import com.sohamsk.ledgerline.service.OutboxRelay;
import com.sohamsk.ledgerline.service.TransferService;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@ActiveProfiles("test")
class OutboxRetryTest {

    @Autowired
    private TransferService service;
    @Autowired
    private OutboxPublisher publisher;
    @Autowired
    private OutboxEventRepository outbox;
    @Autowired
    private AccountRepository accounts;
    @Autowired
    private TransferRepository transfers;
    @Autowired
    private LedgerEntryRepository entries;
    @Autowired
    private JdbcTemplate jdbc;

    @MockBean
    private OutboxRelay relay;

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
        service.transfer(new TransferRequest(alice.id(), bob.id(), 1_000, "INR", "outbox"), "outbox-1");
    }

    private OutboxEvent only() {
        return outbox.findAll().get(0);
    }

    private void makeDue() {
        jdbc.update("update outbox_events set next_attempt_at = null");
    }

    @Test
    @DisplayName("a failed relay is retried after a backoff instead of being hammered")
    void failedRelayWaitsForBackoff() throws Exception {
        doThrow(new IllegalStateException("broker down")).when(relay).relay(any());

        assertThat(publisher.publishPending()).isEqualTo(1);

        OutboxEvent event = only();
        assertThat(event.getStatus()).isEqualTo(OutboxStatus.PENDING);
        assertThat(event.getAttempts()).isEqualTo(1);
        assertThat(event.getNextAttemptAt()).isAfter(Instant.now());
        assertThat(event.getLastError()).isEqualTo("broker down");

        assertThat(publisher.publishPending()).isZero();
    }

    @Test
    @DisplayName("the first retry waits one base delay, and the second waits twice it")
    void retriesBackOffFromTheConfiguredBase() throws Exception {
        doThrow(new IllegalStateException("broker down")).when(relay).relay(any());

        publisher.publishPending();
        Instant afterFirst = Instant.now();
        Instant firstWait = only().getNextAttemptAt();

        assertThat(firstWait).isBetween(afterFirst.plusMillis(700), afterFirst.plusMillis(1_500));

        makeDue();
        publisher.publishPending();
        Instant afterSecond = Instant.now();
        Instant secondWait = only().getNextAttemptAt();

        assertThat(secondWait).isBetween(afterSecond.plusMillis(1_700), afterSecond.plusMillis(2_500));
    }

    @Test
    @DisplayName("a relay that recovers marks the event relayed on the next attempt")
    void recoversOnNextAttempt() throws Exception {
        doThrow(new IllegalStateException("broker down")).doNothing().when(relay).relay(any());

        publisher.publishPending();
        makeDue();
        assertThat(publisher.publishPending()).isEqualTo(1);

        OutboxEvent event = only();
        assertThat(event.getStatus()).isEqualTo(OutboxStatus.RELAYED);
        assertThat(event.getPublishedAt()).isNotNull();
        assertThat(event.getAttempts()).isEqualTo(1);
    }

    @Test
    @DisplayName("after the retry budget the event is dead-lettered, kept, and no longer retried")
    void deadLettersAfterRetryBudget() throws Exception {
        doThrow(new IllegalStateException("broker down")).when(relay).relay(any());

        for (int attempt = 0; attempt < 5; attempt++) {
            makeDue();
            publisher.publishPending();
        }

        OutboxEvent event = only();
        assertThat(event.getStatus()).isEqualTo(OutboxStatus.DEAD);
        assertThat(event.getAttempts()).isEqualTo(5);

        makeDue();
        assertThat(publisher.publishPending()).isZero();
        assertThat(only().getStatus()).isEqualTo(OutboxStatus.DEAD);
    }
}
