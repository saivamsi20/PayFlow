package com.payflow.integration;

import com.payflow.reconciliation.ReconciliationScheduler;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * FR-6: a clean run finds nothing; an injected cached_balance mismatch is
 * flagged as BALANCE_MISMATCH with COMPLETED_WITH_ANOMALIES (K8).
 *
 * The clean run MUST execute before the injected-mismatch test: the IT
 * classes share one PostgreSQL container (singleton container pattern),
 * so a mismatch injected first would be re-detected by the later clean
 * run and produce BALANCE_MISMATCH findings for it.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ReconciliationIT extends IntegrationTestBase {

    @Autowired ReconciliationScheduler scheduler;
    @Autowired JdbcTemplate jdbc;

    @Test
    @Order(1)
    void cleanRunCompletesWithZeroFindings() throws Exception {
        var execution = scheduler.launch();
        Long anomalies = jdbc.queryForObject(
                "SELECT COUNT(*) FROM reconciliation_findings WHERE run_id = ?",
                Long.class, execution.getId());
        assertThat(anomalies).isZero();
    }

    @Test
    @Order(2)
    void injectedMismatchIsFlaggedAsBalanceMismatch() throws Exception {
        var org = jdbc.queryForObject(
                "INSERT INTO organizations (name) VALUES (?) RETURNING id",
                (rs, i) -> UUID.fromString(rs.getString(1)), "RecIT-" + UUID.randomUUID());
        UUID wallet = jdbc.queryForObject(
                "INSERT INTO wallets (organization_id, type, currency, cached_balance) "
                        + "VALUES (?, 'ESCROW', 'INR', 5000) RETURNING id",
                (rs, i) -> UUID.fromString(rs.getString(1)), org);
        // legitimate ledger sum of 4000 vs cached 5000 -> mismatch of 1000.
        // FR-2.4: every transaction must post balanced legs, so the offsetting
        // DEBIT goes to a second wallet; both rows land in one statement
        // because the deferred zero-sum trigger re-checks at commit.
        UUID txn = UUID.randomUUID();
        UUID offsetWallet = jdbc.queryForObject(
                "INSERT INTO wallets (organization_id, type, currency, cached_balance) "
                        + "VALUES (?, 'AVAILABLE', 'INR', 0) RETURNING id",
                (rs, i) -> UUID.fromString(rs.getString(1)), org);
        jdbc.update("INSERT INTO ledger_entries (transaction_id, organization_id, direction, "
                        + "amount, currency, wallet_id) VALUES "
                        + "(?, ?, 'CREDIT', 4000, 'INR', ?), (?, ?, 'DEBIT', 4000, 'INR', ?)",
                txn, org, wallet, txn, org, offsetWallet);

        var execution = scheduler.launch();

        Map<String, Object> finding = jdbc.queryForMap(
                "SELECT finding_type, expected, actual, delta FROM reconciliation_findings "
                        + "WHERE run_id = ? AND wallet_id = ?", execution.getId(), wallet);
        assertThat(finding.get("finding_type")).isEqualTo("BALANCE_MISMATCH");
        assertThat(((Number) finding.get("expected")).longValue()).isEqualTo(4000);
        assertThat(((Number) finding.get("actual")).longValue()).isEqualTo(5000);
        assertThat(((Number) finding.get("delta")).longValue()).isEqualTo(1000);

        // run status surfaces COMPLETED_WITH_ANOMALIES (FR-6.4/6.6)
        String exitCode = jdbc.queryForObject(
                "SELECT exit_code FROM batch_job_execution WHERE job_execution_id = ?",
                String.class, execution.getId());
        assertThat(exitCode).isEqualTo("COMPLETED_WITH_ANOMALIES");

        // no self-healing: the job never edits wallets or ledger rows (FR-6.3)
        Long balance = jdbc.queryForObject(
                "SELECT cached_balance FROM wallets WHERE id = ?", Long.class, wallet);
        assertThat(balance).isEqualTo(5000);
    }
}
