package com.sohamsk.ledgerline;

import static org.assertj.core.api.Assertions.assertThat;

import com.sohamsk.ledgerline.api.AccountResponse;
import com.sohamsk.ledgerline.api.TransferRequest;
import com.sohamsk.ledgerline.api.TransferResponse;
import com.sohamsk.ledgerline.repo.AccountRepository;
import com.sohamsk.ledgerline.repo.LedgerEntryRepository;
import com.sohamsk.ledgerline.repo.OutboxEventRepository;
import com.sohamsk.ledgerline.repo.TransferRepository;
import com.sohamsk.ledgerline.service.ReconciliationService;
import com.sohamsk.ledgerline.service.TransferService;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@ActiveProfiles("test")
class ConcurrencyTest {

    private static final int ROUNDS = 20;

    @Autowired
    private TransferService service;
    @Autowired
    private ReconciliationService reconciliation;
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
    private ExecutorService pool;

    @BeforeEach
    void reset() {
        outbox.deleteAll();
        entries.deleteAll();
        transfers.deleteAll();
        accounts.deleteAll();
        alice = service.createAccount("Alice", "INR", 1_000_000);
        bob = service.createAccount("Bob", "INR", 1_000_000);
        pool = Executors.newFixedThreadPool(2);
    }

    @Test
    @DisplayName("opposing transfers between the same two accounts complete instead of deadlocking")
    void opposingTransfersDoNotDeadlock() throws Exception {
        try {
            for (int round = 0; round < ROUNDS; round++) {
                String key = "round-" + round;
                CountDownLatch gate = new CountDownLatch(1);
                Future<TransferResponse> forward = pool.submit(startTogether(gate,
                        new TransferRequest(alice.id(), bob.id(), 1_000, "INR", key), key + "-fwd"));
                Future<TransferResponse> backward = pool.submit(startTogether(gate,
                        new TransferRequest(bob.id(), alice.id(), 1_000, "INR", key), key + "-bwd"));

                gate.countDown();

                assertThat(forward.get(20, TimeUnit.SECONDS).amountMinor()).isEqualTo(1_000);
                assertThat(backward.get(20, TimeUnit.SECONDS).amountMinor()).isEqualTo(1_000);
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(transfers.count()).isEqualTo(ROUNDS * 2L);
        assertThat(service.accountBalance(alice.id()).balanceMinor()).isEqualTo(1_000_000);
        assertThat(service.accountBalance(bob.id()).balanceMinor()).isEqualTo(1_000_000);
        assertThat(reconciliation.reconcile().balanced()).isTrue();
    }

    @Test
    @DisplayName("two identical requests with the same key move the money exactly once")
    void duplicateRequestsMoveMoneyOnce() throws Exception {
        CountDownLatch gate = new CountDownLatch(1);
        TransferRequest request = new TransferRequest(alice.id(), bob.id(), 40_000, "INR", "duplicate");
        try {
            Future<TransferResponse> first = pool.submit(startTogether(gate, request, "same-key"));
            Future<TransferResponse> second = pool.submit(startTogether(gate, request, "same-key"));
            gate.countDown();

            TransferResponse a = first.get(20, TimeUnit.SECONDS);
            TransferResponse b = second.get(20, TimeUnit.SECONDS);

            assertThat(a.id()).isEqualTo(b.id());
        } finally {
            pool.shutdownNow();
        }

        assertThat(transfers.count()).isEqualTo(1);
        assertThat(service.accountBalance(alice.id()).balanceMinor()).isEqualTo(960_000);
        assertThat(service.accountBalance(bob.id()).balanceMinor()).isEqualTo(1_040_000);
        assertThat(entries.count()).isEqualTo(2);
    }

    private Callable<TransferResponse> startTogether(CountDownLatch gate, TransferRequest request, String key) {
        return () -> {
            gate.await(5, TimeUnit.SECONDS);
            return service.transfer(request, key);
        };
    }
}
