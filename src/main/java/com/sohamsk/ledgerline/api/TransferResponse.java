package com.sohamsk.ledgerline.api;

import com.sohamsk.ledgerline.domain.Transfer;
import java.time.Instant;
import java.util.UUID;

public record TransferResponse(
        UUID id,
        String status,
        UUID fromAccountId,
        UUID toAccountId,
        long amountMinor,
        String currency,
        String reference,
        Instant createdAt,
        boolean replayed) {

    public static TransferResponse forTransfer(Transfer transfer, boolean replayed) {
        return new TransferResponse(transfer.getId(), transfer.getStatus().name(), transfer.getFromAccountId(),
                transfer.getToAccountId(), transfer.getAmountMinor(), transfer.getCurrency(),
                transfer.getReference(), transfer.getCreatedAt(), replayed);
    }
}
