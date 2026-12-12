package com.payflow.tenancy;

import com.payflow.ledger.Wallet;
import com.payflow.ledger.WalletRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * FR-1.2: a startup bootstrap creates one platform Organization, two
 * PLATFORM_FEE wallets (INR, USD) and one PLATFORM_ADMIN user from
 * environment variables. Idempotent; no API creates a PLATFORM_ADMIN.
 */
@Component
public class PlatformBootstrap implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(PlatformBootstrap.class);

    private final OnboardingProperties properties;
    private final OrganizationRepository organizations;
    private final UserRepository users;
    private final WalletRepository wallets;
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(12);

    public PlatformBootstrap(OnboardingProperties properties,
                             OrganizationRepository organizations,
                             UserRepository users,
                             WalletRepository wallets) {
        this.properties = properties;
        this.organizations = organizations;
        this.users = users;
        this.wallets = wallets;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (users.existsByRole(Role.PLATFORM_ADMIN)) {
            return; // already seeded
        }
        if (properties.adminEmail() == null || properties.adminEmail().isBlank()
                || properties.adminPassword() == null || properties.adminPassword().isBlank()) {
            throw new IllegalStateException(
                    "PAYFLOW_BOOTSTRAP_ADMIN_EMAIL and PAYFLOW_BOOTSTRAP_ADMIN_PASSWORD "
                            + "must be configured before seeding the platform administrator");
        }
        Organization platform = new Organization(properties.platformOrgName(), null,
                Organization.Kind.PLATFORM);
        organizations.save(platform);
        wallets.save(new Wallet(platform.getId(), Wallet.WalletType.PLATFORM_FEE, "INR"));
        wallets.save(new Wallet(platform.getId(), Wallet.WalletType.PLATFORM_FEE, "USD"));
        users.save(new UserAccount(platform.getId(), properties.adminEmail(),
                encoder.encode(properties.adminPassword()), Role.PLATFORM_ADMIN));
        log.info("Seeded platform organization {} with PLATFORM_ADMIN {}",
                platform.getId(), properties.adminEmail());
    }
}
