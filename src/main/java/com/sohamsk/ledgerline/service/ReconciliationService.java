package com.sohamsk.ledgerline.service;

import com.sohamsk.ledgerline.api.ReconciliationReport;
import com.sohamsk.ledgerline.domain.Account;
import com.sohamsk.ledgerline.domain.Direction;
import com.sohamsk.ledgerline.domain.Transfer;
import com.sohamsk.ledgerline.domain.TransferStatus;
import com.sohamsk.ledgerline.repo.AccountRepository;
import com.sohamsk.ledgerline.repo.LedgerEntryRepository;
import com.sohamsk.ledgerline.repo.TransferRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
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
    private final TransferRepository transfers;
    private final MeterRegistry registry;

    private final AtomicInteger driftedAccounts = new AtomicInteger();
    private final AtomicReference<ReconciliationReport> lastScheduled = new AtomicReference<>();

    public ReconciliationService(AccountRepository accounts, LedgerEntryRepository entries,
                                 TransferRepository transfers, MeterRegistry registry) {
        this.accounts = accounts;
        this.entries = entries;
        this.transfers = transfers;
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

    /**
     * Transfers whose legs are not a double entry. The balance check above sees the money disagree
     * when a leg goes missing, but it can only name the accounts that drifted; this names the
     * transfer that broke, which is the thing someone has to look at.
     */
    @Transactional(readOnly = true)
    public List<ReconciliationReport.UnbalancedTransfer> unbalancedTransfers() {
        Map<UUID, long[]> debits = new HashMap<>();
        Map<UUID, long[]> credits = new HashMap<>();
        for (LedgerEntryRepository.TransferLegTotal total : entries.legTotalsByTransfer()) {
            long legs = total.getLegs() == null ? 0 : total.getLegs();
            long amount = total.getTotalMinor() == null ? 0 : total.getTotalMinor();
            if (total.getDirection() == Direction.DEBIT) {
                debits.put(total.getTransferId(), new long[] {legs, amount});
            } else {
                credits.put(total.getTransferId(), new long[] {legs, amount});
            }
        }

        List<ReconciliationReport.UnbalancedTransfer> unbalanced = new ArrayList<>();
        Set<UUID> ids = new HashSet<>(debits.keySet());
        ids.addAll(credits.keySet());
        for (UUID id : ids) {
            long[] debit = debits.getOrDefault(id, new long[] {0, 0});
            long[] credit = credits.getOrDefault(id, new long[] {0, 0});
            if (debit[0] != 1 || credit[0] != 1 || debit[1] != credit[1]) {
                unbalanced.add(new ReconciliationReport.UnbalancedTransfer(id, (int) debit[0], (int) credit[0],
                        debit[1], credit[1]));
            }
        }
        return unbalanced;
    }

    /**
     * Transfers that say they were reversed but do not name a reversal that is in the ledger. This is
     * the one broken state the two checks above cannot reach: the money moved, both legs are there and
     * every balance agrees, so the row simply points at nothing and the client's link to the
     * compensating transfer goes nowhere. It takes a bug or a hand-edited row to produce, which is
     * exactly the kind of thing a reconciliation job is for.
     */
    @Transactional(readOnly = true)
    public List<ReconciliationReport.UnresolvedReversal> unresolvedReversals() {
        List<Transfer> all = transfers.findAll();
        Set<UUID> known = new HashSet<>();
        for (Transfer transfer : all) {
            known.add(transfer.getId());
        }

        List<ReconciliationReport.UnresolvedReversal> unresolved = new ArrayList<>();
        for (Transfer transfer : all) {
            if (transfer.getStatus() != TransferStatus.REVERSED) {
                continue;
            }
            UUID reversal = transfer.getReversedBy();
            if (reversal == null) {
                unresolved.add(new ReconciliationReport.UnresolvedReversal(transfer.getId(), null,
                        "no_reversal_named"));
            } else if (!known.contains(reversal)) {
                unresolved.add(new ReconciliationReport.UnresolvedReversal(transfer.getId(), reversal,
                        "reversal_missing"));
            }
        }
        return unresolved;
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

        ReconciliationReport report = new ReconciliationReport(Instant.now(), all.size(), List.copyOf(drifts),
                unbalancedTransfers(), unresolvedReversals());
        if (report.balanced()) {
            log.info("reconciliation clean across {} accounts", report.accountsChecked());
        } else {
            log.warn("reconciliation found {} drifted accounts out of {}", drifts.size(), all.size());
        }
        return report;
    }
}
