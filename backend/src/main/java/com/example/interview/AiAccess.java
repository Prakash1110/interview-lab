package com.example.interview;

import com.example.interview.MatchAnalysis.Draft;
import com.example.interview.MatchAnalysis.Report;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.ErrorResponseException;
import tools.jackson.databind.ObjectMapper;

@Service
class AiAccess {
    private static final Duration WINDOW = Duration.ofMinutes(1);
    private record Budget(long start, AtomicInteger used) {}

    private final Cache<UUID, Budget> limits = Caffeine.newBuilder()
            .maximumSize(10_000).expireAfterWrite(WINDOW).build();
    private final Cache<String, Report> reports = Caffeine.newBuilder()
            .maximumSize(256).expireAfterWrite(Duration.ofMinutes(15)).build();
    private final ObjectMapper json;
    private final int limit;

    AiAccess(ObjectMapper json, @Value("${interview.ai.requests-per-minute:20}") int limit) {
        if (limit <= 0) throw new IllegalArgumentException("AI requests per minute must be positive.");
        this.json = json;
        this.limit = limit;
    }

    // The first request starts the window. Rejections never extend it.
    void check(UUID owner) {
        Budget budget = limits.get(owner, key -> new Budget(System.nanoTime(), new AtomicInteger()));
        if (budget.used().incrementAndGet() <= limit) return;

        long elapsed = Duration.ofNanos(System.nanoTime() - budget.start()).toMillis();
        long seconds = Math.max(1L, (WINDOW.toMillis() - elapsed + 999) / 1000);
        var error = new ErrorResponseException(HttpStatus.TOO_MANY_REQUESTS);
        error.getHeaders().set(HttpHeaders.RETRY_AFTER, String.valueOf(seconds));
        error.setDetail("AI request limit reached. Try again in " + seconds + (seconds == 1 ? " second." : " seconds."));
        throw error;
    }

    Report cachedMatch(UUID owner, String scope, Draft draft, Supplier<Report> load) {
        // Only the first concurrent lookup for a new key pays for generation.
        return reports.get(matchKey(owner, scope, draft), ignored -> {
            check(owner);
            return load.get();
        });
    }

    private String matchKey(UUID owner, String scope, Draft draft) {
        try {
            var sha = MessageDigest.getInstance("SHA-256");
            byte[] inputs = json.writeValueAsBytes(List.of(owner, scope, draft.role(), draft.resume(), draft.jobDescription()));
            return HexFormat.of().formatHex(sha.digest(inputs));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
