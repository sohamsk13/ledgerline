package com.sohamsk.ledgerline.api;

import com.sohamsk.ledgerline.service.AccountAccess;
import com.sohamsk.ledgerline.service.ReconciliationService;
import com.sohamsk.ledgerline.service.TransferService;
import jakarta.validation.Valid;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class TransferController {

    private final TransferService transfers;
    private final ReconciliationService reconciliation;
    private final AccountAccess access;

    public TransferController(TransferService transfers, ReconciliationService reconciliation,
                              AccountAccess access) {
        this.transfers = transfers;
        this.reconciliation = reconciliation;
        this.access = access;
    }

    @PostMapping("/accounts")
    public ResponseEntity<AccountResponse> createAccount(@Valid @RequestBody CreateAccountRequest request) {
        AccountResponse created = transfers.createAccount(request.ownerName(), request.currency(),
                request.openingBalanceMinor());
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    /**
     * The account directory the console lists. No balances here: reading one is a per-account call
     * that checks the caller owns it.
     */
    @GetMapping("/accounts")
    public List<AccountSummary> accounts(@RequestParam(required = false) Integer limit,
                                         @RequestParam(required = false) String before,
                                         @RequestParam(required = false) UUID beforeId) {
        return transfers.accountDirectory(before, beforeId, limit);
    }

    @GetMapping("/accounts/{id}")
    public AccountResponse account(@PathVariable UUID id, @RequestHeader("X-Caller-Id") String caller) {
        access.requireOwner(id, caller);
        return transfers.accountBalance(id);
    }

    @PostMapping("/transfers")
    public ResponseEntity<TransferResponse> transfer(@Valid @RequestBody TransferRequest request,
                                                     @RequestHeader("Idempotency-Key") String idempotencyKey,
                                                     @RequestHeader("X-Caller-Id") String caller) {
        access.requireOwner(request.fromAccountId(), caller);
        TransferResponse response = transfers.transfer(request, idempotencyKey);
        HttpStatus status = response.replayed() ? HttpStatus.OK : HttpStatus.CREATED;
        return ResponseEntity.status(status).body(response);
    }

    /**
     * The caller's transfers, newest first, in one direction: {@code sent} (the default, and what the
     * console shows) or {@code received}, which is how an account sees money that arrived in it.
     */
    @GetMapping("/transfers")
    public List<TransferListEntry> transfers(@RequestHeader("X-Caller-Id") String caller,
                                             @RequestParam(defaultValue = "sent") String direction,
                                             @RequestParam(required = false) Integer limit,
                                             @RequestParam(required = false)
                                             @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant before,
                                             @RequestParam(required = false) UUID beforeId) {
        return transfers.transfersFor(caller, direction, limit, before, beforeId);
    }

    @GetMapping("/transfers/{id}")
    public TransferResponse transfer(@PathVariable UUID id, @RequestHeader("X-Caller-Id") String caller) {
        TransferResponse transfer = transfers.transfer(id);
        access.requireOwner(transfer.fromAccountId(), caller);
        return transfer;
    }

    @PostMapping("/transfers/{id}/reverse")
    public ResponseEntity<TransferResponse> reverse(@PathVariable UUID id,
                                                    @RequestHeader("X-Caller-Id") String caller) {
        TransferResponse original = transfers.transfer(id);
        access.requireOwner(original.fromAccountId(), caller);
        return ResponseEntity.status(HttpStatus.CREATED).body(transfers.reverse(id));
    }

    @GetMapping("/reconciliation")
    public ReconciliationReport reconciliation() {
        return reconciliation.reconcile();
    }

    /**
     * The last scheduled reconciliation rather than a fresh one, so a caller can tell whether the job
     * is still running. 204 until the schedule has fired once since startup.
     */
    @GetMapping("/reconciliation/status")
    public ResponseEntity<ReconciliationReport> reconciliationStatus() {
        return reconciliation.lastScheduledRun()
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.noContent().build());
    }
}
