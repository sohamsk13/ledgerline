package com.sohamsk.ledgerline;

import static org.assertj.core.api.Assertions.assertThat;

import com.sohamsk.ledgerline.api.AccountResponse;
import com.sohamsk.ledgerline.api.ReconciliationReport;
import com.sohamsk.ledgerline.api.TransferRequest;
import com.sohamsk.ledgerline.repo.AccountRepository;
import com.sohamsk.ledgerline.repo.LedgerEntryRepository;
import com.sohamsk.ledgerline.repo.OutboxEventRepository;
import com.sohamsk.ledgerline.repo.TransferRepository;
import com.sohamsk.ledgerline.service.ReconciliationService;
import com.sohamsk.ledgerline.service.TransferService;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@ActiveProfiles("test")
class ReconciliationTest {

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
    @Autowired
    private JdbcTemplate jdbc;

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

    @Test
    @DisplayName("after real transfers every stored balance matches the ledger")
    void cleanAfterTransfers() {
        service.transfer(new TransferRequest(alice.id(), bob.id(), 25_000, "INR", "one"), "key-1");
        service.transfer(new TransferRequest(bob.id(), alice.id(), 5_000, "INR", "two"), "key-2");

        ReconciliationReport report = reconciliation.reconcile();

        assertThat(report.balanced()).isTrue();
        assertThat(report.accountsChecked()).isEqualTo(2);
        assertThat(report.drifts()).isEmpty();
    }

    @Test
    @DisplayName("a transfer that lost a leg is named, not just left as two drifted accounts")
    void reportsATransferWithoutBothLegs() {
        var transfer = service.transfer(new TransferRequest(alice.id(), bob.id(), 25_000, "INR", "one"), "key-1");
        // Drop one leg, as a bug that posts half a transfer would. The balance check notices the money
        // disagree, but it can only say which accounts drifted; it cannot say which transfer broke.
        jdbc.update("delete from ledger_entries where direction = 'CREDIT'");

        ReconciliationReport report = reconciliation.reconcile();

        assertThat(report.balanced()).isFalse();
        assertThat(report.unbalancedTransfers()).hasSize(1);
        ReconciliationReport.UnbalancedTransfer broken = report.unbalancedTransfers().get(0);
        assertThat(broken.transferId()).isEqualTo(transfer.id());
        assertThat(broken.debitLegs()).isEqualTo(1);
        assertThat(broken.creditLegs()).isZero();
        assertThat(broken.debitTotalMinor()).isEqualTo(25_000);
        assertThat(broken.creditTotalMinor()).isZero();
    }

    @Test
    @DisplayName("a clean run reports no unbalanced transfers")
    void cleanRunHasNoUnbalancedTransfers() {
        service.transfer(new TransferRequest(alice.id(), bob.id(), 25_000, "INR", "one"), "key-1");
        service.reverse(transfers.findAll().get(0).getId());

        ReconciliationReport report = reconciliation.reconcile();

        assertThat(report.unbalancedTransfers()).isEmpty();
        assertThat(report.balanced()).isTrue();
    }

    @Test
    @DisplayName("a balance that drifted away from the ledger is reported with the exact delta")
    void reportsDrift() {
        service.transfer(new TransferRequest(alice.id(), bob.id(), 25_000, "INR", "one"), "key-1");
        // Simulate a bug that moved the cached balance without posting a ledger entry.
        jdbc.update("update accounts set balance_minor = balance_minor + 700 where id = ?", alice.id());

        ReconciliationReport report = reconciliation.reconcile();

        assertThat(report.balanced()).isFalse();
        assertThat(report.drifts()).hasSize(1);
        ReconciliationReport.Drift drift = report.drifts().get(0);
        assertThat(drift.accountId()).isEqualTo(alice.id());
        assertThat(drift.deltaMinor()).isEqualTo(700);
        assertThat(drift.storedBalanceMinor() - drift.ledgerBalanceMinor()).isEqualTo(700);
    }

    @Test
    @DisplayName("a transfer marked reversed whose reversal is not in the ledger is named")
    void reportsAReversalThatDoesNotExist() {
        var transfer = service.transfer(new TransferRequest(alice.id(), bob.id(), 25_000, "INR", "one"), "key-1");
        service.reverse(transfer.id());
        // A pointer written to the wrong id, or a reversal row deleted by hand. The money moved and
        // both legs are there, so the balance and leg checks both pass and only this check sees it.
        jdbc.update("update transfers set reversed_by = ? where id = ?", UUID.randomUUID(), transfer.id());

        ReconciliationReport report = reconciliation.reconcile();

        assertThat(report.balanced()).isFalse();
        assertThat(report.unresolvedReversals()).hasSize(1);
        ReconciliationReport.UnresolvedReversal unresolved = report.unresolvedReversals().get(0);
        assertThat(unresolved.transferId()).isEqualTo(transfer.id());
        assertThat(unresolved.reversedBy()).isNotNull();
        assertThat(unresolved.reason()).isEqualTo("reversal_missing");
    }

    @Test
    @DisplayName("a transfer marked reversed with no reversal named at all is reported too")
    void reportsAReversedTransferWithNoPointer() {
        var transfer = service.transfer(new TransferRequest(alice.id(), bob.id(), 25_000, "INR", "one"), "key-1");
        service.reverse(transfer.id());
        jdbc.update("update transfers set reversed_by = null where id = ?", transfer.id());

        ReconciliationReport report = reconciliation.reconcile();

        assertThat(report.balanced()).isFalse();
        assertThat(report.unresolvedReversals()).hasSize(1);
        assertThat(report.unresolvedReversals().get(0).transferId()).isEqualTo(transfer.id());
        assertThat(report.unresolvedReversals().get(0).reason()).isEqualTo("no_reversal_named");
    }
}
