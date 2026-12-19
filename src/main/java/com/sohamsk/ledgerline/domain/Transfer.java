package com.sohamsk.ledgerline.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "transfers")
public class Transfer {

    @Id
    private UUID id;

    @Column(name = "idempotency_key", nullable = false, unique = true, length = 80)
    private String idempotencyKey;

    @Column(name = "request_hash", nullable = false, length = 64)
    private String requestHash;

    @Column(name = "from_account_id", nullable = false)
    private UUID fromAccountId;

    @Column(name = "to_account_id", nullable = false)
    private UUID toAccountId;

    @Column(name = "amount_minor", nullable = false)
    private long amountMinor;

    @Column(nullable = false, length = 3)
    private String currency;

    @Column(length = 140)
    private String reference;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private TransferStatus status;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "reversed_by")
    private UUID reversedBy;

    protected Transfer() {
    }

    public Transfer(String idempotencyKey, String requestHash, UUID fromAccountId, UUID toAccountId,
                    long amountMinor, String currency, String reference) {
        this.id = UUID.randomUUID();
        this.idempotencyKey = idempotencyKey;
        this.requestHash = requestHash;
        this.fromAccountId = fromAccountId;
        this.toAccountId = toAccountId;
        this.amountMinor = amountMinor;
        this.currency = currency;
        this.reference = reference;
        this.status = TransferStatus.COMPLETED;
        this.createdAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    /** Marks this transfer as reversed by a compensating transfer, which keeps the original row intact. */
    public void markReversed(UUID reversalId) {
        this.status = TransferStatus.REVERSED;
        this.reversedBy = reversalId;
    }

    /**
     * Puts a reversed transfer back in force, for when the transfer that reversed it is itself
     * reversed. The money is where it started again, so the row must not keep saying REVERSED.
     */
    public void markRestored() {
        this.status = TransferStatus.COMPLETED;
        this.reversedBy = null;
    }

    public UUID getReversedBy() {
        return reversedBy;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public String getRequestHash() {
        return requestHash;
    }

    public UUID getFromAccountId() {
        return fromAccountId;
    }

    public UUID getToAccountId() {
        return toAccountId;
    }

    public long getAmountMinor() {
        return amountMinor;
    }

    public String getCurrency() {
        return currency;
    }

    public String getReference() {
        return reference;
    }

    public TransferStatus getStatus() {
        return status;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
