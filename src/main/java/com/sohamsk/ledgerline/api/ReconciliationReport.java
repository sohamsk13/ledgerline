package com.sohamsk.ledgerline.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record ReconciliationReport(
        Instant runAt,
        int accountsChecked,
        List<Drift> drifts,
        List<UnbalancedTransfer> unbalancedTransfers) {

    public boolean balanced() {
        return drifts.isEmpty() && unbalancedTransfers.isEmpty();
    }

    /**
     * One account whose stored balance does not match opening balance plus the net of its ledger
     * entries. A non-zero delta means the balance column has drifted away from the ledger.
     */
    public record Drift(
            UUID accountId,
            long storedBalanceMinor,
            long ledgerBalanceMinor,
            long deltaMinor) {
    }

    /**
     * A transfer whose legs are not a double entry: not one debit and one credit of the same amount.
     * Balances can still agree when a leg is missing from both sides, so this is the check that says
     * the ledger itself is broken rather than the cached balance.
     */
    public record UnbalancedTransfer(
            UUID transferId,
            int debitLegs,
            int creditLegs,
            long debitTotalMinor,
            long creditTotalMinor) {
    }
}
