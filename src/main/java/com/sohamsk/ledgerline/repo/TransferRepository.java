package com.sohamsk.ledgerline.repo;

import com.sohamsk.ledgerline.domain.Transfer;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TransferRepository extends JpaRepository<Transfer, UUID> {

    Optional<Transfer> findByIdempotencyKey(String idempotencyKey);

    /**
     * Reads a transfer under a row lock, for a reversal. Two reversals of the same transfer would
     * otherwise both read it as COMPLETED: one posts, the other collides on the reversal's
     * idempotency key and answers 500 instead of saying it is already reversed.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from Transfer t where t.id = :id")
    Optional<Transfer> findWithLockById(@Param("id") UUID id);

    /**
     * The transfer that this one reversed, if this transfer is itself a reversal. Undoing a
     * reversal has to put that transfer back in force, so it is read under the same row lock.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from Transfer t where t.reversedBy = :reversalId")
    Optional<Transfer> findReversedBy(@Param("reversalId") UUID reversalId);

    /**
     * Transfers the caller sent, newest first. Scoped by the source account's owner for the same
     * reason {@code GET /transfers/{id}} is: a transfer the caller did not send is none of their
     * business, so the console cannot be used to read someone else's activity.
     */
    @Query("""
            select t from Transfer t
            where t.fromAccountId in (select a.id from Account a where a.ownerName = :ownerName)
            order by t.createdAt desc, t.id desc
            """)
    List<Transfer> findSentBy(@Param("ownerName") String ownerName, Pageable pageable);

    /**
     * Transfers that arrived in an account the caller owns, newest first. Without this a payee could
     * see the money in their balance and nowhere that says where it came from: the sent list is
     * scoped to the source account, so an incoming transfer is invisible to the account it credits.
     */
    @Query("""
            select t from Transfer t
            where t.toAccountId in (select a.id from Account a where a.ownerName = :ownerName)
            order by t.createdAt desc, t.id desc
            """)
    List<Transfer> findReceivedBy(@Param("ownerName") String ownerName, Pageable pageable);

    /** The received list, walked back on the same {@code (createdAt, id)} cursor as the sent one. */
    @Query("""
            select t from Transfer t
            where t.toAccountId in (select a.id from Account a where a.ownerName = :ownerName)
              and (t.createdAt < :before or (t.createdAt = :before and t.id < :beforeId))
            order by t.createdAt desc, t.id desc
            """)
    List<Transfer> findReceivedByBefore(@Param("ownerName") String ownerName, @Param("before") Instant before,
                                        @Param("beforeId") UUID beforeId, Pageable pageable);

    /**
     * The same list, starting after the cursor of the last row the caller already has. The
     * comparison uses the same (createdAt, id) pair the list is ordered by: timestamps are not
     * unique, so a boundary that compared only createdAt would drop every row sharing that instant
     * and the rest of the tie with it. The id breaks the tie in both the order and the comparison.
     */
    @Query("""
            select t from Transfer t
            where t.fromAccountId in (select a.id from Account a where a.ownerName = :ownerName)
              and (t.createdAt < :before or (t.createdAt = :before and t.id < :beforeId))
            order by t.createdAt desc, t.id desc
            """)
    List<Transfer> findSentByBefore(@Param("ownerName") String ownerName, @Param("before") Instant before,
                                    @Param("beforeId") UUID beforeId, Pageable pageable);
}
