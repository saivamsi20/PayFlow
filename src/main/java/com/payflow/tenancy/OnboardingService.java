package com.payflow.tenancy;

import com.payflow.common.error.ApiProblemException;
import com.payflow.common.error.ErrorCode;
import com.payflow.ledger.Wallet;
import com.payflow.ledger.WalletRepository;
import com.payflow.payment.SplitRule;
import com.payflow.payment.SplitRuleRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/**
 * FR-1.1 / FR-1.4: one atomic call creates the Organization, its first
 * MERCHANT_ADMIN user, four wallets (ESCROW and AVAILABLE in INR and USD)
 * and the default split-rule set per currency (PLATFORM_FEE 200 bps +
 * ESCROW 9800 bps). Any failure rolls back everything.
 */
@Service
public class OnboardingService {

    public static final int DEFAULT_FEE_BPS = 200;
    public static final int DEFAULT_ESCROW_BPS = 9800;
    private static final List<String> DEFAULT_CURRENCIES = List.of("INR", "USD");
    private static final int MIN_PASSWORD_LENGTH = 12;

    private final OrganizationRepository organizations;
    private final UserRepository users;
    private final WalletRepository wallets;
    private final SplitRuleRepository splitRules;
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(12);

    public OnboardingService(OrganizationRepository organizations,
                             UserRepository users,
                             WalletRepository wallets,
                             SplitRuleRepository splitRules) {
        this.organizations = organizations;
        this.users = users;
        this.wallets = wallets;
        this.splitRules = splitRules;
    }

    @Transactional
    public CreatedOrganization onboard(String name, String ownerEmail, String password,
                                       UUID parentOrganizationId) {
        validate(name, ownerEmail, password);
        try {
            Organization org = new Organization(name, parentOrganizationId,
                    parentOrganizationId == null ? Organization.Kind.MERCHANT
                            : Organization.Kind.SUB_VENDOR);
            organizations.save(org);

            users.save(new UserAccount(org.getId(), ownerEmail, encoder.encode(password),
                    Role.MERCHANT_ADMIN));
            UserAccount owner = users.findByEmailIgnoreCase(ownerEmail).orElseThrow();

            for (String currency : DEFAULT_CURRENCIES) {
                wallets.save(new Wallet(org.getId(), Wallet.WalletType.ESCROW, currency));
                wallets.save(new Wallet(org.getId(), Wallet.WalletType.AVAILABLE, currency));
            }
            for (String currency : DEFAULT_CURRENCIES) {
                splitRules.save(new SplitRule(org.getId(), currency,
                        SplitRule.DestinationType.PLATFORM_FEE, null, null,
                        SplitRule.RuleType.PERCENTAGE, DEFAULT_FEE_BPS, null, 1));
                splitRules.save(new SplitRule(org.getId(), currency,
                        SplitRule.DestinationType.ESCROW, escrowWallet(org.getId(), currency), null,
                        SplitRule.RuleType.PERCENTAGE, DEFAULT_ESCROW_BPS, null, 2));
            }
            return new CreatedOrganization(org.getId(), org.getName(), owner.getId(),
                    org.getKind(), org.getParentOrganizationId(), org.getCreatedAt());
        } catch (DataIntegrityViolationException e) {
            throw new ApiProblemException(ErrorCode.EMAIL_ALREADY_REGISTERED,
                    "Owner email is already registered");
        }
    }

    private UUID escrowWallet(UUID orgId, String currency) {
        return wallets.findByOrganizationIdAndTypeAndCurrency(orgId, Wallet.WalletType.ESCROW, currency)
                .orElseThrow()
                .getId();
    }

    private static void validate(String name, String email, String password) {
        if (name == null || name.isBlank()) {
            throw new ApiProblemException(ErrorCode.VALIDATION_FAILED, "Organization name is required");
        }
        if (email == null || !email.matches("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")) {
            throw new ApiProblemException(ErrorCode.VALIDATION_FAILED, "Valid owner email required");
        }
        if (password == null || password.length() < MIN_PASSWORD_LENGTH) {
            throw new ApiProblemException(ErrorCode.VALIDATION_FAILED,
                    "Password must be at least 12 characters");
        }
    }

    public record CreatedOrganization(UUID organizationId, String name, UUID ownerUserId,
                                      Organization.Kind kind, UUID parentOrganizationId,
                                      java.time.Instant createdAt) {
    }
}
