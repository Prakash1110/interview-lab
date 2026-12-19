package com.example.interview;

import static com.example.interview.InterviewData.Mode.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class AiProviderGuardTest {
    private final AiProviderGuard guard = limited(60, 8, 10);

    static AiProviderGuard limited(int rpm, int live, int feedback) {
        var budget = new ProviderLimits.Budget(rpm, live, feedback);
        return new AiProviderGuard(new ProviderLimits(budget, budget));
    }

    @Test
    void sharedRateLimitReservesInteractiveRequestsAndIsolatesProviders() {
        var small = limited(5, 1, 1);
        for (int i = 0; i < 4; i++) small.execute(GEMINI, true, () -> "feedback");
        for (int i = 0; i < 6; i++) assertLocalRefusal(small, true, HttpStatus.TOO_MANY_REQUESTS);
        // Local refusals did not open the breaker, spend the last permit or leak slots.
        assertThat(small.execute(GEMINI, false, () -> "live")).isEqualTo("live");
        assertLocalRefusal(small, false, HttpStatus.TOO_MANY_REQUESTS);
        assertThat(small.execute(OPENAI, true, () -> "other")).isEqualTo("other");
        assertThat(small.execute(DEMO, false, () -> "local")).isEqualTo("local");
    }

    @Test
    void aRetryRequiresAnotherPermitAndReleasesItsPreviousSlot() {
        var small = limited(2, 1, 1);
        var tries = new AtomicInteger();
        assertThat(small.execute(GEMINI, false, () -> {
            if (tries.incrementAndGet() == 1) throw new ResponseStatusException(HttpStatus.BAD_GATEWAY);
            return "ok";
        })).isEqualTo("ok");
        assertThat(tries.get()).isEqualTo(2);
        assertLocalRefusal(small, true, HttpStatus.TOO_MANY_REQUESTS);
    }

    @Test
    void busyFeedbackCannotBlockLiveTrafficOrConsumePermitsForRefusedCalls() throws Exception {
        var small = limited(5, 1, 1);
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var first = CompletableFuture.supplyAsync(() -> small.execute(GEMINI, true, () -> {
            started.countDown();
            try {
                if (!release.await(10, TimeUnit.SECONDS)) throw new AssertionError("Still blocked");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError(interrupted);
            }
            return "done";
        }));
        try {
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            for (int i = 0; i < 6; i++) assertLocalRefusal(small, true, HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(small.execute(GEMINI, false, () -> {
                assertLocalRefusal(small, false, HttpStatus.SERVICE_UNAVAILABLE);
                return "interactive";
            })).isEqualTo("interactive");
            assertThat(small.execute(OPENAI, true, () -> "feedback")).isEqualTo("feedback");
        } finally {
            release.countDown();
        }
        assertThat(first.get(5, TimeUnit.SECONDS)).isEqualTo("done");
        for (int i = 0; i < 3; i++) small.execute(GEMINI, true, () -> "free again");
        assertLocalRefusal(small, false, HttpStatus.TOO_MANY_REQUESTS);
    }

    private void assertLocalRefusal(AiProviderGuard limited, boolean background, HttpStatus status) {
        assertThatThrownBy(() -> limited.execute(GEMINI, background, () -> {
            throw new AssertionError("Refused calls must never reach the provider");
        })).isInstanceOfSatisfying(ProviderBusyException.class, e -> {
            assertThat(e.contacted()).isFalse();
            assertThat(e.getStatusCode()).isEqualTo(status);
            assertThat(e.retrySeconds()).isPositive();
            assertThat(e.getHeaders().getFirst("Retry-After")).isEqualTo(Integer.toString(e.retrySeconds()));
        });
    }

    @Test
    void interactiveGenerationRetriesOneTransientFailure() {
        var attempts = new AtomicInteger();
        String answer = guard.execute(GEMINI, false, () -> {
            if (attempts.incrementAndGet() == 1) throw new ResponseStatusException(HttpStatus.BAD_GATEWAY);
            return "follow-up";
        });
        assertThat(answer).isEqualTo("follow-up");
        assertThat(attempts.get()).isEqualTo(2);
    }

    @Test
    void persistentFailureRetriesOnceForInteractiveCallsAndNeverInsideTheWorker() {
        assertAttempts(false, new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE), 2);
        assertAttempts(true, new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE), 1);
    }

    @Test
    void invalidSettingsQuotaAndTimeoutsDoNotTriggerInteractiveRetries() {
        for (int i = 0; i < 6; i++) {
            assertAttempts(false, new ProviderConfigurationException("Invalid model"), 1);
        }
        assertAttempts(false, new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS), 1);
        assertAttempts(false, new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT), 1);
        assertThat(guard.execute(GEMINI, false, () -> "ready")).isEqualTo("ready");
    }

    @Test
    void interruptedRequestIsNeverRetried() {
        var attempts = new AtomicInteger();
        try {
            assertThatThrownBy(() -> guard.execute(GEMINI, false, () -> {
                attempts.incrementAndGet();
                Thread.currentThread().interrupt();
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY);
            })).isInstanceOf(ResponseStatusException.class);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
        assertThat(attempts.get()).isOne();
    }

    @Test
    void circuitOpensAtThreeFailuresInFiveCallsAndOnlyBlocksTheAffectedProvider() {
        for (int i = 0; i < 2; i++) guard.execute(GEMINI, true, () -> "ok");
        for (int i = 0; i < 3; i++) assertAttempts(true, new ResponseStatusException(HttpStatus.BAD_GATEWAY), 1);
        assertThatThrownBy(() -> guard.execute(GEMINI, false, () -> {
            throw new AssertionError("The provider must not receive this call");
        })).isInstanceOfSatisfying(ResponseStatusException.class, error ->
                assertThat(error.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
        assertThat(guard.execute(OPENAI, true, () -> "ok")).isEqualTo("ok");
        assertThat(guard.execute(DEMO, false, () -> "demo")).isEqualTo("demo");
    }

    private void assertAttempts(boolean background, ResponseStatusException failure, int expected) {
        var attempts = new AtomicInteger();
        assertThatThrownBy(() -> guard.execute(GEMINI, background, () -> {
            attempts.incrementAndGet();
            throw failure;
        })).isSameAs(failure);
        assertThat(attempts.get()).isEqualTo(expected);
    }
}
