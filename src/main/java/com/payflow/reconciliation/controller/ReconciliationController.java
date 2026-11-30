package com.payflow.reconciliation.controller;

import com.payflow.tenancy.CurrentUser;
import com.payflow.tenancy.Role;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * FR-6.5: reconciliation reporting. Organization roles see findings for
 * their own wallets; PLATFORM_ADMIN sees all. Status derives from the
 * Spring Batch job execution and the findings count.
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
    public List<Map<String, Object>> runs() {
        return jdbc.queryForList("""
                SELECT je.job_execution_id AS run_id,
                       je.start_time,
                       je.end_time,
                       je.status,
                       COALESCE(f.anomalies, 0) AS anomalies_found,
                       COALESCE(se.wallets_checked, 0) AS wallets_checked
                FROM batch_job_execution je
                LEFT JOIN (SELECT run_id, COUNT(*) AS anomalies
                           FROM reconciliation_findings GROUP BY run_id) f
                           ON f.run_id = je.job_execution_id
                LEFT JOIN (SELECT job_execution_id,
                                  MAX(read_count) AS wallets_checked
                           FROM batch_step_execution
                           WHERE step_name = 'walletCheck'
                           GROUP BY job_execution_id) se
                           ON se.job_execution_id = je.job_execution_id
                WHERE je.job_instance_id IN (SELECT job_instance_id FROM batch_job_instance
                                             WHERE job_name = 'reconciliationJob')
                ORDER BY je.start_time DESC
                LIMIT 50
                """);
    }

    @GetMapping("/runs/{id}/findings")
    public List<Map<String, Object>> findings(@PathVariable long id) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        boolean platformAdmin = auth instanceof com.payflow.security.UserAuthentication ua
                && ua.role() == Role.PLATFORM_ADMIN;
        if (platformAdmin) {
            return jdbc.queryForList("""
                    SELECT f.finding_type, f.wallet_id, f.transaction_id,
                           f.expected, f.actual, f.delta
                    FROM reconciliation_findings f
                    WHERE f.run_id = ?
                    """, id);
        }
        UUID org = CurrentUser.organizationId();
        return jdbc.queryForList("""
                SELECT f.finding_type, f.wallet_id, f.transaction_id,
                       f.expected, f.actual, f.delta
                FROM reconciliation_findings f
                JOIN wallets w ON w.id = f.wallet_id
                WHERE f.run_id = ? AND w.organization_id = ?
                """, id, org);
    }
}
