package com.example.interview;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Only a request that actually reached the provider should spend a scoring attempt. */
final class ProviderBusyException extends ResponseStatusException {
    private final int retrySeconds;
    private final boolean contacted;

    private ProviderBusyException(HttpStatus status, String reason, int seconds, boolean contacted) {
        super(status, reason + " Try again in " + seconds + (seconds == 1 ? " second." : " seconds."));
        this.retrySeconds = seconds;
        this.contacted = contacted;
    }

    static ProviderBusyException local(HttpStatus status, String reason, int seconds) {
        return new ProviderBusyException(status, reason, seconds, false);
    }

    static ProviderBusyException upstream(HttpStatus status, int seconds) {
        String reason = status == HttpStatus.TOO_MANY_REQUESTS
                ? "The AI provider's quota has been reached." : "The AI provider is temporarily unavailable.";
        return new ProviderBusyException(status, reason, seconds, true);
    }

    boolean contacted() { return contacted; }
    int retrySeconds() { return retrySeconds; }

    @Override
    public HttpHeaders getHeaders() {
        var headers = new HttpHeaders();
        headers.set(HttpHeaders.RETRY_AFTER, Integer.toString(retrySeconds));
        return headers;
    }
}
