package com.payflow.security;

import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.ConsumptionProbe;
import io.github.bucket4j.distributed.ExpirationAfterWriteStrategy;
import io.github.bucket4j.distributed.proxy.ProxyManager;
import io.github.bucket4j.redis.redisson.cas.RedissonBasedProxyManager;
import org.redisson.api.RedissonClient;
import org.redisson.command.CommandAsyncExecutor;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Bucket4j buckets backed by Redis via Redisson (PRD 7.3).
 * General 200 / 100 per s, mutating 40 / 20 per s, auth 10 per minute.
 */
@Component
public class RedisBucketProvider {

    public enum Kind { ALLOWED, EXHAUSTED, REDIS_DOWN }

    public record Result(Kind kind, long remaining) {
        static Result allowed(long remaining) { return new Result(Kind.ALLOWED, remaining); }
        static Result exhausted() { return new Result(Kind.EXHAUSTED, 0); }
        static Result redisDown() { return new Result(Kind.REDIS_DOWN, -1); }
    }

    private final ProxyManager<String> proxyManager;

    public RedisBucketProvider(RedissonClient redisson) {
        // RedissonBasedProxyManager.builderFor takes a CommandAsyncExecutor;
        // the Redisson implementation exposes it via getCommandExecutor().
        CommandAsyncExecutor executor = ((org.redisson.Redisson) redisson).getCommandExecutor();
        this.proxyManager = RedissonBasedProxyManager.<String>builderFor(executor)
                .withExpirationStrategy(
                        ExpirationAfterWriteStrategy.basedOnTimeForRefillingBucketUpToMax(
                                Duration.ofSeconds(90)))
                .build();
    }

    public Result tryConsume(String key, String bucketKind) {
        try {
            BucketConfiguration config = configuration(bucketKind);
            ConsumptionProbe probe = proxyManager
                    .builder()
                    .build(key, () -> config)
                    .tryConsumeAndReturnRemaining(1);
            return probe.isConsumed() ? Result.allowed(probe.getRemainingTokens()) : Result.exhausted();
        } catch (RuntimeException e) {
            return Result.redisDown();
        }
    }

    private static BucketConfiguration configuration(String bucketKind) {
        return BucketConfiguration.builder().addLimit(bandwidth(bucketKind)).build();
    }

    private static Bandwidth bandwidth(String bucketKind) {
        return switch (bucketKind) {
            case "mutating" -> Bandwidth.builder()
                    .capacity(40).refillGreedy(20, Duration.ofSeconds(1)).build();
            case "auth" -> Bandwidth.builder()
                    .capacity(10).refillGreedy(10, Duration.ofMinutes(1)).build();
            default -> Bandwidth.builder()
                    .capacity(200).refillGreedy(100, Duration.ofSeconds(1)).build();
        };
    }
}
