package com.sohamsk.ledgerline.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sohamsk.ledgerline.api.AccountResponse;
import com.sohamsk.ledgerline.api.AccountSummary;
import com.sohamsk.ledgerline.api.TransferRequest;
import com.sohamsk.ledgerline.api.TransferListEntry;
import com.sohamsk.ledgerline.api.TransferResponse;
import com.sohamsk.ledgerline.domain.Account;
import com.sohamsk.ledgerline.domain.Direction;
import com.sohamsk.ledgerline.domain.LedgerEntry;
import com.sohamsk.ledgerline.domain.OutboxEvent;
import com.sohamsk.ledgerline.domain.Transfer;
import com.sohamsk.ledgerline.domain.TransferStatus;
import com.sohamsk.ledgerline.repo.AccountRepository;
import com.sohamsk.ledgerline.repo.LedgerEntryRepository;
import com.sohamsk.ledgerline.repo.OutboxEventRepository;
import com.sohamsk.ledgerline.repo.TransferRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class TransferService {

    /** Transfers per page when the caller does not ask for a size. */
    private static final int DEFAULT_PAGE_SIZE = 100;

    private static final ObjectMapper JSON = new ObjectMapper();

    /** The two directions the transfer list can be read in. */
    private static final String SENT = "sent";
    private static final String RECEIVED = "received";

    /** The largest page a caller can ask for, so the list cannot be pulled in one unbounded query. */
    private static final int MAX_PAGE_SIZE = 500;

    private final AccountRepository accounts;
    private final TransferRepository transfers;
    private final LedgerEntryRepository entries;
    private final OutboxEventRepository outbox;
    private final TransactionTemplate transaction;
    private final MeterRegistry registry;

    public TransferService(AccountRepository accounts, TransferRepository transfers,
                           LedgerEntryRepository entries, OutboxEventRepository outbox,
                           TransactionTemplate transaction, MeterRegistry registry) {
        this.accounts = accounts;
        this.transfers = transfers;
        this.entries = entries;
        this.outbox = outbox;
        this.transaction = transaction;
        this.registry = registry;
    }

    @Transactional
    public AccountResponse createAccount(String ownerName, String currency, long openingBalanceMinor) {
        String code = currency.toUpperCase();
        requireIsoCurrency(code);
        Account account = accounts.save(new Account(ownerName, code, openingBalanceMinor));
        return AccountResponse.from(account);
    }

    /**
     * A ledger holds money in a real currency, so a three-letter code the runtime does not know is
     * refused here rather than stored and rendered as a broken amount later.
     */
    private static void requireIsoCurrency(String code) {
        try {
            Currency.getInstance(code);
        } catch (IllegalArgumentException unknown) {
            throw new LedgerException.InvalidRequest(code + " is not an ISO 4217 currency code");
        }
    }

    /**
     * The account directory: who holds an account and in which currency, without balances. Balances
     * stay behind the per-account endpoint, which checks ownership.
     */
    @Transactional(readOnly = true)
    public List<AccountSummary> accountDirectory() {
        return accountDirectory(null, null, null);
    }

    /**
     * One page of the account directory, in the same order as before: by owner name, then id. A
     * directory with no bound was the last list in the API that could be pulled whole, and the id is
     * part of the cursor because owner names are not unique.
     */
    public List<AccountSummary> accountDirectory(String before, UUID beforeId, Integer limit) {
        if ((before == null) != (beforeId == null)) {
            throw new LedgerException.InvalidRequest("before and beforeId must be given together");
        }
        if (limit != null && limit < 1) {
            throw new LedgerException.InvalidRequest("limit must be at least 1");
        }

        int size = limit == null ? DEFAULT_PAGE_SIZE : Math.min(limit, MAX_PAGE_SIZE);
        List<Account> page = before == null
                ? accounts.findAllByOrderByOwnerNameAscIdAsc(PageRequest.of(0, size))
                : accounts.findDirectoryAfter(before, beforeId, PageRequest.of(0, size));
        return page.stream()
                .map(AccountSummary::from)
                .toList();
    }

    /** The transfers this caller sent, newest first, with the key needed to replay each one. */
    @Transactional(readOnly = true)
    public List<TransferListEntry> transfersSentBy(String caller) {
        return transfersSentBy(caller, null, null);
    }

    /**
     * Transfers the caller sent, newest first, one page at a time. {@code limit} is capped so a caller
     * cannot ask for an unbounded list. {@code before} is the {@code createdAt} of the last entry of
     * the page the caller already has, which is how a client walks back past the first page.
     */
    public List<TransferListEntry> transfersSentBy(String caller, Integer limit, Instant before) {
        return transfersSentBy(caller, limit, before, null);
    }

    /**
     * Transfers the caller sent, newest first, one page at a time. {@code limit} must be at least 1 and
     * is capped at {@link #MAX_PAGE_SIZE}, so a caller can neither ask for an unbounded list nor send a
     * limit that silently means something else. The cursor is the last entry of the page the caller already
     * has: its {@code createdAt} and its id together, because timestamps are not unique and a
     * boundary drawn on the timestamp alone would drop the rest of a tie.
     */
    public List<TransferListEntry> transfersSentBy(String caller, Integer limit, Instant before, UUID beforeId) {
        return transfersFor(caller, SENT, limit, before, beforeId);
    }

    /**
     * One page of the caller's transfers in one direction. {@code sent} is what the caller paid out of
     * an account they own; {@code received} is what arrived in one. The two are separate lists rather
     * than one merged history because a caller reading their own statement expects to choose which
     * side they are looking at, and a bad direction is refused instead of being treated as the default.
     */
    public List<TransferListEntry> transfersFor(String caller, String direction, Integer limit, Instant before,
                                                UUID beforeId) {
        if (!SENT.equals(direction) && !RECEIVED.equals(direction)) {
            throw new LedgerException.InvalidRequest("direction must be \"sent\" or \"received\"");
        }
        if ((before == null) != (beforeId == null)) {
            throw new LedgerException.InvalidTransfer("before and beforeId must be given together");
        }
        if (limit != null && limit < 1) {
            throw new LedgerException.InvalidRequest("limit must be at least 1");
        }

        int size = limit == null ? DEFAULT_PAGE_SIZE : Math.min(limit, MAX_PAGE_SIZE);
        boolean received = RECEIVED.equals(direction);
        List<Transfer> page;
        if (received) {
            page = before == null
                    ? transfers.findReceivedBy(caller, PageRequest.of(0, size))
                    : transfers.findReceivedByBefore(caller, before, beforeId, PageRequest.of(0, size));
        } else {
            page = before == null
                    ? transfers.findSentBy(caller, PageRequest.of(0, size))
                    : transfers.findSentByBefore(caller, before, beforeId, PageRequest.of(0, size));
        }
        return page.stream()
                .map(TransferListEntry::from)
                .toList();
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
     *
     * <p>The posting runs in an explicit transaction so a duplicate that loses the race on the
     * unique key can be caught outside it. Catching inside the same transaction would leave it
     * marked rollback-only and the re-read would fail.
     */
    public TransferResponse transfer(TransferRequest request, String idempotencyKey) {
        validate(request, idempotencyKey);
        String requestHash = hash(request);

        Optional<Transfer> replay = transfers.findByIdempotencyKey(idempotencyKey);
        if (replay.isPresent()) {
            return replay(replay.get(), requestHash, idempotencyKey);
        }

        Timer.Sample sample = Timer.start(this.registry);
        try {
            TransferResponse response = transaction.execute(status -> post(request, requestHash, idempotencyKey));
            sample.stop(this.registry.timer("ledgerline.transfers.duration"));
            return response;
        } catch (DataIntegrityViolationException race) {
            sample.stop(this.registry.timer("ledgerline.transfers.duration"));
            Transfer winner = transfers.findByIdempotencyKey(idempotencyKey)
                    .orElseThrow(() -> new IllegalStateException(
                            "Idempotency key " + idempotencyKey + " conflicted but no transfer was stored", race));
            return replay(winner, requestHash, idempotencyKey);
        }
    }

    private TransferResponse post(TransferRequest request, String requestHash, String idempotencyKey) {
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
            count("ledgerline.transfers.insufficient_funds");
            throw new LedgerException.InsufficientFunds(
                    "Account " + fromId + " holds " + from.getBalanceMinor() + " minor units, transfer needs "
                            + request.amountMinor());
        }
        // A balance is a long. Crediting past Long.MAX_VALUE would wrap it negative, so the posting
        // is refused here with the caller's answer rather than surfacing as a corrupted balance.
        if (to.getBalanceMinor() > Long.MAX_VALUE - request.amountMinor()) {
            throw new LedgerException.InvalidTransfer("Transfer of " + request.amountMinor()
                    + " minor units would push account " + toId + " past the largest balance this ledger can hold");
        }

        from.debit(request.amountMinor());
        to.credit(request.amountMinor());

        Transfer transfer = new Transfer(idempotencyKey, requestHash, fromId, toId, request.amountMinor(),
                currency, request.reference());
        transfers.saveAndFlush(transfer);

        entries.saveAll(List.of(
                new LedgerEntry(transfer.getId(), fromId, Direction.DEBIT, request.amountMinor()),
                new LedgerEntry(transfer.getId(), toId, Direction.CREDIT, request.amountMinor())));

        outbox.save(new OutboxEvent(transfer.getId(), "transfer.completed", payload(transfer)));
        count("ledgerline.transfers.completed");

        return TransferResponse.forTransfer(transfer, false);
    }

    /**
     * Reverses a completed transfer with a compensating transfer in the opposite direction.
     *
     * <p>Nothing is deleted or edited: the original keeps its entries and its amounts, is marked
     * {@code REVERSED} and points at the transfer that reversed it, and the compensating transfer
     * carries its own entries. Both balances and the ledger invariant therefore stay consistent,
     * and the history still shows what happened.
     *
     * <p>The payee has to hold the money: a reversal is a real posting, not a rollback of one, so it
     * can fail with insufficient funds exactly like any other transfer.
     */
    @Transactional
    public TransferResponse reverse(UUID transferId) {
        // Locked, not just read: a second reversal arriving at the same moment must see REVERSED
        // rather than race the first one into the unique key on the compensating transfer.
        Transfer original = transfers.findWithLockById(transferId)
                .orElseThrow(() -> new LedgerException.TransferNotFound("No transfer " + transferId));
        if (original.getStatus() == TransferStatus.REVERSED) {
            throw new LedgerException.AlreadyReversed("Transfer " + transferId + " is already reversed by "
                    + original.getReversedBy());
        }
        // A transfer whose reversal was itself reversed is COMPLETED again, and its reversedBy is
        // cleared, so the check above no longer sees that it was ever undone. The reversal row is
        // still there under a fixed idempotency key, and it is the only record of that: without this
        // check the second reversal would be built with the same key and die on the unique index,
        // answering 500. Refuse it instead. The endpoint takes no idempotency key from the caller,
        // so a repeated request must never be able to move the same money out twice.
        if (transfers.findByIdempotencyKey("reversal:" + transferId).isPresent()) {
            throw new LedgerException.AlreadyReversed("Transfer " + transferId
                    + " was already reversed once, and that reversal was itself reversed; it is in force "
                    + "again and will not be reversed a second time");
        }
        UUID fromId = original.getFromAccountId();
        UUID toId = original.getToAccountId();
        long amount = original.getAmountMinor();
        String currency = original.getCurrency();

        // Same stable lock order as a normal transfer, so a reversal cannot deadlock against one.
        boolean fromFirst = fromId.compareTo(toId) < 0;
        Account first = lock(fromFirst ? fromId : toId);
        Account second = lock(fromFirst ? toId : fromId);
        Account payer = fromFirst ? first : second;
        Account payee = fromFirst ? second : first;

        if (payee.getBalanceMinor() < amount) {
            count("ledgerline.transfers.insufficient_funds");
            throw new LedgerException.InsufficientFunds(
                    "Account " + toId + " holds " + payee.getBalanceMinor() + " minor units, reversal needs " + amount);
        }
        if (payer.getBalanceMinor() > Long.MAX_VALUE - amount) {
            throw new LedgerException.InvalidTransfer("Reversal of " + amount + " minor units would push account "
                    + fromId + " past the largest balance this ledger can hold");
        }

        payee.debit(amount);
        payer.credit(amount);

        String reference = "reversal of " + transferId;
        String requestHash = hash(new TransferRequest(toId, fromId, amount, currency, reference));
        Transfer reversal = new Transfer("reversal:" + transferId, requestHash, toId, fromId, amount, currency,
                reference);
        transfers.saveAndFlush(reversal);

        entries.saveAll(List.of(
                new LedgerEntry(reversal.getId(), toId, Direction.DEBIT, amount),
                new LedgerEntry(reversal.getId(), fromId, Direction.CREDIT, amount)));

        original.markReversed(reversal.getId());
        // If the transfer being reversed is itself a reversal, undoing it puts the transfer it
        // undid back in force. Leaving that one marked REVERSED would have the ledger say the
        // transfer was undone while its money is where it started.
        Optional<Transfer> restored = transfers.findReversedBy(transferId);
        restored.ifPresent(Transfer::markRestored);
        outbox.save(new OutboxEvent(reversal.getId(), "transfer.reversed", reversalPayload(reversal, transferId)));
        // The restored row changes state without a new posting, so without an event of its own the
        // stream would end with a transfer a consumer still believes is reversed while its money is
        // back where it started. It names the reversal that put it back in force, for the same reason
        // the reversal names the transfer it undid.
        restored.ifPresent(undone -> outbox.save(
                new OutboxEvent(undone.getId(), "transfer.restored", restoredPayload(undone, reversal.getId()))));
        count("ledgerline.transfers.reversed");

        return TransferResponse.forTransfer(reversal, false);
    }

    private TransferResponse replay(Transfer existing, String requestHash, String idempotencyKey) {
        if (!existing.getRequestHash().equals(requestHash)) {
            count("ledgerline.transfers.conflict");
            throw new LedgerException.IdempotencyConflict(
                    "Idempotency key " + idempotencyKey + " was already used for a different transfer");
        }
        count("ledgerline.transfers.replayed");
        return TransferResponse.forTransfer(existing, true);
    }

    private void count(String name) {
        Counter.builder(name).register(this.registry).increment();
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

    /**
     * The event body a consumer sees. It is written by the JSON writer rather than assembled from
     * strings, because the reference is caller-supplied text: a quote or a backslash in it would
     * otherwise break the document the outbox stores. The reference is part of the event because a
     * consumer that only knows the amounts cannot tell what the money was for.
     */
    private String payload(Transfer transfer) {
        return write(eventFor(transfer), transfer);
    }

    /**
     * A reversal's event names the transfer it undid. The reference already said so in prose, but a
     * consumer had to parse "reversal of <id>" out of it to find the transfer the event is about.
     */
    private String reversalPayload(Transfer reversal, UUID reversedTransferId) {
        Map<String, Object> event = eventFor(reversal);
        event.put("reverses", reversedTransferId.toString());
        return write(event, reversal);
    }

    /** A restore's event names the reversal that put the transfer back in force. */
    private String restoredPayload(Transfer restored, UUID restoredBy) {
        Map<String, Object> event = eventFor(restored);
        event.put("restoredBy", restoredBy.toString());
        return write(event, restored);
    }

    private static Map<String, Object> eventFor(Transfer transfer) {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("transferId", transfer.getId().toString());
        event.put("fromAccountId", transfer.getFromAccountId().toString());
        event.put("toAccountId", transfer.getToAccountId().toString());
        event.put("amountMinor", transfer.getAmountMinor());
        event.put("currency", transfer.getCurrency());
        event.put("reference", transfer.getReference());
        return event;
    }

    private static String write(Map<String, Object> event, Transfer transfer) {
        try {
            return JSON.writeValueAsString(event);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("transfer " + transfer.getId() + " could not be serialized", e);
        }
    }
}
