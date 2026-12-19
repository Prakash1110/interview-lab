package com.example.interview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.web.ErrorResponseException;

class AuthAttemptLimitTest {
    @Test
    void accountsShareAGlobalLimitAndRejectedRequestsDoNotExtendTheWait() {
        AtomicLong now = new AtomicLong();
        var limit = new AuthAttemptLimit(2, 3, now::get);
        limit.check("one");
        now.set(Duration.ofSeconds(10).toNanos());
        limit.check("two");
        limit.check("two");
        assertThatThrownBy(() -> limit.check("three"))
                .isInstanceOfSatisfying(ErrorResponseException.class, ex ->
                        assertThat(ex.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("50"));
        now.set(Duration.ofSeconds(60).toNanos());
        assertThatThrownBy(() -> limit.check("two"))
                .isInstanceOfSatisfying(ErrorResponseException.class, ex ->
                        assertThat(ex.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("10"));
        limit.check("three");
        now.set(Duration.ofSeconds(70).toNanos());
        limit.check("two");
    }

    @Test
    void concurrentAttemptsRespectTheSameLimit() {
        var limit = new AuthAttemptLimit(5, 60, () -> 0L);
        long allowed = IntStream.range(0, 40).parallel().filter(i -> {
            try {
                limit.check("same");
                return true;
            } catch (ErrorResponseException limited) {
                assertThat(limited.getStatusCode().value()).isEqualTo(429);
                return false;
            }
        }).count();
        assertThat(allowed).isEqualTo(5);
    }

    @Test
    void signingKeyIsStableWhenConfiguredAndRejectsInvalidConfiguration() throws Exception {
        var config = new SecurityConfig();
        var key = config.accessTokenKey("");
        var encoded = Base64.getEncoder().encodeToString(key.getEncoded());
        assertThat(config.accessTokenKey(encoded)).isEqualTo(key);
        assertThat(config.accessTokenKey("")).isNotEqualTo(key);
        assertThatThrownBy(() -> config.accessTokenKey("invalid-key")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> config.accessTokenKey("YWJj")).isInstanceOf(IllegalStateException.class);
    }
}
