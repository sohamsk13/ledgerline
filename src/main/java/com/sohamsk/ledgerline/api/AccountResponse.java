package com.sohamsk.ledgerline.api;

import com.sohamsk.ledgerline.domain.Account;
import java.util.UUID;

public record AccountResponse(
        UUID id,
        String ownerName,
        String currency,
        long balanceMinor) {

    public static AccountResponse from(Account account) {
        return new AccountResponse(account.getId(), account.getOwnerName(), account.getCurrency(),
                account.getBalanceMinor());
    }
}
