package com.sohamsk.ledgerline.api;

import com.sohamsk.ledgerline.domain.Transfer;
import java.time.Instant;
import java.util.UUID;

/**
 * A transfer as the API shows it. {@code reversedBy} is the transfer that undid this one, so a client
 * reading a REVERSED row can follow it to the compensation instead of searching the list for a
 * reference string. It is null for a transfer that was never reversed, and null again once the
 * reversal itself is reversed and this transfer is back in force.
 */
public record TransferResponse(
        UUID id,
        String status,
        UUID fromAccountId,
        UUID toAccountId,
        long amountMinor,
        String currency,
        String reference,
        Instant createdAt,
        UUID reversedBy,
        boolean replayed) {

    public static TransferResponse forTransfer(Transfer transfer, boolean replayed) {
        return new TransferResponse(transfer.getId(), transfer.getStatus().name(), transfer.getFromAccountId(),
                transfer.getToAccountId(), transfer.getAmountMinor(), transfer.getCurrency(),
                transfer.getReference(), transfer.getCreatedAt(), transfer.getReversedBy(), replayed);
    }
}
