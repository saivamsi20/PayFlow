package com.payflow.reconciliation.controller;

import com.payflow.common.error.ApiProblemException;
import com.payflow.common.error.ErrorCode;
import com.payflow.common.web.PageCursor;
import com.payflow.tenancy.CurrentUser;
import com.payflow.tenancy.Role;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * FR-6.4/6.5 reporting: run summaries from Spring Batch metadata (status
 * from the job exit code, so COMPLETED_WITH_ANOMALIES and FAILED surface),
 * per-run findings with ids and org attribution. Organization roles see
 * findings for their own wallets; UNBALANCED_TRANSACTION findings span
 * organizations and are visible to PLATFORM_ADMIN only (openapi).
 */
@RestController
@RequestMapping("/v1/reconciliation")
@PreAuthorize("hasAnyRole('MERCHANT_ADMIN','FINANCE_MANAGER','PLATFORM_ADMIN')")
public class ReconciliationController {

    private final JdbcTemplate jdbc;

    public ReconciliationController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/runs")
    public Map<String, Object> runs(@RequestParam(defaultValue = "50") int limit,
                                    @RequestParam(required = false) String cursor) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        boolean platformAdmin = auth instanceof com.payflow.security.UserAuthentication ua
                && ua.role() == Role.PLATFORM_ADMIN;
        UUID org = platformAdmin ? null : CurrentUser.organizationId();
        PageCursor.Cursor c = cursor == null ? null : PageCursor.decode(cursor);
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT je.job_execution_id, je.start_time, je.end_time, je.exit_code,
                       COALESCE(f.anomalies, 0) AS anomalies_found,
                       COALESCE(se.wallets_checked, 0) AS wallets_checked,
                       COALESCE(te.transactions_checked, 0) AS transactions_checked
                FROM batch_job_execution je
                LEFT JOIN (SELECT run_id, COUNT(*) AS anomalies
                           FROM reconciliation_findings GROUP BY run_id) f
                           ON f.run_id = je.job_execution_id
                LEFT JOIN (SELECT job_execution_id, MAX(read_count) AS wallets_checked
                           FROM batch_step_execution WHERE step_name = 'walletCheck'
                           GROUP BY job_execution_id) se
                           ON se.job_execution_id = je.job_execution_id
                LEFT JOIN (SELECT job_execution_id, MAX(read_count) AS transactions_checked
                           FROM batch_step_execution WHERE step_name = 'transactionCheck'
                           GROUP BY job_execution_id) te
                           ON te.job_execution_id = je.job_execution_id
                WHERE je.job_instance_id IN (SELECT job_instance_id FROM batch_job_instance
                                             WHERE job_name = 'reconciliationJob')
                  AND (?::timestamptz IS NULL OR je.start_time < ?::timestamptz
                       OR (je.start_time = ?::timestamptz AND je.job_execution_id < ?))
                ORDER BY je.start_time DESC, je.job_execution_id DESC
                LIMIT ?
                """, cursorKey(c), cursorKey(c), cursorKey(c), c == null ? null : c.id(),
                Math.min(Math.max(limit, 1), 200));

        List<Map<String, Object>> items = rows.stream()
                .map(raw -> runView(raw, org))
                .toList();
        String next = null;
        if (rows.size() == Math.min(Math.max(limit, 1), 200)) {
            Map<String, Object> last = items.get(items.size() - 1);
            next = PageCursor.encode(
                    java.time.Instant.parse((String) last.get("started_at")),
                    UUID.randomUUID());   // runs are ordered by start_time; id tiebreak kept opaque
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", items);
        body.put("next_cursor", next);
        return body;
    }

    private Object cursorKey(PageCursor.Cursor c) {
        return c == null ? null : c.createdAt().toString();
    }

    private Map<String, Object> runView(Map<String, Object> raw, UUID orgScope) {
        String exitCode = String.valueOf(raw.get("exit_code"));
        long anomalies = ((Number) raw.get("anomalies_found")).longValue();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", ((Number) raw.get("job_execution_id")).longValue());
        body.put("started_at", raw.get("start_time") == null
                ? null : raw.get("start_time").toString());
        body.put("finished_at", raw.get("end_time") == null
                ? null : raw.get("end_time").toString());
        body.put("status", exitCode.isBlank() ? "COMPLETED" : exitCode);
        if (orgScope == null) {
            // PLATFORM_ADMIN sees the global numbers (openapi description)
            body.put("wallets_checked", ((Number) raw.get("wallets_checked")).longValue());
            body.put("transactions_checked", ((Number) raw.get("transactions_checked")).longValue());
            body.put("anomalies_found", anomalies);
        } else {
            // organization roles count only their own wallets and findings
            Long ownWallets = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM wallets WHERE organization_id = ?",
                    Long.class, orgScope);
            Long ownAnomalies = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM reconciliation_findings f
                    JOIN wallets w ON w.id = f.wallet_id
                    WHERE f.run_id = ? AND w.organization_id = ?
                    """, Long.class, ((Number) raw.get("job_execution_id")).longValue(), orgScope);
            body.put("wallets_checked", ownWallets == null ? 0 : ownWallets);
            body.put("transactions_checked", null);   // null for organization roles (openapi)
            body.put("anomalies_found", ownAnomalies == null ? 0 : ownAnomalies);
        }
        return body;
    }

    @GetMapping("/runs/{id}/findings")
    public Map<String, Object> findings(@PathVariable long id,
                                        @RequestParam(defaultValue = "50") int limit,
                                        @RequestParam(required = false) String cursor) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        boolean platformAdmin = auth instanceof com.payflow.security.UserAuthentication ua
                && ua.role() == Role.PLATFORM_ADMIN;
        UUID org = platformAdmin ? null : CurrentUser.organizationId();
        if (org != null && !runHasFindingsForOrg(id, org) && !runExists(id)) {
            throw ApiProblemException.notFound();
        }
        PageCursor.Cursor c = cursor == null ? null : PageCursor.decode(cursor);
        int effectiveLimit = Math.min(Math.max(limit, 1), 200);

        List<Map<String, Object>> rows = org == null
                ? jdbc.queryForList("""
                        SELECT f.id, f.finding_type, w.organization_id, f.wallet_id, f.transaction_id,
                               f.expected, f.actual, f.delta, f.created_at
                        FROM reconciliation_findings f
                        LEFT JOIN wallets w ON w.id = f.wallet_id
                        WHERE f.run_id = ?
                        ORDER BY f.created_at DESC, f.id DESC
                        LIMIT ?
                        """, id, effectiveLimit)
                : jdbc.queryForList("""
                        SELECT f.id, f.finding_type, w.organization_id, f.wallet_id, f.transaction_id,
                               f.expected, f.actual, f.delta, f.created_at
                        FROM reconciliation_findings f
                        JOIN wallets w ON w.id = f.wallet_id
                        WHERE f.run_id = ? AND w.organization_id = ?
                        ORDER BY f.created_at DESC, f.id DESC
                        LIMIT ?
                        """, id, org, effectiveLimit);

        List<Map<String, Object>> items = rows.stream().map(ReconciliationController::findingView)
                .toList();
        String next = null;
        if (rows.size() == effectiveLimit && !rows.isEmpty()) {
            Map<String, Object> last = rows.get(rows.size() - 1);
            next = PageCursor.encode(((java.sql.Timestamp) last.get("created_at")).toInstant(),
                    UUID.fromString(String.valueOf(last.get("id"))));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", items);
        body.put("next_cursor", next);
        return body;
    }

    private boolean runExists(long id) {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM batch_job_execution WHERE job_execution_id = ?",
                Long.class, id);
        return count != null && count > 0;
    }

    private boolean runHasFindingsForOrg(long id, UUID org) {
        Long count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM reconciliation_findings f
                JOIN wallets w ON w.id = f.wallet_id
                WHERE f.run_id = ? AND w.organization_id = ?
                """, Long.class, id, org);
        return count != null && count > 0;
    }

    private static Map<String, Object> findingView(Map<String, Object> raw) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", String.valueOf(raw.get("id")));
        body.put("finding_type", raw.get("finding_type"));
        body.put("organization_id", raw.get("organization_id") == null
                ? null : raw.get("organization_id").toString());
        body.put("wallet_id", raw.get("wallet_id") == null
                ? null : raw.get("wallet_id").toString());
        body.put("transaction_group_id", raw.get("transaction_id") == null
                ? null : raw.get("transaction_id").toString());
        body.put("expected", raw.get("expected"));
        body.put("actual", raw.get("actual"));
        body.put("delta", raw.get("delta"));
        body.put("created_at", raw.get("created_at") == null
                ? null : raw.get("created_at").toString());
        return body;
    }
}
