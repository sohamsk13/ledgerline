package com.sohamsk.ledgerline.api;

import com.sohamsk.ledgerline.domain.Account;
import java.util.UUID;

/**
 * One row of the account directory the console lists. It deliberately carries no balance: a balance
 * is only readable through {@code GET /accounts/{id}}, which refuses a caller who does not own the
 * account. The console uses this list to find a destination account id, then reads balances for the
 * accounts the current caller owns.
 */
public record AccountSummary(
        UUID id,
        String ownerName,
        String currency) {

    public static AccountSummary from(Account account) {
        return new AccountSummary(account.getId(), account.getOwnerName(), account.getCurrency());
    }
}
