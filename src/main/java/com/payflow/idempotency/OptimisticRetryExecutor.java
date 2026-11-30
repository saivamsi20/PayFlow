package com.payflow.idempotency;

import com.payflow.common.error.ApiProblemException;
import com.payflow.common.error.ErrorCode;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Component;

import java.security.SecureRandom;

/**
 * FR-4.7: on OptimisticLockingFailureException retry up to 3 times with
 * 25 ms, 50 ms and 100 ms delays (+/- 20% jitter), then 409
 * CONCURRENT_MODIFICATION.
 */
@Component
public class OptimisticRetryExecutor {

    private static final long[] DELAYS_MS = {25, 50, 100};
    private static final SecureRandom RANDOM = new SecureRandom();

    private final io.micrometer.core.instrument.MeterRegistry meters;
    private final io.micrometer.core.instrument.Counter retries;

    public OptimisticRetryExecutor(io.micrometer.core.instrument.MeterRegistry meters) {
        this.meters = meters;
        this.retries = meters.counter("payflow_optimistic_lock_retries_total");
    }

    public <T> T execute(java.util.function.Supplier<T> work) {
        OptimisticLockingFailureException last = null;
        for (int attempt = 0; attempt <= DELAYS_MS.length; attempt++) {
            try {
                return work.get();
            } catch (OptimisticLockingFailureException e) {
                last = e;
                if (attempt == DELAYS_MS.length) {
                    break;
                }
                retries.increment();
                sleepWithJitter(DELAYS_MS[attempt]);
            }
        }
        throw new ApiProblemException(ErrorCode.CONCURRENT_MODIFICATION,
                "Optimistic lock retries exhausted");
    }

    private static void sleepWithJitter(long baseMs) {
        double jitter = 0.8 + RANDOM.nextDouble() * 0.4; // +/- 20%
        long delay = (long) Math.max(1, baseMs * jitter);
        try {
            Thread.sleep(delay);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ApiProblemException(ErrorCode.CONCURRENT_MODIFICATION,
                    "Interrupted during optimistic retry");
        }
    }
}
