package com.sohamsk.ledgerline.service;

import com.sohamsk.ledgerline.api.ReconciliationReport;
import com.sohamsk.ledgerline.domain.Account;
import com.sohamsk.ledgerline.repo.AccountRepository;
import com.sohamsk.ledgerline.repo.LedgerEntryRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Rebuilds every balance from the ledger and reports accounts whose stored balance disagrees.
 *
 * <p>The balance column is a cache: it exists so a transfer does not have to sum a full history to
 * check funds. The ledger entries are the record. If the two ever disagree, this job says which
 * accounts drifted and by how much, which is the check that catches a bug before a customer does.
 */
@Service
public class ReconciliationService {

    private static final Logger log = LoggerFactory.getLogger(ReconciliationService.class);

    private final AccountRepository accounts;
    private final LedgerEntryRepository entries;
    private final MeterRegistry registry;

    private final AtomicInteger driftedAccounts = new AtomicInteger();
    private final AtomicReference<ReconciliationReport> lastScheduled = new AtomicReference<>();

    public ReconciliationService(AccountRepository accounts, LedgerEntryRepository entries, MeterRegistry registry) {
        this.accounts = accounts;
        this.entries = entries;
        this.registry = registry;
    }

    @PostConstruct
    void registerGauges() {
        Gauge.builder("ledgerline.reconciliation.drifted_accounts", driftedAccounts, AtomicInteger::get)
                .description("Accounts whose stored balance disagreed with the ledger at the last run")
                .register(registry);
    }

    /**
     * Runs the same check on a schedule so drift shows up as a metric instead of waiting for someone to
     * call the endpoint. The gauge is the last run's count; a non-zero value that persists is a bug that
     * needs looking at, not a transient.
     */
    @Scheduled(fixedDelayString = "${ledgerline.reconciliation.interval-ms:300000}")
    public ReconciliationReport reconcileOnSchedule() {
        ReconciliationReport report = reconcile();
        driftedAccounts.set(report.drifts().size());
        lastScheduled.set(report);
        return report;
    }

    /**
     * The last scheduled run, or empty if the schedule has not fired since startup. A gauge shows the
     * drift count but not whether the job is still running at all, and a scheduler that silently stops
     * looks exactly like a healthy ledger.
     */
    public Optional<ReconciliationReport> lastScheduledRun() {
        return Optional.ofNullable(lastScheduled.get());
    }

    @Transactional(readOnly = true)
    public ReconciliationReport reconcile() {
        Map<UUID, Long> netByAccount = new HashMap<>();
        for (LedgerEntryRepository.AccountNet net : entries.netMovementByAccount()) {
            netByAccount.put(net.getAccountId(), net.getNetMinor() == null ? 0L : net.getNetMinor());
        }

        List<Account> all = accounts.findAll();
        List<ReconciliationReport.Drift> drifts = new ArrayList<>();
        for (Account account : all) {
            long expected = account.getOpeningBalanceMinor() + netByAccount.getOrDefault(account.getId(), 0L);
            if (expected != account.getBalanceMinor()) {
                drifts.add(new ReconciliationReport.Drift(account.getId(), account.getBalanceMinor(), expected,
                        account.getBalanceMinor() - expected));
            }
        }

        ReconciliationReport report = new ReconciliationReport(Instant.now(), all.size(), List.copyOf(drifts));
        if (report.balanced()) {
            log.info("reconciliation clean across {} accounts", report.accountsChecked());
        } else {
            log.warn("reconciliation found {} drifted accounts out of {}", drifts.size(), all.size());
        }
        return report;
    }
}
