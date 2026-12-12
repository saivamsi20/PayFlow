package com.payflow.local;

import com.payflow.common.error.ApiProblemException;
import com.payflow.idempotency.WalletLockManager;
import com.payflow.ledger.LedgerEntry;
import com.payflow.ledger.LedgerEntryRepository;
import com.payflow.ledger.Wallet;
import com.payflow.ledger.WalletRepository;
import com.payflow.outbox.OutboxEvent;
import com.payflow.outbox.OutboxEventRepository;
import com.payflow.outbox.OutboxRelay;
import com.payflow.payment.PaymentIntent;
import com.payflow.payment.PaymentIntentRepository;
import com.payflow.payment.PaymentIntentService;
import com.payflow.security.ApiKeyAuthenticator;
import com.payflow.security.AuthHeaders;
import com.payflow.security.RedisBucketProvider;
import com.payflow.tenancy.ApiKey;
import com.payflow.tenancy.ApiKeyRepository;
import com.payflow.tenancy.ApiKeyService;
import com.payflow.tenancy.AuthService;
import com.payflow.tenancy.OnboardingService;
import com.payflow.tenancy.RefreshToken;
import com.payflow.tenancy.RefreshTokenRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Runs the six blocker fixes against a real PostgreSQL when
 * PAYFLOW_LOCAL_PG_URL is set (for example
 * jdbc:postgresql://localhost:5433/payflow), with PAYFLOW_LOCAL_PG_USER and
 * PAYFLOW_LOCAL_PG_PASSWORD optional. Redis and Kafka are not needed: the
 * context boots with Flyway + ddl-auto:validate (blocker 1) and the few
 * infrastructure ports are mocked. Skipped elsewhere; CI uses the
 * Testcontainers suite in com.payflow.integration instead.
 */
@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "PAYFLOW_LOCAL_PG_URL", matches = ".+")
@TestPropertySource(properties = {
        "spring.datasource.url=${PAYFLOW_LOCAL_PG_URL}",
        "spring.datasource.username=${PAYFLOW_LOCAL_PG_USER:payflow}",
        "spring.datasource.password=${PAYFLOW_LOCAL_PG_PASSWORD:payflow}",
        "payflow.bootstrap.admin-email=admin@payflow.test",
        "payflow.bootstrap.admin-password=bootstrap-admin-password",
        "spring.autoconfigure.exclude="
                + "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration,"
                + "org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration,"
                + "org.redisson.spring.starter.RedissonAutoConfigurationV2,"
                + "org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration,"
                + "org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration"
})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class LocalPostgresFixesTest {

    @Autowired OnboardingService onboarding;
    @Autowired PaymentIntentService payments;
    @Autowired PaymentIntentRepository intents;
    @Autowired AuthService auth;
    @Autowired ApiKeyService apiKeys;
    @Autowired ApiKeyAuthenticator authenticator;
    @Autowired ApiKeyRepository apiKeyRepository;
    @Autowired RefreshTokenRepository refreshTokens;
    @Autowired WalletRepository wallets;
    @Autowired LedgerEntryRepository ledger;
    @Autowired OutboxEventRepository outboxEvents;
    @Autowired OutboxRelay relay;
    @Autowired JdbcTemplate jdbc;
    @Autowired javax.sql.DataSource dataSource;

    @MockBean WalletLockManager lockManager;
    @MockBean RedisBucketProvider buckets;
    @MockBean StringRedisTemplate redis;
    @MockBean KafkaTemplate<String, String> kafka;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void stubInfrastructure() {
        when(lockManager.lockAll(any())).thenReturn(mock(WalletLockManager.LockedWallets.class));
        // the relay publishes ProducerRecords through the KafkaTemplate
        when(kafka.send(org.mockito.ArgumentMatchers
                .<org.apache.kafka.clients.producer.ProducerRecord<String, String>>any()))
                .thenReturn(CompletableFuture.completedFuture(null));
    }

    private static String suffix() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    private static String email() {
        return "local-" + UUID.randomUUID() + "@example.com";
    }

    private static String idem(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 20);
    }

    // -------------------------------------------------------------- blocker 1

    @Test
    void schemaPassesHibernateValidationAndCarriesTheFixedColumns() {
        // The context above started with spring.jpa.hibernate.ddl-auto=validate
        // (Flyway owns the schema); these two columns used to fail that check.
        List<String> outboxColumns = jdbc.queryForList(
                "SELECT column_name FROM information_schema.columns "
                        + "WHERE table_name = 'outbox_events' AND column_name = 'published_at'",
                String.class);
        assertThat(outboxColumns).hasSize(1);

        String eventType = jdbc.queryForObject(
                "SELECT data_type FROM information_schema.columns "
                        + "WHERE table_name = 'webhook_delivery_logs' AND column_name = 'event_id'",
                String.class);
        assertThat(eventType).isEqualTo("character varying");
    }

    // -------------------------------------------------------------- blocker 2

    @Test
    void captureRoutesThePlatformFeeLegToThePlatformWalletAndLocksIt() {
        UUID merchant = onboarding.onboard("Local Capture " + suffix(), email(),
                "merchant-password-12", null).organizationId();
        Wallet platformFee = wallets.findByTypeAndCurrency(Wallet.WalletType.PLATFORM_FEE, "INR")
                .stream().findFirst().orElseThrow();
        assertThat(platformFee.getOrganizationId()).isNotEqualTo(merchant);

        PaymentIntent intent = payments.create(merchant, 100000, "INR", null, idem("loc-cap-c"));
        payments.authorize(merchant, intent.getId(), "pm_test_approve", idem("loc-cap-a"));
        PaymentIntent captured = payments.capture(merchant, intent.getId(), idem("loc-cap-x"));

        assertThat(captured.getState()).isEqualTo(PaymentIntent.State.CAPTURED);
        assertThat(captured.getEscrowAmount()).isEqualTo(98000);
        List<LedgerEntry> legs = ledger.findByTransactionId(captured.getCaptureTransactionId());
        assertThat(legs).hasSize(3);          // payer DEBIT, platform fee CREDIT, escrow CREDIT
        LedgerEntry feeLeg = legs.stream()
                .filter(l -> platformFee.getId().equals(l.getWalletId()))
                .findFirst().orElseThrow();
        assertThat(feeLeg.getDirection()).isEqualTo(LedgerEntry.Direction.CREDIT);
        assertThat(feeLeg.getAmount()).isEqualTo(2000);
        assertThat(legs.stream().mapToLong(LedgerEntry::signedAmount).sum()).isZero();
        assertThat(wallets.findByOrganizationIdAndTypeAndCurrency(merchant,
                Wallet.WalletType.ESCROW, "INR").orElseThrow().getCachedBalance()).isEqualTo(98000);

        // the platform fee wallet and the escrow wallet were locked together
        // (lockAll sorts them internally before acquiring)
        verify(lockManager).lockAll(argThat((List<UUID> ids) ->
                ids.size() == 2 && ids.contains(platformFee.getId())
                        && ids.contains(wallets.findByOrganizationIdAndTypeAndCurrency(merchant,
                                Wallet.WalletType.ESCROW, "INR").orElseThrow().getId())));
    }

    // -------------------------------------------------------------- blocker 3

    @Test
    void declinedAuthorizationCommitsFailedStateAndEventBeforeThe402() {
        UUID merchant = onboarding.onboard("Local Decline " + suffix(), email(),
                "merchant-password-12", null).organizationId();
        PaymentIntent intent = payments.create(merchant, 100000, "INR", null, idem("loc-dec-c"));

        assertThatThrownBy(() -> payments.authorize(merchant, intent.getId(),
                "pm_test_decline", idem("loc-dec-a")))
                .isInstanceOf(ApiProblemException.class)
                .satisfies(ex -> assertThat(((ApiProblemException) ex).extensions())
                        .containsEntry("payment_intent_id", intent.getId().toString()));

        // read back through a fresh transaction: the FAILED state survived the 402
        PaymentIntent persisted = intents.findByIdAndOrganizationId(intent.getId(), merchant)
                .orElseThrow();
        assertThat(persisted.getState()).isEqualTo(PaymentIntent.State.FAILED);
        assertThat(outboxEvents.findByAggregateIdOrderByCreatedAtAsc(intent.getId()).stream()
                .map(OutboxEvent::getEventType).toList())
                .containsExactly("payment_intent.created", "payment_intent.failed");

        // a second decline is a 409 INVALID_STATE_TRANSITION, not another FAILED write
        assertThatThrownBy(() -> payments.authorize(merchant, intent.getId(),
                "pm_test_decline", idem("loc-dec-b")))
                .hasMessageContaining("FAILED");
    }

    // ------------------------------------------------------------ blocker 6b

    @Test
    void refreshRotationStaysInOneFamilyAndReuseRevokesItDurably() {
        String email = email();
        onboarding.onboard("Local Auth " + suffix(), email, "merchant-password-12", null);
        AuthService.TokenPair login = auth.login(email, "merchant-password-12");
        AuthService.TokenPair refreshed = auth.refresh(login.refreshToken());
        assertThat(refreshed.refreshToken()).isNotEqualTo(login.refreshToken());

        RefreshToken first = refreshTokens
                .findByTokenHash(AuthHeaders.sha256Hex(login.refreshToken())).orElseThrow();
        RefreshToken second = refreshTokens
                .findByTokenHash(AuthHeaders.sha256Hex(refreshed.refreshToken())).orElseThrow();
        assertThat(second.getFamilyId()).isEqualTo(first.getFamilyId());
        assertThat(first.getStatus()).isEqualTo(RefreshToken.Status.USED);
        assertThat(second.getStatus()).isEqualTo(RefreshToken.Status.ACTIVE);

        // reuse of the rotated token: rejected, and the revocation is committed, not rolled back
        assertThatThrownBy(() -> auth.refresh(login.refreshToken()))
                .isInstanceOf(ApiProblemException.class)
                .hasMessageContaining("family revoked");
        assertThat(refreshTokens.findByTokenHash(AuthHeaders.sha256Hex(refreshed.refreshToken()))
                .orElseThrow().getStatus()).isEqualTo(RefreshToken.Status.REVOKED);
        // the live descendant is dead too
        assertThatThrownBy(() -> auth.refresh(refreshed.refreshToken()))
                .isInstanceOf(ApiProblemException.class)
                .hasMessageContaining("family revoked");
        assertThat(refreshTokens.findByUserIdAndFamilyId(first.getUserId(), first.getFamilyId()))
                .extracting(RefreshToken::getStatus)
                .containsOnly(RefreshToken.Status.REVOKED);
    }

    @Test
    void logoutRevokesTheWholeFamily() {
        String email = email();
        onboarding.onboard("Local Logout " + suffix(), email, "merchant-password-12", null);
        AuthService.TokenPair login = auth.login(email, "merchant-password-12");
        AuthService.TokenPair refreshed = auth.refresh(login.refreshToken());

        auth.logout(refreshed.refreshToken());

        assertThat(refreshTokens.findByTokenHash(AuthHeaders.sha256Hex(refreshed.refreshToken()))
                .orElseThrow().getStatus()).isEqualTo(RefreshToken.Status.REVOKED);
        assertThatThrownBy(() -> auth.refresh(refreshed.refreshToken()))
                .hasMessageContaining("family revoked");
    }

    // ------------------------------------------------------------ blocker 6c

    @Test
    void rotatedApiKeyIsRejectedOnceItsGracePeriodEnds() {
        UUID merchant = onboarding.onboard("Local Key " + suffix(), email(),
                "merchant-password-12", null).organizationId();
        ApiKeyService.IssuedKey original = apiKeys.create(merchant, ApiKey.Type.SECRET);
        ApiKeyService.IssuedKey rotated = apiKeys.rotate(merchant, original.id());

        // inside the grace period both keys authenticate
        assertThat(authenticator.authenticate(original.fullKey()).getOrganizationId())
                .isEqualTo(merchant);
        assertThat(authenticator.authenticate(rotated.fullKey()).getOrganizationId())
                .isEqualTo(merchant);

        // the grace period ends: the old key is unknown before any sweep has run
        ApiKey old = apiKeyRepository.findById(original.id()).orElseThrow();
        old.setExpiresAt(Instant.now().minusSeconds(1));
        apiKeyRepository.save(old);
        assertThat(apiKeys.byHash(AuthHeaders.sha256Hex(original.fullKey()))).isEmpty();
        assertThatThrownBy(() -> authenticator.authenticate(original.fullKey()))
                .isInstanceOf(ApiProblemException.class)
                .hasMessageContaining("expired");
        assertThat(authenticator.authenticate(rotated.fullKey()).getOrganizationId())
                .isEqualTo(merchant);

        // the sweep records the truth and a second rotation of the same key is refused
        apiKeys.expireOverdue();
        assertThat(apiKeyRepository.findById(original.id()).orElseThrow().getStatus())
                .isEqualTo(ApiKey.Status.EXPIRED);
        assertThatThrownBy(() -> apiKeys.rotate(merchant, original.id()))
                .isInstanceOf(ApiProblemException.class);
    }

    // -------------------------------------------------------------- blocker 5

    // -------------------------------------------------------------- blocker 5

    @Test
    void ledgerRowsAreImmutableForEveryRoleIncludingTheTableOwner() throws Exception {
        // FR-2.3: capture a real payment first, then try to mutate its rows as
        // the table owner and as the application role — both must fail.
        UUID merchant = onboarding.onboard("Local Immutable " + suffix(), email(),
                "merchant-password-12", null).organizationId();
        PaymentIntent intent = payments.create(merchant, 50000, "INR", null, idem("loc-imm-c"));
        payments.authorize(merchant, intent.getId(), "pm_test_approve", idem("loc-imm-a"));
        payments.capture(merchant, intent.getId(), idem("loc-imm-x"));
        UUID transactionId = intents.findByIdAndOrganizationId(intent.getId(), merchant)
                .orElseThrow().getCaptureTransactionId();
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM ledger_entries WHERE transaction_id = ?",
                Long.class, transactionId)).isGreaterThanOrEqualTo(2);

        // application role: permission denied by the FR-2.3 REVOKE (autocommit,
        // so the failed statement cannot leave an aborted transaction behind)
        try (var connection = dataSource.getConnection()) {
            try (var statement = connection.createStatement()) {
                statement.execute("SET ROLE payflow_app");
                var update = statement.executeUpdate(
                        "UPDATE ledger_entries SET amount = amount + 1 WHERE transaction_id = '"
                                + transactionId + "'");
                org.assertj.core.api.Assertions.fail("application role mutated a ledger row: " + update);
            } catch (java.sql.SQLException expected) {
                assertThat(expected.getMessage()).containsAnyOf("permission denied", "immutable");
            }
            // the pooled connection keeps its session role: reset it explicitly
            try (var reset = connection.createStatement()) {
                reset.execute("RESET ROLE");
            }
        }
        // table owner (the migration/verification superuser): the immutability
        // trigger must fire even with full privileges. A dedicated JDBC
        // connection bypasses the pool, whose sessions may carry SET ROLE.
        try (var connection = java.sql.DriverManager.getConnection(
                System.getenv("PAYFLOW_LOCAL_PG_URL"),
                System.getenv().getOrDefault("PAYFLOW_LOCAL_PG_USER", "payflow"),
                System.getenv().getOrDefault("PAYFLOW_LOCAL_PG_PASSWORD", "payflow"))) {
            try (var statement = connection.createStatement()) {
                var update = statement.executeUpdate(
                        "UPDATE ledger_entries SET amount = amount + 1 WHERE transaction_id = '"
                                + transactionId + "'");
                org.assertj.core.api.Assertions.fail("table owner mutated a ledger row: " + update);
            } catch (java.sql.SQLException expected) {
                assertThat(expected.getMessage()).contains("immutable");
            }
        }
    }

    @Test
    void outboxRelayLocksPublishesAndMarksInsideAWriteTransaction() throws Exception {
        UUID aggregate = UUID.randomUUID();
        OutboxEvent event = new OutboxEvent(aggregate, "payment_intent.created",
                "{\"id\":\"evt_" + UUID.randomUUID() + "\",\"type\":\"payment_intent.created\"}",
                "corr-local-12345678");
        outboxEvents.save(event);
        assertThat(event.getStatus()).isEqualTo(OutboxEvent.Status.PENDING);

        relay.drainOnce(null);   // FOR UPDATE SKIP LOCKED used to fail in a read-only transaction

        OutboxEvent after = outboxEvents.findById(event.getId()).orElseThrow();
        assertThat(after.getStatus()).isEqualTo(OutboxEvent.Status.PUBLISHED);
        assertThat(after.getPublishedAt()).isNotNull();
        assertThat(relay.isHealthy()).isTrue();
        // the relay publishes a ProducerRecord: topic, partition key and payload
        // (PostgreSQL re-serialises jsonb, so the payload is compared as JSON)
        org.mockito.ArgumentCaptor<org.apache.kafka.clients.producer.ProducerRecord<String, String>>
                record = org.mockito.ArgumentCaptor.forClass(
                org.apache.kafka.clients.producer.ProducerRecord.class);
        verify(kafka).send(record.capture());
        assertThat(record.getValue().topic()).isEqualTo(OutboxRelay.OUTBOX_TOPIC);
        assertThat(record.getValue().key()).isEqualTo(aggregate.toString());
        assertThat(record.getValue().headers().lastHeader("X-Correlation-ID")).isNotNull();
        assertThat(com.payflow.common.json.Json.mapper().readTree(
                        record.getValue().value()).path("id").asText())
                .isEqualTo(com.payflow.common.json.Json.mapper().readTree(event.getPayload())
                        .path("id").asText());
    }
}
