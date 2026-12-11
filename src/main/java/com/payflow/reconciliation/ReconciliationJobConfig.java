package com.payflow.reconciliation;

import org.springframework.batch.core.Job;
import org.springframework.batch.core.Step;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.item.database.JdbcCursorItemReader;
import org.springframework.batch.item.database.builder.JdbcCursorItemReaderBuilder;
import org.springframework.batch.item.database.builder.JdbcBatchItemWriterBuilder;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.transaction.PlatformTransactionManager;

import javax.sql.DataSource;
import java.util.UUID;

/**
 * Nightly reconciliation (FR-6): wallet balances against their ledger sums
 * and per-transaction zero-sum checks. Chunk size 1,000 (FR-6.3). The job
 * never edits a wallet or a ledger row — it only writes findings.
 */
@Configuration
public class ReconciliationJobConfig {

    public static final String JOB_NAME = "reconciliationJob";

    @Bean
    public JdbcCursorItemReader<WalletRow> walletRowReader(DataSource dataSource) {
        return new JdbcCursorItemReaderBuilder<WalletRow>()
                .name("walletRowReader")
                .dataSource(dataSource)
                .sql("""
                        SELECT w.id AS wallet_id, w.organization_id, w.cached_balance,
                               COALESCE((SELECT SUM(CASE WHEN e.direction = 'CREDIT' THEN e.amount
                                                         ELSE -e.amount END)
                                         FROM ledger_entries e WHERE e.wallet_id = w.id), 0) AS ledger_sum
                        FROM wallets w
                        ORDER BY w.id
                        """)
                .rowMapper(new DataClassRowMapper<>(WalletRow.class))
                .build();
    }

    @Bean
    public JdbcCursorItemReader<TransactionRow> transactionRowReader(DataSource dataSource) {
        return new JdbcCursorItemReaderBuilder<TransactionRow>()
                .name("transactionRowReader")
                .dataSource(dataSource)
                .sql("""
                        SELECT transaction_id,
                               SUM(CASE WHEN direction = 'CREDIT' THEN amount ELSE -amount END) AS signed
                        FROM ledger_entries
                        GROUP BY transaction_id
                        HAVING SUM(CASE WHEN direction = 'CREDIT' THEN amount ELSE -amount END) <> 0
                        ORDER BY transaction_id
                        """)
                .rowMapper(new DataClassRowMapper<>(TransactionRow.class))
                .build();
    }

    @Bean
    public WalletCheckProcessor walletCheckProcessor(LedgerSnapshotReader reader) {
        return new WalletCheckProcessor(reader);
    }

    @Bean
    public Step walletCheckStep(JobRepository jobRepository,
                                PlatformTransactionManager transactionManager,
                                JdbcCursorItemReader<WalletRow> walletRowReader,
                                WalletCheckProcessor processor,
                                FindingWriter writer) {
        return new StepBuilder("walletCheck", jobRepository)
                .<WalletRow, ReconciliationFinding>chunk(1000, transactionManager) // FR-6.3
                .reader(walletRowReader)
                .processor(processor)
                .writer(writer)
                // FindingWriter reads the StepExecution in beforeStep (Spring
                // Batch 5 has no bean of that type to autowire).
                .listener(writer)
                .build();
    }

    @Bean
    public Step transactionCheckStep(JobRepository jobRepository,
                                     PlatformTransactionManager transactionManager,
                                     JdbcCursorItemReader<TransactionRow> transactionRowReader,
                                     FindingWriter writer) {
        return new StepBuilder("transactionCheck", jobRepository)
                .<TransactionRow, ReconciliationFinding>chunk(1000, transactionManager)
                .reader(transactionRowReader)
                .processor(this::toTransactionFinding)
                .writer(writer)
                .listener(writer)
                .build();
    }

    ReconciliationFinding toTransactionFinding(TransactionRow row) {
        return ReconciliationFinding.unbalanced(row.transactionId(), 0, row.signed());
    }

    @Bean
    public Job reconciliationJob(JobRepository jobRepository,
                                 @Qualifier("walletCheckStep") Step walletCheckStep,
                                 @Qualifier("transactionCheckStep") Step transactionCheckStep,
                                 ReconciliationJobListener listener) {
        return new JobBuilder(JOB_NAME, jobRepository)
                .listener(listener)
                .start(walletCheckStep)
                .next(transactionCheckStep)
                .build();
    }

    /** Rows from the readers. */
    public record WalletRow(UUID walletId, UUID organizationId, long cachedBalance,
                            long ledgerSum) {
    }

    public record TransactionRow(UUID transactionId, long signed) {
    }
}
