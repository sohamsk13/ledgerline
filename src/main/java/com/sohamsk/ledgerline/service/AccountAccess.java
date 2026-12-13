package com.sohamsk.ledgerline.service;

import com.sohamsk.ledgerline.domain.Account;
import com.sohamsk.ledgerline.repo.AccountRepository;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Answers one question: is the caller the owner of this account?
 *
 * <p>Kept out of the posting itself. The posting's job is atomic money movement, and ownership is a
 * question asked once, before it. Asking it here rather than inside the transaction also means a
 * caller who does not own the source account is refused before any balance is read, so the transfer
 * endpoint cannot be used to probe another account's funds.
 */
@Component
public class AccountAccess {

    private final AccountRepository accounts;

    public AccountAccess(AccountRepository accounts) {
        this.accounts = accounts;
    }

    public Account requireOwner(UUID accountId, String caller) {
        Account account = accounts.findById(accountId)
                .orElseThrow(() -> new LedgerException.AccountNotFound("No account " + accountId));
        if (!account.getOwnerName().equals(caller)) {
            throw new LedgerException.NotAccountOwner(
                    "Caller " + caller + " does not own account " + accountId);
        }
        return account;
    }
}
