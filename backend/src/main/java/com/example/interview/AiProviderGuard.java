package com.example.interview;

import com.example.interview.InterviewData.Mode;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import java.time.Duration;
import java.util.Map;
import java.util.function.Supplier;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
final class AiProviderGuard {
    private static final Duration COOLDOWN = Duration.ofSeconds(20);
    private static final CircuitBreakerConfig POLICY = CircuitBreakerConfig.custom()
            .slidingWindowSize(10)
            .minimumNumberOfCalls(5)
            .failureRateThreshold(60)
            .waitDurationInOpenState(COOLDOWN)
            .permittedNumberOfCallsInHalfOpenState(1)
            .ignoreException(error -> !providerFailure(error))
            .build();

    private final Map<Mode, CircuitBreaker> breakers = Map.of(
            Mode.GEMINI, CircuitBreaker.of("gemini", POLICY),
            Mode.OPENAI, CircuitBreaker.of("openai", POLICY));
    private final Map<Mode, ProviderCapacity> capacities;

    AiProviderGuard(ProviderLimits limits) {
        capacities = Map.of(Mode.GEMINI, new ProviderCapacity("gemini", limits.gemini()),
                Mode.OPENAI, new ProviderCapacity("openai", limits.openai()));
    }

    private final Retry interactive = Retry.of("interactive-generation", RetryConfig.custom()
            .maxAttempts(2)
            .waitDuration(Duration.ofMillis(250))
            .retryOnException(AiProviderGuard::canRetry)
            .build());

    <T> T execute(Mode mode, boolean background, Supplier<T> call) {
        if (mode == Mode.DEMO) return call.get();
        var breaker = breakers.get(mode);
        var capacity = capacities.get(mode);
        // Every retry needs fresh admission. Local refusals are ignored by the breaker.
        Supplier<T> attempt = () -> breaker.executeSupplier(() -> capacity.execute(background, call));
        try {
            return background ? attempt.get() : interactive.executeSupplier(attempt);
        } catch (CallNotPermittedException open) {
            throw ProviderBusyException.local(HttpStatus.SERVICE_UNAVAILABLE,
                    "The AI provider is temporarily unavailable.", (int) COOLDOWN.toSeconds());
        }
    }

    private static boolean providerFailure(Throwable error) {
        if (Thread.currentThread().isInterrupted() || error instanceof ProviderConfigurationException) {
            return false;
        }
        if (error instanceof ProviderBusyException busy) return busy.contacted();
        return error instanceof ResponseStatusException response
                && (response.getStatusCode().is5xxServerError() || response.getStatusCode().value() == 429);
    }

    private static boolean canRetry(Throwable error) {
        // Quota errors and timeouts count towards the breaker, but replaying them immediately is expensive.
        return !(error instanceof ProviderBusyException) && providerFailure(error)
                && error instanceof ResponseStatusException response
                && (response.getStatusCode().value() == 502 || response.getStatusCode().value() == 503);
    }
}
