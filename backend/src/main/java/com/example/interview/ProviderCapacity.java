package com.example.interview;

import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.ratelimiter.RateLimiter;
import io.github.resilience4j.ratelimiter.RateLimiterConfig;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.springframework.http.HttpStatus;

final class ProviderCapacity {
    private static final Duration WINDOW = Duration.ofMinutes(1);
    private final Bulkhead interactive;
    private final Bulkhead feedback;
    private final RateLimiter total;
    private final RateLimiter feedbackBudget;
    private final long windowStart;
    private final AtomicLong resumeAtMillis = new AtomicLong();

    ProviderCapacity(String name, ProviderLimits.Budget limits) {
        interactive = bulkhead(name + "-interactive", limits.interactiveConcurrency());
        feedback = bulkhead(name + "-feedback", limits.feedbackConcurrency());
        int rpm = limits.requestsPerMinute();
        total = limiter(name, rpm);
        // Live calls can use the whole budget. Keep scoring possible even on a one-request plan.
        feedbackBudget = limiter(name + "-feedback", Math.max(1, (int) (rpm * 4L / 5)));
        windowStart = System.nanoTime();
    }

    private static Bulkhead bulkhead(String name, int concurrency) {
        return Bulkhead.of(name, BulkheadConfig.custom().maxConcurrentCalls(concurrency)
                .maxWaitDuration(Duration.ZERO).build());
    }

    private static RateLimiter limiter(String name, int requests) {
        return RateLimiter.of(name, RateLimiterConfig.custom().limitForPeriod(requests)
                .limitRefreshPeriod(WINDOW).timeoutDuration(Duration.ZERO).build());
    }

    <T> T execute(boolean background, Supplier<T> call) {
        long remaining = resumeAtMillis.get() - System.currentTimeMillis();
        if (remaining > 0) {
            throw ProviderBusyException.local(HttpStatus.SERVICE_UNAVAILABLE,
                    "The AI provider is cooling down.", (int) ((remaining + 999) / 1000));
        }

        var slots = background ? feedback : interactive;
        if (!slots.tryAcquirePermission()) {
            throw ProviderBusyException.local(HttpStatus.SERVICE_UNAVAILABLE,
                    "All AI slots for this operation are busy.", 2);
        }
        try {
            // Check the feedback ceiling first so a refused job cannot take an interactive permit.
            if ((background && !feedbackBudget.acquirePermission()) || !total.acquirePermission()) {
                long nanos = WINDOW.toNanos() - (System.nanoTime() - windowStart) % WINDOW.toNanos();
                throw ProviderBusyException.local(HttpStatus.TOO_MANY_REQUESTS,
                        "The AI request limit has been reached.", (int) ((nanos + 999_999_999) / 1_000_000_000));
            }
            return call.get();
        } catch (ProviderBusyException busy) {
            if (busy.contacted()) {
                resumeAtMillis.accumulateAndGet(System.currentTimeMillis() + busy.retrySeconds() * 1000L, Math::max);
            }
            throw busy;
        } finally {
            slots.onComplete();
        }
    }
}
