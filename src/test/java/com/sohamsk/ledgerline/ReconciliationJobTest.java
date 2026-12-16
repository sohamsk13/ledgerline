package com.sohamsk.ledgerline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sohamsk.ledgerline.api.AccountResponse;
import com.sohamsk.ledgerline.api.ReconciliationReport;
import com.sohamsk.ledgerline.api.TransferRequest;
import com.sohamsk.ledgerline.repo.AccountRepository;
import com.sohamsk.ledgerline.repo.LedgerEntryRepository;
import com.sohamsk.ledgerline.repo.OutboxEventRepository;
import com.sohamsk.ledgerline.repo.TransferRepository;
import com.sohamsk.ledgerline.service.ReconciliationService;
import com.sohamsk.ledgerline.service.TransferService;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ReconciliationJobTest {

    @Autowired
    private TransferService service;
    @Autowired
    private ReconciliationService reconciliation;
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
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private MockMvc mvc;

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

    private double driftedGauge() {
        return registry.get("ledgerline.reconciliation.drifted_accounts").gauge().value();
    }

    @Test
    @DisplayName("a scheduled run leaves the drift gauge at zero when the ledger and balances agree")
    void cleanRunReportsZeroDrift() {
        service.transfer(new TransferRequest(alice.id(), bob.id(), 25_000, "INR", "clean"), "job-1");

        ReconciliationReport report = reconciliation.reconcileOnSchedule();

        assertThat(report.balanced()).isTrue();
        assertThat(driftedGauge()).isZero();
    }

    @Test
    @DisplayName("a scheduled run publishes the number of drifted accounts as a gauge")
    void scheduledRunPublishesDrift() {
        service.transfer(new TransferRequest(alice.id(), bob.id(), 25_000, "INR", "drift"), "job-2");
        // Simulate a bug that moved the cached balance without posting a ledger entry.
        jdbc.update("update accounts set balance_minor = balance_minor + 500 where id = ?", alice.id());

        ReconciliationReport report = reconciliation.reconcileOnSchedule();

        assertThat(report.balanced()).isFalse();
        assertThat(driftedGauge()).isEqualTo(1.0);
    }

    @Test
    @DisplayName("the status endpoint reports the last scheduled run instead of recomputing")
    void statusReportsLastScheduledRun() throws Exception {
        ReconciliationReport report = reconciliation.reconcileOnSchedule();

        mvc.perform(get("/api/v1/reconciliation/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.runAt").value(report.runAt().toString()))
                .andExpect(jsonPath("$.accountsChecked").value(report.accountsChecked()))
                .andExpect(jsonPath("$.drifts.length()").value(0));
    }
}
