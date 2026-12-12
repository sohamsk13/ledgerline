package com.sohamsk.ledgerline.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record ReconciliationReport(
        Instant runAt,
        int accountsChecked,
        List<Drift> drifts) {

    public boolean balanced() {
        return drifts.isEmpty();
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
}
