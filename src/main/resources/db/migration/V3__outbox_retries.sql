-- An outbox row that cannot be relayed must not be retried forever, and it must not be silently
-- dropped either. Track attempts, when the next attempt is due, and a terminal DEAD status that
-- needs a human, plus the last error so the reason is not lost.
ALTER TABLE outbox_events ADD COLUMN attempts INT NOT NULL DEFAULT 0;
ALTER TABLE outbox_events ADD COLUMN next_attempt_at TIMESTAMP WITH TIME ZONE;
ALTER TABLE outbox_events ADD COLUMN status VARCHAR(20) NOT NULL DEFAULT 'PENDING';
ALTER TABLE outbox_events ADD COLUMN last_error VARCHAR(500);

UPDATE outbox_events SET status = 'RELAYED' WHERE published_at IS NOT NULL;

CREATE INDEX idx_outbox_events_due ON outbox_events (status, next_attempt_at);
