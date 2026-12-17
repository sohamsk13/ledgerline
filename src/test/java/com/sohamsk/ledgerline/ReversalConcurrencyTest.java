package com.sohamsk.ledgerline;

import static org.assertj.core.api.Assertions.assertThat;

import com.sohamsk.ledgerline.api.AccountResponse;
import com.sohamsk.ledgerline.api.TransferRequest;
import com.sohamsk.ledgerline.api.TransferResponse;
import com.sohamsk.ledgerline.repo.AccountRepository;
import com.sohamsk.ledgerline.repo.LedgerEntryRepository;
import com.sohamsk.ledgerline.repo.OutboxEventRepository;
import com.sohamsk.ledgerline.repo.TransferRepository;
import com.sohamsk.ledgerline.service.LedgerException;
import com.sohamsk.ledgerline.service.ReconciliationService;
import com.sohamsk.ledgerline.service.TransferService;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/**
 * Two reversals of the same transfer, started together, must post the compensating transfer once and
 * answer the other caller with {@code already_reversed}. Reading the original without a lock lets both
 * see it as COMPLETED: the loser then either hits the unique key on the reversal and fails with a 500,
 * or reports insufficient funds because the payee's balance is already back where it started.
 */
@SpringBootTest
@ActiveProfiles("test")
class ReversalConcurrencyTest {

    private static final int ROUNDS = 10;
    private static final long OPENING_ALICE = 1_000_000;
    private static final long OPENING_BOB = 100_000;
    private static final long AMOUNT = 1_000;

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
        alice = service.createAccount("Alice", "INR", OPENING_ALICE);
        bob = service.createAccount("Bob", "INR", OPENING_BOB);
        pool = Executors.newFixedThreadPool(2);
    }

    @AfterEach
    void shutdown() {
        pool.shutdownNow();
    }

    @Test
    @DisplayName("simultaneous reversals of one transfer post once and refuse the other as already reversed")
    void simultaneousReversalsPostOnce() throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            String key = "reversal-race-" + round;
            TransferResponse original = service.transfer(
                    new TransferRequest(alice.id(), bob.id(), AMOUNT, "INR", "race " + round), key);

            CountDownLatch gate = new CountDownLatch(1);
            Future<Object> first = pool.submit(startTogether(gate, original.id()));
            Future<Object> second = pool.submit(startTogether(gate, original.id()));
            gate.countDown();

            Object one = first.get(20, TimeUnit.SECONDS);
            Object other = second.get(20, TimeUnit.SECONDS);

            long posted = count(posted(one), posted(other));
            long refused = count(one instanceof LedgerException.AlreadyReversed,
                    other instanceof LedgerException.AlreadyReversed);

            assertThat(posted).as("round %d posted reversals", round).isEqualTo(1);
            assertThat(refused).as("round %d already_reversed answers", round).isEqualTo(1);
        }

        // One transfer and one reversal per round, four ledger entries per round, balances where they
        // started, and nothing for reconciliation to report.
        assertThat(transfers.count()).isEqualTo(ROUNDS * 2L);
        assertThat(entries.count()).isEqualTo(ROUNDS * 4L);
        assertThat(service.accountBalance(alice.id()).balanceMinor()).isEqualTo(OPENING_ALICE);
        assertThat(service.accountBalance(bob.id()).balanceMinor()).isEqualTo(OPENING_BOB);
        assertThat(reconciliation.reconcile().balanced()).isTrue();
    }

    private boolean posted(Object outcome) {
        return outcome instanceof TransferResponse;
    }

    private long count(boolean first, boolean second) {
        return (first ? 1 : 0) + (second ? 1 : 0);
    }

    private Callable<Object> startTogether(CountDownLatch gate, UUID transferId) {
        return () -> {
            gate.await(5, TimeUnit.SECONDS);
            try {
                return service.reverse(transferId);
            } catch (RuntimeException refusal) {
                return refusal;
            }
        };
    }
}
