package com.payflow.reconciliation;

import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.batch.core.StepExecution;
import org.springframework.batch.core.StepExecutionListener;
import org.springframework.batch.item.Chunk;
import org.springframework.batch.item.ItemWriter;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Writes findings to reconciliation_findings (FR-6.3, FR-6.4). run_id is
 * the Spring Batch JobExecution id; the job never edits wallets or ledger
 * rows.
 */
@Component
@StepScope
public class FindingWriter implements ItemWriter<ReconciliationFinding>,
        StepExecutionListener {

    private final NamedParameterJdbcTemplate jdbc;
    private StepExecution stepExecution;

    public FindingWriter(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Spring Batch 5 cannot autowire a StepExecution into a bean constructor;
     * the only supported access is through StepExecutionListener (or SpEL).
     * The writer is registered as a step listener on both steps.
     */
    @Override
    public void beforeStep(StepExecution stepExecution) {
        this.stepExecution = stepExecution;
    }

    @Override
    public void write(Chunk<? extends ReconciliationFinding> chunk) {
        long runId = stepExecution.getJobExecution().getId();
        for (ReconciliationFinding finding : chunk) {
            jdbc.update("""
                    INSERT INTO reconciliation_findings
                        (id, run_id, finding_type, wallet_id, transaction_id, expected, actual, delta)
                    VALUES (:id, :runId, :findingType, :walletId, :transactionId, :expected, :actual, :delta)
                    """, new MapSqlParameterSource()
                    .addValue("id", UUID.randomUUID())
                    .addValue("runId", runId)
                    .addValue("findingType", finding.findingType())
                    .addValue("walletId", finding.walletId())
                    .addValue("transactionId", finding.transactionId())
                    .addValue("expected", finding.expected())
                    .addValue("actual", finding.actual())
                    .addValue("delta", finding.delta()));
        }
    }
}
