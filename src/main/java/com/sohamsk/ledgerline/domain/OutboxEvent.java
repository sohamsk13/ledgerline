package com.sohamsk.ledgerline.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/**
 * Transactional outbox row. It is written in the same transaction as the transfer, so a committed
 * transfer can never exist without its event. A background publisher relays unpublished rows.
 *
 * <p>A row that cannot be relayed is retried with a growing delay, and after the retry budget it is
 * marked DEAD rather than dropped: the event is still there for a human to replay, and the transfer
 * it describes is not lost.
 */
@Entity
@Table(name = "outbox_events")
public class OutboxEvent {

    private static final int MAX_ERROR_LENGTH = 500;

    @Id
    private UUID id;

    @Column(name = "aggregate_id", nullable = false)
    private UUID aggregateId;

    @Column(name = "event_type", nullable = false, length = 60)
    private String eventType;

    @Column(nullable = false, columnDefinition = "text")
    private String payload;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "published_at")
    private Instant publishedAt;

    @Column(nullable = false)
    private int attempts;

    @Column(name = "next_attempt_at")
    private Instant nextAttemptAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private OutboxStatus status = OutboxStatus.PENDING;

    @Column(name = "last_error", length = MAX_ERROR_LENGTH)
    private String lastError;

    protected OutboxEvent() {
    }

    public OutboxEvent(UUID aggregateId, String eventType, String payload) {
        this.id = UUID.randomUUID();
        this.aggregateId = aggregateId;
        this.eventType = eventType;
        this.payload = payload;
        this.createdAt = Instant.now();
        this.status = OutboxStatus.PENDING;
    }

    public void markPublished() {
        this.publishedAt = Instant.now();
        this.status = OutboxStatus.RELAYED;
        this.nextAttemptAt = null;
    }

    /**
     * Records a failed relay. Returns true when this attempt used up the retry budget and the row is
     * now DEAD, which is the only case that needs a human.
     */
    public boolean markFailed(String error, Instant retryAt, int maxAttempts) {
        this.attempts++;
        this.lastError = error == null ? null
                : error.substring(0, Math.min(error.length(), MAX_ERROR_LENGTH));
        if (this.attempts >= maxAttempts) {
            this.status = OutboxStatus.DEAD;
            this.nextAttemptAt = null;
            return true;
        }
        this.status = OutboxStatus.PENDING;
        this.nextAttemptAt = retryAt;
        return false;
    }

    /**
     * Puts a DEAD row back in the queue with a fresh retry budget. Only a DEAD row can be replayed:
     * a pending or relayed row needs nothing, and pretending otherwise would reset the attempt count
     * of an event that is still being retried.
     */
    public boolean reopen() {
        if (this.status != OutboxStatus.DEAD) {
            return false;
        }
        this.status = OutboxStatus.PENDING;
        this.attempts = 0;
        this.nextAttemptAt = null;
        this.lastError = null;
        return true;
    }

    public UUID getId() {
        return id;
    }

    public UUID getAggregateId() {
        return aggregateId;
    }

    public String getEventType() {
        return eventType;
    }

    public String getPayload() {
        return payload;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getPublishedAt() {
        return publishedAt;
    }

    public int getAttempts() {
        return attempts;
    }

    public Instant getNextAttemptAt() {
        return nextAttemptAt;
    }

    public OutboxStatus getStatus() {
        return status;
    }

    public String getLastError() {
        return lastError;
    }
}
