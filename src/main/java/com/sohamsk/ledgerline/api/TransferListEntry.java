package com.sohamsk.ledgerline.api;

import com.sohamsk.ledgerline.domain.Transfer;
import java.time.Instant;
import java.util.UUID;

/**
 * A transfer as the console lists it. It repeats the idempotency key and the request body because
 * that is exactly what a client needs to replay the original call and see the ledger answer with the
 * stored transfer instead of moving money twice. {@code reversedBy} is the transfer that undid this
 * one, so a list row marked REVERSED can be followed to its compensation without a second call.
 */
public record TransferListEntry(
        UUID id,
        String status,
        UUID reversedBy,
        UUID fromAccountId,
        UUID toAccountId,
        long amountMinor,
        String currency,
        String reference,
        String idempotencyKey,
        Instant createdAt) {

    public static TransferListEntry from(Transfer transfer) {
        return new TransferListEntry(transfer.getId(), transfer.getStatus().name(), transfer.getReversedBy(),
                transfer.getFromAccountId(), transfer.getToAccountId(), transfer.getAmountMinor(),
                transfer.getCurrency(), transfer.getReference(), transfer.getIdempotencyKey(),
                transfer.getCreatedAt());
    }
}
