package com.sohamsk.ledgerline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sohamsk.ledgerline.api.AccountResponse;
import com.sohamsk.ledgerline.api.TransferRequest;
import com.sohamsk.ledgerline.domain.Direction;
import com.sohamsk.ledgerline.domain.Transfer;
import com.sohamsk.ledgerline.domain.TransferStatus;
import com.sohamsk.ledgerline.repo.AccountRepository;
import com.sohamsk.ledgerline.repo.LedgerEntryRepository;
import com.sohamsk.ledgerline.repo.OutboxEventRepository;
import com.sohamsk.ledgerline.repo.TransferRepository;
import com.sohamsk.ledgerline.service.LedgerException;
import com.sohamsk.ledgerline.service.TransferService;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/**
 * The ledger's promises, checked after a long mixed run instead of after one hand-written case.
 *
 * <p>A hand-written test proves the sequence its author thought of. This drives a fixed pseudo-random
 * sequence of transfers, reversals and reversals of reversals, including the ones that fail for
 * insufficient funds, and then asks the questions that have to hold whatever happened: every stored
 * balance equals its opening balance plus the ledger, every transfer is a real double entry, a
 * transfer is marked REVERSED exactly when something reversed it, and no money was created.
 *
 * <p>The seed is fixed so a failure is reproducible; the sequence is long enough to mix operations
 * but short enough to stay a fast unit test.
 */
@SpringBootTest
@ActiveProfiles("test")
class LedgerInvariantTest {

    /** The events that announce a posting: every transfer has exactly one of these. */
    private static final Set<String> POSTING_EVENTS = Set.of("transfer.completed", "transfer.reversed");

    @Autowired
    private TransferService service;
    @Autowired
    private AccountRepository accounts;
    @Autowired
    private TransferRepository transfers;
    @Autowired
    private LedgerEntryRepository entries;
    @Autowired
    private OutboxEventRepository outbox;

    private final Map<UUID, Long> openingBalances = new HashMap<>();

    @BeforeEach
    void reset() {
        outbox.deleteAll();
        entries.deleteAll();
        transfers.deleteAll();
        accounts.deleteAll();
        openingBalances.clear();
    }

    private UUID account(String owner, long opening) {
        AccountResponse created = service.createAccount(owner, "INR", opening);
        openingBalances.put(created.id(), opening);
        return created.id();
    }

    @Test
    @DisplayName("after a mixed run of transfers and reversals the ledger still adds up")
    void ledgerAddsUpAfterAMixedRun() {
        List<UUID> parties = List.of(account("Asha", 50_000), account("Ravi", 20_000), account("Meera", 0));
        Random random = new Random(20261229L);
        List<UUID> sent = new ArrayList<>();

        for (int step = 0; step < 40; step++) {
            UUID from = parties.get(random.nextInt(parties.size()));
            UUID to = parties.get(random.nextInt(parties.size()));
            if (from.equals(to)) {
                continue;
            }

            // Every fourth step is a reversal of an earlier transfer, which can itself fail or be
            // refused as already reversed; those outcomes are part of the run, not errors.
            if (step % 4 == 3 && !sent.isEmpty()) {
                reverseQuietly(sent.get(random.nextInt(sent.size())));
                continue;
            }

            long amount = 1 + random.nextInt(15_000);
            try {
                sent.add(service.transfer(
                        new TransferRequest(from, to, amount, "INR", "step-" + step), "key-" + step).id());
            } catch (LedgerException.InsufficientFunds refused) {
                // A refused transfer must leave nothing behind; the invariants below check that.
            }
        }

        assertBalancesMatchTheLedger();
        assertEveryTransferIsADoubleEntry();
        assertReversalFlagsAgree();
        assertNoMoneyWasCreated();
        assertNoTransferIsReversedTwice(sent);
        assertEveryTransferPublishedExactlyOneEvent();
    }

    /**
     * The outbox row is written in the same transaction as the posting, so a committed transfer can
     * never exist without its event - and a retry that replays an idempotent request must not write a
     * second one. One transfer, one posting event.
     *
     * <p>A transfer whose state changes after it was posted is the one exception: a reversal that is
     * itself reversed puts the transfer back in force, and that change is announced with a
     * {@code transfer.restored} event rather than left for a consumer to infer. Nothing else may be
     * written about a transfer after its posting.
     */
    private void assertEveryTransferPublishedExactlyOneEvent() {
        Map<UUID, List<String>> eventsPerTransfer = new HashMap<>();
        outbox.findAll().forEach(event -> eventsPerTransfer
                .computeIfAbsent(event.getAggregateId(), id -> new ArrayList<>())
                .add(event.getEventType()));

        Set<UUID> transferIds = new HashSet<>();
        for (Transfer transfer : transfers.findAll()) {
            transferIds.add(transfer.getId());
            List<String> events = eventsPerTransfer.getOrDefault(transfer.getId(), List.of());
            assertThat(events.stream().filter(POSTING_EVENTS::contains).count())
                    .as("posting events for transfer %s", transfer.getId())
                    .isEqualTo(1L);
            assertThat(events.stream().filter(type -> !POSTING_EVENTS.contains(type)).toList())
                    .as("later events for transfer %s", transfer.getId())
                    .allMatch("transfer.restored"::equals);
        }
        assertThat(eventsPerTransfer.keySet()).as("an event whose transfer does not exist")
                .isSubsetOf(transferIds);
    }

