package com.sohamsk.ledgerline.api;

import com.sohamsk.ledgerline.domain.OutboxEvent;
import com.sohamsk.ledgerline.domain.OutboxStatus;
import com.sohamsk.ledgerline.repo.OutboxEventRepository;
import com.sohamsk.ledgerline.service.LedgerException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Dead-letter visibility for the outbox.
 *
 * <p>An event whose retry budget is spent is marked DEAD and kept rather than dropped, but until it
 * can be seen and put back there is nothing a human can do with it: the transfer it describes stays
 * unpublished and the row is invisible. These two endpoints are that missing half.
 */
@RestController
@RequestMapping("/api/v1/outbox")
public class OutboxController {

    private static final int MAX_LIMIT = 200;

    private final OutboxEventRepository events;

    public OutboxController(OutboxEventRepository events) {
        this.events = events;
    }

    /**
     * Events in one state, oldest first. DEAD by default, because that is the state that needs a human.
     *
     * <p>{@code before} and {@code beforeId} are the cursor: the {@code createdAt} and id of the last
     * row the caller already has. Without a cursor a caller could only ever see the newest page, and
     * every dead event past it would be unreachable. Both fields belong to the cursor and are given
     * together or not at all, since a boundary drawn on the timestamp alone would drop the rest of a
     * tie: timestamps are not unique.
     */
    @GetMapping
    public List<OutboxEntry> list(@RequestParam(defaultValue = "DEAD") OutboxStatus status,
                                  @RequestParam(defaultValue = "50") int limit,
                                  @RequestParam(required = false) Instant before,
                                  @RequestParam(required = false) UUID beforeId) {
        if (limit < 1) {
            throw new LedgerException.InvalidRequest("limit must be at least 1");
        }
        if ((before == null) != (beforeId == null)) {
            throw new LedgerException.InvalidRequest("before and beforeId must be given together");
        }

        int bounded = Math.min(limit, MAX_LIMIT);
        List<OutboxEvent> page = before == null
                ? events.findByStatusOrderByCreatedAtAsc(status, PageRequest.of(0, bounded))
                : events.findByStatusAfter(status, before, beforeId, PageRequest.of(0, bounded));
        return page.stream().map(OutboxEntry::of).toList();
    }

    /**
     * Puts a DEAD event back in the queue with a fresh retry budget. The next relay pass picks it up;
     * this endpoint only changes the state, it does not publish anything itself.
     */
    @PostMapping("/{id}/replay")
    @Transactional
    public ResponseEntity<OutboxEntry> replay(@PathVariable UUID id) {
        OutboxEvent event = events.findById(id)
                .orElseThrow(() -> new LedgerException.OutboxEventNotFound("No outbox event " + id));
        if (!event.reopen()) {
            throw new LedgerException.OutboxNotReplayable(
                    "Outbox event " + id + " is " + event.getStatus() + "; only a DEAD event can be replayed");
        }
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(OutboxEntry.of(event));
    }

    /** One outbox row as the API shows it. The payload stays out: it is the event body, not its state. */
    public record OutboxEntry(UUID id, UUID aggregateId, String eventType, OutboxStatus status, int attempts,
                              Instant createdAt, Instant nextAttemptAt, String lastError) {

        static OutboxEntry of(OutboxEvent event) {
            return new OutboxEntry(event.getId(), event.getAggregateId(), event.getEventType(), event.getStatus(),
                    event.getAttempts(), event.getCreatedAt(), event.getNextAttemptAt(), event.getLastError());
        }
    }
}
