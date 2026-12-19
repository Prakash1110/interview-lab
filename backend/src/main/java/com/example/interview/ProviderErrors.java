package com.example.interview;

import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

final class ProviderErrors {
    private ProviderErrors() {
    }

    static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                "The interview model could not respond. Check the server’s model settings or try again.");
    }

    // Providers may send Retry-After as a delay in seconds or as an HTTP date.
    private static int retryAfter(String value) {
        try {
            long seconds;
            if (value.matches("[0-9]+")) {
                seconds = Long.parseLong(value);
            } else {
                var deadline = ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
                seconds = Duration.between(Instant.now(), deadline).getSeconds() + 1;
            }
            return (int) Math.max(1, Math.min(86_400, seconds));
        } catch (NumberFormatException | DateTimeParseException invalid) {
            return 0;
        }
    }

    static ResponseStatusException fromHttp(String provider, int status, String retryAfter) {
        if (status == 429) {
            int delay = retryAfter(retryAfter);
            return ProviderBusyException.upstream(HttpStatus.TOO_MANY_REQUESTS, delay == 0 ? 20 : delay);
        }
        if (status == 503) {
            int delay = retryAfter(retryAfter);
            if (delay > 0) return ProviderBusyException.upstream(HttpStatus.SERVICE_UNAVAILABLE, delay);
        }
        if (status == 408 || status == 504) {
            return new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT,
                    "The AI provider took too long to respond. Try again later.");
        }
        if (status >= 400 && status < 500) {
            return new ProviderConfigurationException(provider
                    + " rejected the request. Check the API key, project access and model settings.");
        }
        return unavailable();
    }
}