    /**
     * A transfer that was reversed once, and whose reversal was itself reversed, is COMPLETED again
     * with nothing pointing at the earlier reversal. Whatever the run above produced, asking for a
     * second reversal of any transfer that already has one must be refused, not paid out again.
     */
    private void assertNoTransferIsReversedTwice(List<UUID> sent) {
        Set<UUID> alreadyReversed = new HashSet<>();
        for (Transfer transfer : transfers.findAll()) {
            if (transfer.getIdempotencyKey().startsWith("reversal:")) {
                alreadyReversed.add(UUID.fromString(transfer.getIdempotencyKey().substring("reversal:".length())));
            }
        }

        int checked = 0;
        for (UUID transferId : sent) {
            if (!alreadyReversed.contains(transferId)) {
                continue;
            }
            checked++;
            assertThatThrownBy(() -> service.reverse(transferId))
                    .as("a second reversal of %s", transferId)
                    .isInstanceOf(LedgerException.AlreadyReversed.class);
        }
        // Otherwise this assertion proves nothing: the run has to reach the state it guards.
        assertThat(checked).as("the run must reverse at least one transfer").isGreaterThan(0);
    }

    private void reverseQuietly(UUID transferId) {
        try {
            service.reverse(transferId);
        } catch (LedgerException refused) {
            // Already reversed, or the payee no longer holds the money. Both are legal answers.
        }
    }

    private void assertBalancesMatchTheLedger() {
        Map<UUID, Long> net = new HashMap<>();
        entries.netMovementByAccount().forEach(row -> net.put(row.getAccountId(), row.getNetMinor()));

        accounts.findAll().forEach(account -> {
            long expected = openingBalances.get(account.getId()) + net.getOrDefault(account.getId(), 0L);
            assertThat(account.getBalanceMinor())
                    .as("stored balance of %s against opening plus ledger", account.getOwnerName())
                    .isEqualTo(expected);
        });
    }

    private void assertEveryTransferIsADoubleEntry() {
        Map<UUID, Map<Direction, long[]>> legs = new HashMap<>();
        entries.legTotalsByTransfer().forEach(row -> legs
                .computeIfAbsent(row.getTransferId(), id -> new HashMap<>())
                .put(row.getDirection(), new long[] {row.getLegs(), row.getTotalMinor()}));

        transfers.findAll().forEach(transfer -> {
            Map<Direction, long[]> perDirection = legs.get(transfer.getId());
            assertThat(perDirection).as("legs for transfer %s", transfer.getId()).isNotNull();
            assertThat(perDirection.get(Direction.DEBIT)).as("one debit leg").isNotNull();
            assertThat(perDirection.get(Direction.CREDIT)).as("one credit leg").isNotNull();
            assertThat(perDirection.get(Direction.DEBIT)[0]).isEqualTo(1L);
            assertThat(perDirection.get(Direction.CREDIT)[0]).isEqualTo(1L);
            assertThat(perDirection.get(Direction.DEBIT)[1]).isEqualTo(transfer.getAmountMinor());
            assertThat(perDirection.get(Direction.CREDIT)[1]).isEqualTo(transfer.getAmountMinor());
        });
    }

    private void assertReversalFlagsAgree() {
        Set<UUID> reversalIds = new HashSet<>();
        for (Transfer transfer : transfers.findAll()) {
            if (transfer.getReversedBy() != null) {
                reversalIds.add(transfer.getReversedBy());
                assertThat(transfer.getStatus()).as("a transfer with a reversal is REVERSED").isEqualTo(TransferStatus.REVERSED);
            } else {
                assertThat(transfer.getStatus()).as("a transfer without a reversal is not REVERSED")
                        .isEqualTo(TransferStatus.COMPLETED);
            }
        }

        transfers.findAll().forEach(transfer -> assertThat(reversalIds.contains(transfer.getId()))
                .as("a transfer nothing points at is not a reversal")
                .isEqualTo(transfer.getIdempotencyKey().startsWith("reversal:")));
    }

    private void assertNoMoneyWasCreated() {
        long opening = openingBalances.values().stream().mapToLong(Long::longValue).sum();
        long stored = accounts.findAll().stream().mapToLong(account -> account.getBalanceMinor()).sum();
        assertThat(stored).as("sum of balances against sum of opening balances").isEqualTo(opening);
    }
}
