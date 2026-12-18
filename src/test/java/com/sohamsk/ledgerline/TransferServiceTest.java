package com.sohamsk.ledgerline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sohamsk.ledgerline.api.AccountResponse;
import com.sohamsk.ledgerline.api.TransferRequest;
import com.sohamsk.ledgerline.api.TransferResponse;
import com.sohamsk.ledgerline.domain.Direction;
import com.sohamsk.ledgerline.domain.LedgerEntry;
import com.sohamsk.ledgerline.repo.AccountRepository;
import com.sohamsk.ledgerline.repo.LedgerEntryRepository;
import com.sohamsk.ledgerline.repo.OutboxEventRepository;
import com.sohamsk.ledgerline.repo.TransferRepository;
import com.sohamsk.ledgerline.service.LedgerException;
import com.sohamsk.ledgerline.service.OutboxPublisher;
import com.sohamsk.ledgerline.service.TransferService;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@ActiveProfiles("test")
class TransferServiceTest {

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
    @Autowired
    private OutboxPublisher publisher;

    private AccountResponse alice;
    private AccountResponse bob;

    @BeforeEach
    void reset() {
        outbox.deleteAll();
        entries.deleteAll();
        transfers.deleteAll();
        accounts.deleteAll();
        alice = service.createAccount("Alice", "INR", 100_000);
        bob = service.createAccount("Bob", "INR", 5_000);
    }

    private TransferRequest request(long amountMinor) {
        return new TransferRequest(alice.id(), bob.id(), amountMinor, "INR", "invoice-42");
    }

    @Test
    @DisplayName("a transfer debits one account, credits the other and posts both ledger legs")
    void movesMoneyAndWritesDoubleEntry() {
        TransferResponse response = service.transfer(request(25_000), "key-1");

        assertThat(service.accountBalance(alice.id()).balanceMinor()).isEqualTo(75_000);
        assertThat(service.accountBalance(bob.id()).balanceMinor()).isEqualTo(30_000);
        assertThat(response.amountMinor()).isEqualTo(25_000);
        assertThat(response.replayed()).isFalse();

        List<LedgerEntry> legs = entries.findByTransferId(response.id());
        assertThat(legs).hasSize(2);
        assertThat(legs).extracting(LedgerEntry::getDirection)
                .containsExactlyInAnyOrder(Direction.DEBIT, Direction.CREDIT);
        assertThat(legs).extracting(LedgerEntry::getAmountMinor).containsOnly(25_000L);
        assertThat(outbox.findUnpublished(PageRequest.of(0, 10))).hasSize(1);
    }

    @Test
    @DisplayName("replaying an idempotency key returns the original transfer without moving money again")
    void replayReturnsOriginalTransfer() {
        TransferResponse first = service.transfer(request(25_000), "key-1");
        TransferResponse second = service.transfer(request(25_000), "key-1");

        assertThat(second.id()).isEqualTo(first.id());
        assertThat(second.replayed()).isTrue();
        assertThat(transfers.count()).isEqualTo(1);
        assertThat(service.accountBalance(alice.id()).balanceMinor()).isEqualTo(75_000);
        assertThat(entries.count()).isEqualTo(2);
    }

    @Test
    @DisplayName("the same key with a different body is rejected instead of being applied")
    void sameKeyDifferentBodyConflicts() {
        service.transfer(request(25_000), "key-1");

        assertThatThrownBy(() -> service.transfer(request(30_000), "key-1"))
                .isInstanceOf(LedgerException.IdempotencyConflict.class);
        assertThat(service.accountBalance(alice.id()).balanceMinor()).isEqualTo(75_000);
        assertThat(transfers.count()).isEqualTo(1);
    }

    @Test
    @DisplayName("a transfer larger than the balance is refused and leaves no trace")
    void insufficientFundsIsRefused() {
        assertThatThrownBy(() -> service.transfer(request(500_000), "key-1"))
                .isInstanceOf(LedgerException.InsufficientFunds.class);

        assertThat(service.accountBalance(alice.id()).balanceMinor()).isEqualTo(100_000);
        assertThat(transfers.count()).isZero();
        assertThat(entries.count()).isZero();
        assertThat(outbox.count()).isZero();
    }

    @Test
    @DisplayName("a transfer that would overflow the receiving balance is refused and leaves no trace")
    void overflowIsRefused() {
        AccountResponse full = service.createAccount("Full", "INR", Long.MAX_VALUE);

        assertThatThrownBy(() -> service.transfer(new TransferRequest(alice.id(), full.id(), 1, "INR", "overflow"),
                "key-overflow"))
                .isInstanceOf(LedgerException.InvalidTransfer.class);

        assertThat(service.accountBalance(alice.id()).balanceMinor()).isEqualTo(100_000);
        assertThat(service.accountBalance(full.id()).balanceMinor()).isEqualTo(Long.MAX_VALUE);
        assertThat(transfers.count()).isZero();
        assertThat(entries.count()).isZero();
    }

    @Test
    @DisplayName("a reversal that would overflow the account it pays back is refused")
    void reversalOverflowIsRefused() {
        AccountResponse full = service.createAccount("Full", "INR", Long.MAX_VALUE);
        TransferResponse forward = service.transfer(
                new TransferRequest(full.id(), bob.id(), 1_000, "INR", "out of full"), "key-out");
        // Put the thousand back so the account it came from sits at the ceiling again; the reversal
        // now has nowhere to land.
        service.transfer(new TransferRequest(bob.id(), full.id(), 1_000, "INR", "back in"), "key-in");
        assertThat(service.accountBalance(full.id()).balanceMinor()).isEqualTo(Long.MAX_VALUE);

        assertThatThrownBy(() -> service.reverse(forward.id()))
                .isInstanceOf(LedgerException.InvalidTransfer.class);

        assertThat(service.accountBalance(full.id()).balanceMinor()).isEqualTo(Long.MAX_VALUE);
        assertThat(service.accountBalance(bob.id()).balanceMinor()).isEqualTo(5_000);
        assertThat(transfers.count()).isEqualTo(2);
    }

    @Test
    @DisplayName("currencies must match on both accounts")
    void currencyMismatchIsRefused() {
        AccountResponse euro = service.createAccount("Carol", "EUR", 10_000);
        TransferRequest mixed = new TransferRequest(alice.id(), euro.id(), 1_000, "INR", null);

        assertThatThrownBy(() -> service.transfer(mixed, "key-1"))
                .isInstanceOf(LedgerException.CurrencyMismatch.class);
    }

    @Test
    @DisplayName("transferring to the same account is refused")
    void selfTransferIsRefused() {
        TransferRequest self = new TransferRequest(alice.id(), alice.id(), 1_000, "INR", null);

        assertThatThrownBy(() -> service.transfer(self, "key-1"))
                .isInstanceOf(LedgerException.InvalidTransfer.class);
    }

    @Test
    @DisplayName("an idempotency key is mandatory")
    void idempotencyKeyIsMandatory() {
        assertThatThrownBy(() -> service.transfer(request(1_000), " "))
                .isInstanceOf(LedgerException.InvalidTransfer.class);
    }

    @Test
    @DisplayName("the outbox publisher marks relayed events as published")
    void outboxPublisherMarksEventsPublished() {
        service.transfer(request(1_000), "key-1");

        int relayed = publisher.publishPending();

        assertThat(relayed).isEqualTo(1);
        assertThat(outbox.findUnpublished(PageRequest.of(0, 10))).isEmpty();
    }
}
