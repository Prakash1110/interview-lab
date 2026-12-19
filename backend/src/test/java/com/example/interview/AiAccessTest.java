package com.example.interview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.interview.MatchAnalysis.Draft;
import com.example.interview.MatchAnalysis.Report;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.ErrorResponseException;
import tools.jackson.databind.ObjectMapper;

class AiAccessTest {
    private final ObjectMapper json = new ObjectMapper();
    private final Draft draft = new Draft("role", "cv", "jd");
    private final UUID owner = UUID.randomUUID();

    @Test
    void failedAnalysisIsNeverCached() {
        var access = new AiAccess(json, 2);
        assertThatThrownBy(() -> access.cachedMatch(owner, "demo", draft,
                () -> { throw new IllegalStateException("No report"); })).isInstanceOf(IllegalStateException.class);
        assertThat(report(access, owner, "demo", draft, "recovered")).isEqualTo("recovered");
        assertThat(report(access, owner, "demo", draft, "another")).isEqualTo("recovered");
        assertThatThrownBy(() -> access.check(owner)).isInstanceOf(ErrorResponseException.class);
    }

    @Test
    void cacheMissesChargeOnlyTheMatchingAccount() {
        var access = new AiAccess(json, 6);
        assertThat(report(access, owner, "gemini:v1", draft, "original")).isEqualTo("original");
        assertThat(report(access, owner, "gemini:v1", draft, "miss")).isEqualTo("original");
        assertThat(report(access, owner, "openai:v1", draft, "changed")).isEqualTo("changed");
        assertThat(report(access, owner, "gemini:v2", draft, "model")).isEqualTo("model");
        for (var edit : List.of(new Draft("role", "new cv", "jd"), new Draft("new role", "cv", "jd"),
                new Draft("role", "cv", "new jd"))) {
            assertThat(report(access, owner, "gemini:v1", edit, "edited")).isEqualTo("edited");
        }
        assertThat(report(access, UUID.randomUUID(), "gemini:v1", draft, "other")).isEqualTo("other");
        assertThatThrownBy(() -> access.check(owner)).isInstanceOf(ErrorResponseException.class);
    }

    @Test
    void parallelRequestsRespectTheBudgetAndReportRemainingWait() {
        var access = new AiAccess(json, 3);
        var accepted = new AtomicInteger();
        var calls = IntStream.range(0, 12).mapToObj(i -> CompletableFuture.runAsync(() -> {
            try {
                access.check(owner);
                accepted.incrementAndGet();
            } catch (ErrorResponseException ex) {
                assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
                int wait = Integer.parseInt(ex.getHeaders().getFirst(HttpHeaders.RETRY_AFTER));
                assertThat(wait).isBetween(1, 60);
            }
        })).toArray(CompletableFuture<?>[]::new);
        CompletableFuture.allOf(calls).join();
        assertThat(accepted.get()).isEqualTo(3);
    }

    private String report(AiAccess access, UUID user, String scope, Draft input, String answer) {
        return access.cachedMatch(user, scope, input,
                () -> new Report(50, answer, List.of("Skill"), List.of(), List.of("Practice"), false)).summary();
    }
}
