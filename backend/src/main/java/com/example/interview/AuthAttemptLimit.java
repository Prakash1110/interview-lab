package com.example.interview;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.function.LongSupplier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.ErrorResponseException;

// One instance per endpoint. The global limit also bounds the queue for arbitrary email addresses.
final class AuthAttemptLimit {
    private static final long WINDOW = Duration.ofMinutes(1).toNanos();
    private record Attempt(String email, long time) {}

    private final Deque<Attempt> recent = new ArrayDeque<>();
    private final int perEmail;
    private final int total;
    private final LongSupplier clock;

    AuthAttemptLimit(int perEmail, int total) {
        this(perEmail, total, System::nanoTime);
    }

    AuthAttemptLimit(int perEmail, int total, LongSupplier clock) {
        this.perEmail = perEmail;
        this.total = total;
        this.clock = clock;
    }

    synchronized void check(String email) {
        long now = clock.getAsLong();
        while (!recent.isEmpty() && now - recent.getFirst().time() >= WINDOW) {
            recent.removeFirst();
        }
        long wait = recent.size() >= total ? WINDOW - (now - recent.getFirst().time()) : 0;
        int count = 0;
        for (var it = recent.descendingIterator(); it.hasNext();) {
            Attempt attempt = it.next();
            if (attempt.email().equals(email) && ++count == perEmail) {
                wait = Math.max(wait, WINDOW - (now - attempt.time()));
                break;
            }
        }
        if (wait > 0) {
            long seconds = 1 + Duration.ofNanos(wait - 1).toSeconds();
            var error = new ErrorResponseException(HttpStatus.TOO_MANY_REQUESTS);
            error.getHeaders().set(HttpHeaders.RETRY_AFTER, Long.toString(seconds));
            error.setDetail("Too many attempts. Try again in " + seconds + (seconds == 1 ? " second." : " seconds."));
            throw error;
        }
        recent.addLast(new Attempt(email, now));
    }
}
