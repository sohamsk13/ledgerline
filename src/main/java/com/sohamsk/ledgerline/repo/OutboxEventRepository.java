package com.sohamsk.ledgerline.repo;

import com.sohamsk.ledgerline.domain.OutboxEvent;
import com.sohamsk.ledgerline.domain.OutboxStatus;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OutboxEventRepository extends JpaRepository<OutboxEvent, UUID> {

    @Query("select e from OutboxEvent e where e.publishedAt is null order by e.createdAt asc")
    List<OutboxEvent> findUnpublished(Pageable pageable);

    long countByStatus(OutboxStatus status);

    /** Rows in one state, oldest first. DEAD is the state a human has to act on. */
    List<OutboxEvent> findByStatusOrderByCreatedAtAsc(OutboxStatus status, Pageable pageable);

    /**
     * One page of rows in one state, starting after the cursor. The list is ordered by
     * {@code (createdAt, id)} and the cursor compares the same pair, because timestamps are not
     * unique: a boundary drawn on the timestamp alone would drop every row sharing that instant.
     */
    @Query("""
            select e from OutboxEvent e
            where e.status = :status
              and (e.createdAt > :before or (e.createdAt = :before and e.id > :beforeId))
            order by e.createdAt asc, e.id asc
            """)
    List<OutboxEvent> findByStatusAfter(@Param("status") OutboxStatus status, @Param("before") Instant before,
                                        @Param("beforeId") UUID beforeId, Pageable pageable);

    /**
     * Rows that are pending and whose retry delay has passed. A row waiting out a backoff is not due,
     * which is what stops a failing downstream from being hammered.
     */
    @Query("""
            select e from OutboxEvent e
            where e.status = com.sohamsk.ledgerline.domain.OutboxStatus.PENDING
              and (e.nextAttemptAt is null or e.nextAttemptAt <= :now)
            order by e.createdAt asc
            """)
    List<OutboxEvent> findDue(@Param("now") Instant now, Pageable pageable);
}
