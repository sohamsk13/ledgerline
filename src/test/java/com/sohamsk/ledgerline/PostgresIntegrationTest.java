package com.sohamsk.ledgerline;

import static org.assertj.core.api.Assertions.assertThat;

import com.sohamsk.ledgerline.api.AccountResponse;
import com.sohamsk.ledgerline.api.TransferRequest;
import com.sohamsk.ledgerline.api.TransferResponse;
import com.sohamsk.ledgerline.domain.OutboxStatus;
import com.sohamsk.ledgerline.repo.OutboxEventRepository;
import com.sohamsk.ledgerline.service.TransferService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * The posting path against a real PostgreSQL instead of H2.
 *
 * <p>The other tests run on H2 in PostgreSQL mode, which is close enough for behaviour but not for the
 * parts this project leans on: {@code SELECT ... FOR UPDATE}, the unique constraint on the idempotency
 * key, Flyway's migration syntax and the {@code timestamptz} columns. This test boots the real migrations
 * on a throwaway PostgreSQL container and posts money through them.
 *
 * <p>{@code disabledWithoutDocker = true} so a machine with no Docker daemon skips it instead of failing.
 * It is evidence only where it can actually run, and that is CI.
 */
@SpringBootTest
@Testcontainers(disabledWithoutDocker = true)
class PostgresIntegrationTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
    }

    @Autowired
    private TransferService service;
    @Autowired
    private OutboxEventRepository outbox;

    @Test
    void transferPostsBothLedgerLegsAndAnOutboxEventOnRealPostgres() {
        AccountResponse alice = service.createAccount("Alice", "INR", 100_000);
        AccountResponse bob = service.createAccount("Bob", "INR", 0);

        TransferResponse transfer = service.transfer(
                new TransferRequest(alice.id(), bob.id(), 25_000, "INR", "postgres"), "pg-key-1");

        assertThat(transfer.status()).isEqualTo("COMPLETED");
        assertThat(service.accountBalance(alice.id()).balanceMinor()).isEqualTo(75_000);
        assertThat(service.accountBalance(bob.id()).balanceMinor()).isEqualTo(25_000);
        assertThat(outbox.countByStatus(OutboxStatus.PENDING)).isGreaterThanOrEqualTo(1);

        // The unique constraint on the idempotency key is enforced by the real database, not by H2.
        TransferResponse replay = service.transfer(
                new TransferRequest(alice.id(), bob.id(), 25_000, "INR", "postgres"), "pg-key-1");
        assertThat(replay.id()).isEqualTo(transfer.id());
        assertThat(replay.replayed()).isTrue();
        assertThat(service.accountBalance(alice.id()).balanceMinor()).isEqualTo(75_000);
    }
}
