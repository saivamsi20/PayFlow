package com.payflow.analytics;

import com.payflow.common.error.ApiProblemException;
import com.payflow.common.error.ErrorCode;
import com.payflow.tenancy.CurrentUser;
import com.payflow.tenancy.Role;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Dashboard overview (FR-7.1 backend): counts by state, daily volume, split
 * distribution, wallet balances and the latest reconciliation run. Visible
 * to user roles; DEVELOPER sees no wallet balances and an empty split
 * distribution, while reconciliation findings are scoped to the caller's
 * organization unless the caller is a platform administrator.
 */
@RestController
@RequestMapping("/v1/analytics")
public class AnalyticsController {

    private final JdbcTemplate jdbc;

    public AnalyticsController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/overview")
    @PreAuthorize("hasAnyRole('MERCHANT_ADMIN','FINANCE_MANAGER','DEVELOPER','PLATFORM_ADMIN')")
    public Map<String, Object> overview(@RequestParam(defaultValue = "7d") String range) {
        if (!"7d".equals(range) && !"30d".equals(range)) {
            throw new ApiProblemException(ErrorCode.VALIDATION_FAILED, "range must be 7d or 30d");
        }
        UUID org = CurrentUser.organizationId();
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        boolean developer = authentication instanceof com.payflow.security.UserAuthentication ua
                && ua.role() == Role.DEVELOPER;
        boolean platformAdmin = authentication
                instanceof com.payflow.security.UserAuthentication adminAuth
                && adminAuth.role() == Role.PLATFORM_ADMIN;
        LocalDate since = LocalDate.now(ZoneOffset.UTC).minusDays("30d".equals(range) ? 30 : 7);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("range", range);
        body.put("volume_by_day", volumeByDay(org, since));
        body.put("counts_by_state", countsByState(org));
        body.put("split_distribution", developer ? List.of() : splitDistribution(org, since));
        if (!developer) {
            body.put("wallet_balances", walletBalances(org));
        }
        body.put("latest_reconciliation", latestReconciliation(org, platformAdmin));
        return body;
    }

    private List<Map<String, Object>> volumeByDay(UUID org, LocalDate since) {
        return jdbc.query("""
                        SELECT (created_at AT TIME ZONE 'UTC')::date AS day, currency,
                               COUNT(*) AS payment_count,
                               COALESCE(SUM(amount) FILTER (
                                   WHERE state IN ('CAPTURED','SETTLED','REFUNDED')), 0) AS captured_amount
                        FROM payment_intents
                        WHERE organization_id = ? AND created_at >= ?
                        GROUP BY 1, 2 ORDER BY 1, 2
                        """,
                (rs, i) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("date", rs.getDate(1).toLocalDate().toString());
                    row.put("currency", rs.getString(2));
                    row.put("payment_count", rs.getLong(3));
                    row.put("captured_amount", rs.getLong(4));
                    return row;
                }, org, since.atStartOfDay(ZoneOffset.UTC).toOffsetDateTime());
    }

    private Map<String, Object> countsByState(UUID org) {
        Map<String, Object> counts = new LinkedHashMap<>();
        for (String state : List.of("CREATED", "AUTHORIZED", "CAPTURED", "SETTLED", "REFUNDED",
                "FAILED")) {
            Long count = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM payment_intents WHERE organization_id = ? AND state = ?",
                    Long.class, org, state);
            counts.put(state, count == null ? 0 : count);
        }
        return counts;
    }

    private List<Map<String, Object>> splitDistribution(UUID org, LocalDate since) {
        return jdbc.query("""
                        SELECT w.type, e.currency, SUM(e.amount) AS amount
                        FROM ledger_entries e
                        JOIN wallets w ON w.id = e.wallet_id
                        WHERE e.organization_id = ? AND e.operation = 'CAPTURE'
                          AND e.direction = 'CREDIT' AND e.created_at >= ?
                        GROUP BY w.type, e.currency ORDER BY w.type, e.currency
                        """,
                (rs, i) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("destination_type", rs.getString(1));
                    row.put("currency", rs.getString(2));
                    row.put("amount", rs.getLong(3));
                    return row;
                }, org, since.atStartOfDay(ZoneOffset.UTC).toOffsetDateTime());
    }

    private List<Map<String, Object>> walletBalances(UUID org) {
        return jdbc.query("""
                        SELECT id, type, currency, cached_balance FROM wallets
                        WHERE organization_id = ? ORDER BY created_at, id
                        """,
                (rs, i) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", rs.getString(1));
                    row.put("type", rs.getString(2));
                    row.put("currency", rs.getString(3));
                    row.put("cached_balance", rs.getLong(4));
                    return row;
                }, org);
    }

    private Map<String, Object> latestReconciliation(UUID org, boolean platformAdmin) {
        List<Map<String, Object>> runs = jdbc.queryForList("""
                SELECT je.job_execution_id, je.exit_code, je.end_time,
                       COALESCE(f.anomalies, 0) AS anomalies
                FROM batch_job_execution je
                LEFT JOIN (SELECT rf.run_id, COUNT(*) AS anomalies
                           FROM reconciliation_findings rf
                           WHERE ? OR EXISTS (
                               SELECT 1 FROM wallets w
                               WHERE w.id = rf.wallet_id AND w.organization_id = ?
                           ) OR EXISTS (
                               SELECT 1 FROM ledger_entries le
                               WHERE le.transaction_id = rf.transaction_id
                                 AND le.organization_id = ?
                           )
                           GROUP BY rf.run_id) f
                           ON f.run_id = je.job_execution_id
                WHERE je.job_instance_id IN (SELECT job_instance_id FROM batch_job_instance
                                             WHERE job_name = 'reconciliationJob')
                ORDER BY je.start_time DESC LIMIT 1
                """, platformAdmin, org, org);
        if (runs.isEmpty()) {
            return null;
        }
        Map<String, Object> run = runs.get(0);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("run_id", ((Number) run.get("job_execution_id")).longValue());
        body.put("status", String.valueOf(run.get("exit_code")));
        body.put("anomalies_found", ((Number) run.get("anomalies")).longValue());
        body.put("finished_at", run.get("end_time") == null
                ? null : run.get("end_time").toString());
        return body;
    }
}
