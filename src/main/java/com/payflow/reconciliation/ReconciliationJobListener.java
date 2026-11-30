package com.payflow.reconciliation;

import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.batch.core.ExitStatus;
import org.springframework.batch.core.JobExecution;
import org.springframework.batch.core.JobExecutionListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicLong;

/**
 * FR-6.4/6.6: run summary via Spring Batch metadata, gauge
 * payflow_reconciliation_anomalies, one ERROR log per finding with the
 * run's correlation id, and the payflow_ledger_imbalance_total counter.
 */
@Component
public class ReconciliationJobListener implements JobExecutionListener {

    private static final Logger log = LoggerFactory.getLogger(ReconciliationJobListener.class);

    private final JdbcTemplate jdbc;
    private final MeterRegistry meters;
    private final AtomicLong anomaliesGauge = new AtomicLong(0);

    public ReconciliationJobListener(JdbcTemplate jdbc,
                                     MeterRegistry meters) {
        this.jdbc = jdbc;
        this.meters = meters;
        meters.gauge("payflow_reconciliation_anomalies", anomaliesGauge);
    }

    @Override
    public void beforeJob(JobExecution execution) {
        String correlationId = "rec-" + execution.getId();
        MDC.put("correlationId", correlationId);
        execution.getExecutionContext().putString("correlationId", correlationId);
    }

    @Override
    public void afterJob(JobExecution execution) {
        try {
            long runId = execution.getId();
            Long anomalies = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM reconciliation_findings WHERE run_id = ?",
                    Long.class, runId);
            anomaliesGauge.set(anomalies == null ? 0 : anomalies);
            Long mismatches = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM reconciliation_findings "
                            + "WHERE run_id = ? AND finding_type = 'BALANCE_MISMATCH'",
                    Long.class, runId);
            if (mismatches != null && mismatches > 0) {
                meters.counter("payflow_ledger_imbalance_total").increment(mismatches);
            }
            if (anomalies != null && anomalies > 0) {
                execution.setExitStatus(new ExitStatus("COMPLETED_WITH_ANOMALIES"));
                // Per-finding ERROR lines with the run correlation id (FR-6.6)
                jdbc.query(
                        "SELECT finding_type, COALESCE(wallet_id::text, '') AS w, "
                                + "COALESCE(transaction_id::text, '') AS t, expected, actual, delta "
                                + "FROM reconciliation_findings WHERE run_id = ?",
                        rs -> {
                            log.error("Reconciliation finding [{}] wallet={} txn={} expected={} actual={} delta={}",
                                    rs.getString(1), rs.getString(2), rs.getString(3),
                                    rs.getLong(4), rs.getLong(5), rs.getLong(6));
                        }, runId);
            } else {
                execution.setExitStatus(ExitStatus.COMPLETED);
            }
        } finally {
            MDC.remove("correlationId");
        }
    }
}
