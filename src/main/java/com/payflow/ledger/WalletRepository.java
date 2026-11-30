package com.payflow.ledger;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface WalletRepository extends JpaRepository<Wallet, UUID> {

    Optional<Wallet> findByOrganizationIdAndTypeAndCurrency(UUID organizationId,
                                                            Wallet.WalletType type, String currency);

    List<Wallet> findByOrganizationId(UUID organizationId);

    Optional<Wallet> findByIdAndOrganizationId(UUID id, UUID organizationId);
}
