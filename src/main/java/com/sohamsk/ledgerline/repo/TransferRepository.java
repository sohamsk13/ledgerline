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
            order by t.createdAt desc
            """)
    List<Transfer> findSentBy(@Param("ownerName") String ownerName, Pageable pageable);

    /**
     * The same list, starting after {@code before}: the next page a client asks for with the
     * {@code createdAt} of the last entry it already has. A separate query rather than a null
     * check on {@code before}, so the timestamp parameter is always bound.
     */
    @Query("""
            select t from Transfer t
            where t.fromAccountId in (select a.id from Account a where a.ownerName = :ownerName)
              and t.createdAt < :before
            order by t.createdAt desc
            """)
    List<Transfer> findSentByBefore(@Param("ownerName") String ownerName, @Param("before") Instant before,
                                    Pageable pageable);
}
