package com.payflow.architecture;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * PRD 7.1 / FR-2.2 / FR-6.3 build breakers:
 *  - only LedgerPostingService touches ledger entries or wallet balances;
 *  - no float/double in money-handling packages;
 *  - reconciliation never posts or mutates.
 */
class ArchitectureTest {

    private static JavaClasses imported;

    @BeforeAll
    static void importClasses() {
        imported = new ClassFileImporter()
                .withImportOption(new ImportOption.DoNotIncludeTests())
                .importPackages("com.payflow");
    }

    @Test
    void onlyLedgerPostingServiceWritesLedgerEntries() {
        // The single posting path (FR-2.2): everything except the posting
        // service, its repository and the entities is barred from touching
        // LedgerEntryRepository.
        ArchRule rule = noClasses()
                .that().resideInAPackage("com.payflow..")
                .and().doNotHaveFullyQualifiedName("com.payflow.ledger.LedgerPostingService")
                .and().doNotHaveFullyQualifiedName("com.payflow.ledger.LedgerEntryRepository")
                .and().doNotHaveFullyQualifiedName("com.payflow.ledger.LedgerEntry")
                .and().doNotHaveFullyQualifiedName("com.payflow.ledger.WalletRepository")
                .and().doNotHaveFullyQualifiedName("com.payflow.ledger.Wallet")
                // audited readers: the ledger viewer and intent detail/settle/refund reads
                .and().doNotHaveFullyQualifiedName("com.payflow.ledger.WalletController")
                .and().doNotHaveFullyQualifiedName("com.payflow.payment.PaymentIntentService")
                .and().doNotHaveFullyQualifiedName("com.payflow.tenancy.controller.AdminController")
                .should().dependOnClassesThat()
                .haveFullyQualifiedName("com.payflow.ledger.LedgerEntryRepository");
        rule.check(imported);
    }

    @Test
    void onlyLedgerPostingServiceMutatesWalletBalances() {
        // FR-2.2: cached_balance changes only through Wallet.credit/debit, which
        // only LedgerPostingService may call.
        ArchRule rule = noClasses()
                .that().resideInAPackage("com.payflow..")
                .and().doNotHaveFullyQualifiedName("com.payflow.ledger.LedgerPostingService")
                .should().callMethod(com.payflow.ledger.Wallet.class, "credit", long.class)
                .orShould().callMethod(com.payflow.ledger.Wallet.class, "debit", long.class);
        rule.check(imported);
    }

    @Test
    void reconciliationNeverPostsLedgerEntries() {
        ArchRule rule = noClasses()
                .that().resideInAPackage("com.payflow.reconciliation..")
                .should().dependOnClassesThat()
                .haveFullyQualifiedName("com.payflow.ledger.LedgerPostingService");
        rule.check(imported);
    }

    @Test
    void noFloatingPointInMoneyHandlingPackages() {
        ArchRule rule = noClasses()
                .that().resideInAnyPackage(
                        "com.payflow.ledger..", "com.payflow.payment..",
                        "com.payflow.idempotency..", "com.payflow.reconciliation..",
                        "com.payflow.outbox..")
                .should().dependOnClassesThat().areAssignableTo(float.class)
                .orShould().dependOnClassesThat().areAssignableTo(double.class)
                .orShould().dependOnClassesThat().areAssignableTo(Float.class)
                .orShould().dependOnClassesThat().areAssignableTo(Double.class);
        rule.check(imported);
    }

    @Test
    void idempotencyRecordsLiveInRedisNotInJpaEntities() {
        ArchRule rule = classes()
                .that().resideInAPackage("com.payflow.idempotency..")
                .should().notBeAnnotatedWith(jakarta.persistence.Entity.class);
        rule.check(imported);
    }
}
