package com.sohamsk.ledgerline.repo;

import com.sohamsk.ledgerline.domain.LedgerEntry;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface LedgerEntryRepository extends JpaRepository<LedgerEntry, UUID> {

    List<LedgerEntry> findByTransferId(UUID transferId);

    List<LedgerEntry> findByAccountId(UUID accountId);

    /**
     * Net movement per account: credits minus debits. This is the number a balance has to equal once
     * the opening balance is added back, and it is the only source of truth for reconciliation.
     */
    @Query("""
            select e.accountId as accountId,
                   sum(case when e.direction = com.sohamsk.ledgerline.domain.Direction.CREDIT
                            then e.amountMinor else -e.amountMinor end) as netMinor
            from LedgerEntry e
            group by e.accountId
            """)
    List<AccountNet> netMovementByAccount();

    interface AccountNet {
        UUID getAccountId();

        Long getNetMinor();
    }
}
