package com.sohamsk.ledgerline.service;

import com.sohamsk.ledgerline.api.AccountResponse;
import com.sohamsk.ledgerline.api.TransferRequest;
import com.sohamsk.ledgerline.api.TransferResponse;
import com.sohamsk.ledgerline.domain.Account;
import com.sohamsk.ledgerline.domain.Direction;
import com.sohamsk.ledgerline.domain.LedgerEntry;
import com.sohamsk.ledgerline.domain.OutboxEvent;
import com.sohamsk.ledgerline.domain.Transfer;
import com.sohamsk.ledgerline.repo.AccountRepository;
import com.sohamsk.ledgerline.repo.LedgerEntryRepository;
import com.sohamsk.ledgerline.repo.OutboxEventRepository;
import com.sohamsk.ledgerline.repo.TransferRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TransferService {

    private final AccountRepository accounts;
    private final TransferRepository transfers;
    private final LedgerEntryRepository entries;
    private final OutboxEventRepository outbox;

    public TransferService(AccountRepository accounts, TransferRepository transfers,
                           LedgerEntryRepository entries, OutboxEventRepository outbox) {
        this.accounts = accounts;
        this.transfers = transfers;
        this.entries = entries;
        this.outbox = outbox;
    }

    @Transactional
    public AccountResponse createAccount(String ownerName, String currency, long openingBalanceMinor) {
        Account account = accounts.save(new Account(ownerName, currency.toUpperCase(), openingBalanceMinor));
        return AccountResponse.from(account);
    }

    @Transactional(readOnly = true)
    public AccountResponse accountBalance(UUID accountId) {
        Account account = accounts.findById(accountId)
                .orElseThrow(() -> new LedgerException.AccountNotFound("No account " + accountId));
        return AccountResponse.from(account);
    }

    @Transactional(readOnly = true)
    public TransferResponse transfer(UUID transferId) {
        Transfer transfer = transfers.findById(transferId)
                .orElseThrow(() -> new LedgerException.TransferNotFound("No transfer " + transferId));
        return TransferResponse.forTransfer(transfer, false);
    }

    /**
     * Moves money between two accounts as a single atomic double-entry posting.
     *
     * <p>The idempotency key makes retries safe: the same key with the same body returns the
     * original transfer instead of moving money twice, and the same key with a different body is
     * rejected rather than silently applied.
     */
    @Transactional
    public TransferResponse transfer(TransferRequest request, String idempotencyKey) {
        validate(request, idempotencyKey);
        String requestHash = hash(request);

        var replay = transfers.findByIdempotencyKey(idempotencyKey);
        if (replay.isPresent()) {
            return replay(replay.get(), requestHash, idempotencyKey);
        }

        UUID fromId = request.fromAccountId();
        UUID toId = request.toAccountId();

        // Lock in a stable order so concurrent transfers in opposite directions cannot deadlock.
        boolean fromFirst = fromId.compareTo(toId) < 0;
        Account first = lock(fromFirst ? fromId : toId);
        Account second = lock(fromFirst ? toId : fromId);
        Account from = fromFirst ? first : second;
        Account to = fromFirst ? second : first;

        String currency = request.currency().toUpperCase();
        if (!from.getCurrency().equals(currency) || !to.getCurrency().equals(currency)) {
            throw new LedgerException.CurrencyMismatch(
                    "Transfer currency " + currency + " does not match account currencies "
                            + from.getCurrency() + "/" + to.getCurrency());
        }
        if (from.getBalanceMinor() < request.amountMinor()) {
            throw new LedgerException.InsufficientFunds(
                    "Account " + fromId + " holds " + from.getBalanceMinor() + " minor units, transfer needs "
                            + request.amountMinor());
        }

        from.debit(request.amountMinor());
        to.credit(request.amountMinor());

        Transfer transfer = new Transfer(idempotencyKey, requestHash, fromId, toId, request.amountMinor(),
                currency, request.reference());

        try {
            transfers.saveAndFlush(transfer);
        } catch (DataIntegrityViolationException race) {
            // A concurrent request with the same key won the insert; treat this one as the replay.
            Transfer winner = transfers.findByIdempotencyKey(idempotencyKey)
                    .orElseThrow(() -> race);
            return replay(winner, requestHash, idempotencyKey);
        }

        entries.saveAll(List.of(
                new LedgerEntry(transfer.getId(), fromId, Direction.DEBIT, request.amountMinor()),
                new LedgerEntry(transfer.getId(), toId, Direction.CREDIT, request.amountMinor())));

        outbox.save(new OutboxEvent(transfer.getId(), "transfer.completed", payload(transfer)));

        return TransferResponse.forTransfer(transfer, false);
    }

    private TransferResponse replay(Transfer existing, String requestHash, String idempotencyKey) {
        if (!existing.getRequestHash().equals(requestHash)) {
            throw new LedgerException.IdempotencyConflict(
                    "Idempotency key " + idempotencyKey + " was already used for a different transfer");
        }
        return TransferResponse.forTransfer(existing, true);
    }

    private Account lock(UUID id) {
        return accounts.findWithLockById(id)
                .orElseThrow(() -> new LedgerException.AccountNotFound("No account " + id));
    }

    private void validate(TransferRequest request, String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new LedgerException.InvalidTransfer("Idempotency-Key header is required");
        }
        if (idempotencyKey.length() > 80) {
            throw new LedgerException.InvalidTransfer("Idempotency-Key must be at most 80 characters");
        }
        if (request.amountMinor() <= 0) {
            throw new LedgerException.InvalidTransfer("amountMinor must be positive");
        }
        if (request.fromAccountId().equals(request.toAccountId())) {
            throw new LedgerException.InvalidTransfer("fromAccountId and toAccountId must differ");
        }
    }

    private String hash(TransferRequest request) {
        String material = request.fromAccountId() + "|" + request.toAccountId() + "|" + request.amountMinor()
                + "|" + request.currency().toUpperCase() + "|" + (request.reference() == null ? "" : request.reference());
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(material.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    private String payload(Transfer transfer) {
        return "{\"transferId\":\"" + transfer.getId() + "\",\"fromAccountId\":\"" + transfer.getFromAccountId()
                + "\",\"toAccountId\":\"" + transfer.getToAccountId() + "\",\"amountMinor\":"
                + transfer.getAmountMinor() + ",\"currency\":\"" + transfer.getCurrency() + "\"}";
    }
}
