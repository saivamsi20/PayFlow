package com.payflow.reconciliation;

import org.springframework.batch.core.Job;
import org.springframework.batch.core.JobParameters;
import org.springframework.batch.core.JobParametersBuilder;
import org.springframework.batch.core.launch.JobLauncher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** FR-6.1: launches the job nightly at 0 0 2 * * * Asia/Kolkata. */
@Component
public class ReconciliationScheduler {

    private final JobLauncher launcher;
    private final Job reconciliationJob;

    public ReconciliationScheduler(JobLauncher launcher, Job reconciliationJob) {
        this.launcher = launcher;
        this.reconciliationJob = reconciliationJob;
    }

    @Scheduled(cron = "${payflow.reconciliation.cron:0 0 2 * * *}",
            zone = "${payflow.reconciliation.zone:Asia/Kolkata}")
    public void runNightly() throws Exception {
        launch();
    }

    /** Tests launch the same path through JobLauncher (FR-6.1). */
    public org.springframework.batch.core.JobExecution launch() throws Exception {
        JobParameters params = new JobParametersBuilder()
                .addString("startedAt", java.time.Instant.now().toString())
                .toJobParameters();
        return launcher.run(reconciliationJob, params);
    }
}
