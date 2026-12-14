package com.sohamsk.ledgerline.repo;

import com.sohamsk.ledgerline.domain.Transfer;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TransferRepository extends JpaRepository<Transfer, UUID> {

    Optional<Transfer> findByIdempotencyKey(String idempotencyKey);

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
}
