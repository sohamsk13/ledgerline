package com.sohamsk.ledgerline.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record ReconciliationReport(
        Instant runAt,
        int accountsChecked,
        List<Drift> drifts,
        List<UnbalancedTransfer> unbalancedTransfers,
        List<UnresolvedReversal> unresolvedReversals) {

    public boolean balanced() {
        return drifts.isEmpty() && unbalancedTransfers.isEmpty() && unresolvedReversals.isEmpty();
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

    /**
     * A transfer that says it was reversed but does not name a reversal that exists. The money moved,
     * both legs are there and every balance agrees, so neither check above can see this: the row just
     * points at nothing. {@code reason} is {@code no_reversal_named} when the row is REVERSED with no
     * pointer at all, and {@code reversal_missing} when the pointer names a transfer that is not in
     * the ledger.
     */
    public record UnresolvedReversal(
            UUID transferId,
            UUID reversedBy,
            String reason) {
    }
}
