package com.sohamsk.ledgerline.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "accounts")
public class Account {

    @Id
    private UUID id;

    @Column(name = "owner_name", nullable = false, length = 120)
    private String ownerName;

    @Column(nullable = false, length = 3)
    private String currency;

    @Column(name = "balance_minor", nullable = false)
    private long balanceMinor;

    @Column(name = "opening_balance_minor", nullable = false)
    private long openingBalanceMinor;

    @Version
    @Column(nullable = false)
    private long version;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected Account() {
    }

    public Account(String ownerName, String currency, long openingBalanceMinor) {
        this.id = UUID.randomUUID();
        this.ownerName = ownerName;
        this.currency = currency;
        this.balanceMinor = openingBalanceMinor;
        this.openingBalanceMinor = openingBalanceMinor;
        this.createdAt = Instant.now();
    }

    public void debit(long amountMinor) {
        if (amountMinor <= 0) {
            throw new IllegalArgumentException("Amount must be positive");
        }
        if (balanceMinor < amountMinor) {
            throw new IllegalStateException("Insufficient funds");
        }
        balanceMinor -= amountMinor;
    }

    /**
     * Adds to the balance, refusing the addition that would wrap past {@link Long#MAX_VALUE}.
     *
     * <p>Plain addition would turn a very large balance negative and break the invariant that a
     * balance is the sum of its postings. The check lives here as well as at the service boundary
     * so every caller of the entity, including a reversal, is covered.
     */
    public void credit(long amountMinor) {
        if (amountMinor <= 0) {
            throw new IllegalArgumentException("Amount must be positive");
        }
        try {
            balanceMinor = Math.addExact(balanceMinor, amountMinor);
        } catch (ArithmeticException overflow) {
            throw new IllegalStateException("Crediting " + amountMinor + " to a balance of "
                    + balanceMinor + " would overflow the ledger's largest balance", overflow);
        }
    }

    public UUID getId() {
        return id;
    }

    public String getOwnerName() {
        return ownerName;
    }

    public String getCurrency() {
        return currency;
    }

    public long getBalanceMinor() {
        return balanceMinor;
    }

    public long getOpeningBalanceMinor() {
        return openingBalanceMinor;
    }

    public long getVersion() {
        return version;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
