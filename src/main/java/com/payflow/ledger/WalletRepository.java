package com.payflow.ledger;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface WalletRepository extends JpaRepository<Wallet, UUID> {

    Optional<Wallet> findByOrganizationIdAndTypeAndCurrency(UUID organizationId,
                                                            Wallet.WalletType type, String currency);

    List<Wallet> findByOrganizationId(UUID organizationId);

    /** Admin cross-org read (PRD 3.2): optional organization filter. */
    @org.springframework.data.jpa.repository.Query("""
            SELECT w FROM Wallet w
            WHERE (:organizationId IS NULL OR w.organizationId = :organizationId)
            ORDER BY w.createdAt, w.id
            """)
    List<Wallet> pageForAdmin(@org.springframework.data.repository.query.Param("organizationId")
                              java.util.UUID organizationId);

    /**
     * Wallets of one type across organizations. PLATFORM_FEE wallets exist only
     * for the platform organization (PlatformBootstrap is their sole creator),
     * so this resolves the platform fee wallet of a currency (FR-3.3 rule 2).
     */
    List<Wallet> findByTypeAndCurrency(Wallet.WalletType type, String currency);

    Optional<Wallet> findByIdAndOrganizationId(UUID id, UUID organizationId);
}
