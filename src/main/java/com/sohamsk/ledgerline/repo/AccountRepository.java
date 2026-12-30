package com.sohamsk.ledgerline.repo;

import com.sohamsk.ledgerline.domain.Account;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AccountRepository extends JpaRepository<Account, UUID> {

    /**
     * Row-level lock on the account so two transfers cannot read the same balance and both pass the
     * funds check. Callers lock accounts in a stable order to avoid deadlocks.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from Account a where a.id = :id")
    Optional<Account> findWithLockById(@Param("id") UUID id);

    /** One page of the account directory, in the order the console lists it. */
    List<Account> findAllByOrderByOwnerNameAscIdAsc(Pageable pageable);

    /**
     * The directory, starting after the cursor. The order is {@code (ownerName, id)} and the boundary
     * compares the same pair, because owner names are not unique: two accounts can share one, and a
     * boundary drawn on the name alone would drop the rest of the tie.
     */
    @Query("""
            select a from Account a
            where a.ownerName > :before or (a.ownerName = :before and a.id > :beforeId)
            order by a.ownerName asc, a.id asc
            """)
    List<Account> findDirectoryAfter(@Param("before") String before, @Param("beforeId") UUID beforeId,
                                     Pageable pageable);
}
