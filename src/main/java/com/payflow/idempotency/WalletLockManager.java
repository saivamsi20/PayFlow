package com.payflow.idempotency;

import com.payflow.common.error.ApiProblemException;
import com.payflow.common.error.ErrorCode;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * FR-4.6: Redisson wallet locks acquired before the database transaction
 * opens, in ascending wallet_id order, wait 2 s, lease 10 s; released
 * after commit or rollback (caller invokes release in afterCompletion).
 */
@Component
public class WalletLockManager {

    public static final Duration WAIT = Duration.ofSeconds(2);
    public static final Duration LEASE = Duration.ofSeconds(10);
    /** FR-4.6 / LLD D7: the whole set must be locked within 4 s (N wallets x 2 s can exceed the 10 s lease). */
    public static final Duration TOTAL_DEADLINE = Duration.ofSeconds(4);

    private final RedissonClient redisson;
    private final io.micrometer.core.instrument.MeterRegistry meters;

    public WalletLockManager(RedissonClient redisson, io.micrometer.core.instrument.MeterRegistry meters) {
        this.redisson = redisson;
        this.meters = meters;
    }

    /** Acquire every lock or throw WALLET_BUSY having released what was taken. */
    public LockedWallets lockAll(List<UUID> walletIds) {
        // LLD §7.2: order by the canonical string, not UUID.compareTo — the
        // JVM's signed 64-bit comparison disagrees with PostgreSQL's byte
        // order, and the app locks wallets while its transactions row-lock
        // them. Deadline budget (FR-4.6 / LLD D7): 4 s across the whole set.
        List<UUID> ordered = walletIds.stream().distinct()
                .sorted(Comparator.comparing(UUID::toString))
                .toList();
        long start = System.nanoTime();
        long deadline = start + TOTAL_DEADLINE.toNanos();
        List<RLock> acquired = new java.util.ArrayList<>(ordered.size());
        for (UUID walletId : ordered) {
            RLock lock = redisson.getLock("lock:wallet:" + walletId);
            long waitMs = Math.min(WAIT.toMillis(),
                    Math.max(1, (deadline - System.nanoTime()) / 1_000_000));
            boolean got;
            try {
                got = lock.tryLock(waitMs, LEASE.toMillis(), TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                releaseAll(acquired);
                throw new ApiProblemException(ErrorCode.WALLET_BUSY, "Interrupted acquiring wallet lock");
            } catch (RuntimeException e) {
                releaseAll(acquired);
                throw new ApiProblemException(ErrorCode.DEPENDENCY_UNAVAILABLE,
                        "Redis unavailable for wallet locking", Map.of("Retry-After", "5"));
            }
            if (!got) {
                releaseAll(acquired);
                throw new ApiProblemException(ErrorCode.WALLET_BUSY,
                        "Wallet lock not acquired within " + waitMs + " ms",
                        Map.of("Retry-After", "1"));
            }
            acquired.add(lock);
        }
        meters.timer("payflow_wallet_lock_wait_seconds")   // PRD 7.5
                .record(System.nanoTime() - start, java.util.concurrent.TimeUnit.NANOSECONDS);
        return new LockedWallets(acquired);
    }

    private static void releaseAll(List<RLock> locks) {
        for (RLock lock : locks) {
            try {
                if (lock.isHeldByCurrentThread()) {
                    lock.unlock();
                }
            } catch (RuntimeException ignored) {
                // lease expiry between check and unlock is acceptable
            }
        }
    }

    /** AutoCloseable so callers use try-with-resources around the transaction. */
    public final class LockedWallets implements AutoCloseable {
        private final List<RLock> locks;

        private LockedWallets(List<RLock> locks) {
            this.locks = locks;
        }

        @Override
        public void close() {
            releaseAll(locks);
        }
    }
}
