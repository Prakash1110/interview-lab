package com.example.interview;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.*;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.*;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.ObjectMapper;

// Compiled only into the test process. The application JAR and production source stay unchanged.
@Configuration(proxyBeanMethods = false)
class OfflineGemini {
    private static final String DUMMY = "local-simulation-only";

    @Bean @Primary
    GeminiAdapter simulationAdapter() {
        return new GeminiAdapter(DUMMY, "offline-simulator");
    }

    @Bean @Primary
    ModelClient simulationClient(AiProviderGuard guard, ObjectMapper json) {
        return new ModelClient(new InMemoryHttp(json), guard, json);
    }

    @Bean
    ApplicationRunner seedSyntheticSessions(JdbcClient db, AuthSessions sessions) {
        return args -> {
            if (!Files.isRegularFile(Path.of("test-cluster.marker")) ||
                    !System.getenv("INTERVIEW_DB_URL").matches("jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/postgres") ||
                    !db.sql("SELECT current_user").query(String.class).single().equals("sampleuser") ||
                    db.sql("SELECT count(*) FROM app_users").query(Integer.class).single() != 0)
                throw new IllegalStateException("An empty isolated load-test database is required");
            var tokens = new ArrayList<String>();
            for (int n = 0; n < Integer.getInteger("lab.users"); n++) {
                var id = UUID.randomUUID();
                var email = id + "@example.test";
                db.sql("INSERT INTO app_users (id, email, password_hash) VALUES (?, ?, ?)")
                        .params(id, email, "disabled-test-fixture").update();
                var login = sessions.start(id, email, "Load test", "");
                tokens.add(login.access().accessToken() + "," + login.refreshToken());
            }
            Files.write(Path.of("sessions.tmp"), tokens, StandardOpenOption.CREATE_NEW);
            Files.move(Path.of("sessions.tmp"), Path.of("sessions.ready"));
        };
    }

    // No real transport, no outbound requests. Only the three tested operations are accepted.
    static final class InMemoryHttp extends HttpClient {
        private final ObjectMapper json;
        private final AtomicInteger active = new AtomicInteger();
        private final AtomicInteger scoring = new AtomicInteger();
        InMemoryHttp(ObjectMapper json) { this.json = json; }

        @Override @SuppressWarnings("unchecked")
        public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler)
                throws IOException, InterruptedException {
            if (!request.headers().firstValue("x-goog-api-key").orElse("").equals(DUMMY))
                throw new IllegalStateException("Unexpected adapter");
            var bytes = new ByteArrayOutputStream();
            var complete = new CompletableFuture<Void>();
            request.bodyPublisher().orElseThrow().subscribe(new Flow.Subscriber<ByteBuffer>() {
                public void onSubscribe(Flow.Subscription sub) { sub.request(Long.MAX_VALUE); }
                public void onNext(ByteBuffer buffer) {
                    var block = new byte[buffer.remaining()];
                    buffer.get(block);
                    bytes.writeBytes(block);
                }
                public void onComplete() { complete.complete(null); }
                public void onError(Throwable error) { complete.completeExceptionally(error); }
            });
            complete.orTimeout(5, TimeUnit.SECONDS).join();
            var props = json.readTree(bytes.toByteArray()).at("/generationConfig/responseJsonSchema/properties");
            String name, text;
            if (props.has("summary") && props.has("questions")) {
                name = "feedback";
                text = """
                        {"summary":"Offline exercise","nextSteps":["Review edge cases","Retest"],
                         "questions":[{"number":1,"strength":"A","improvement":"B","score":7},
                                      {"number":2,"strength":"C","improvement":"D","score":8},
                                      {"number":3,"strength":"E","improvement":"F","score":9}]}
                        """;
            } else if (props.has("questions")) {
                name = "plan";
                text = """
                        {"questions":[{"skill":"Java","question":"How would you handle retries?","rubric":"Idempotency"},
                                      {"skill":"SQL","question":"How do you reserve inventory?","rubric":"Atomic update"},
                                      {"skill":"Testing","question":"How would you test concurrency?","rubric":"Isolation"}]}
                        """;
            } else if (props.has("question")) {
                name = "followUp";
                text = "{\"question\":\"How would you verify that behavior?\"}";
            } else throw new IllegalStateException("Unsupported task");
            int delay = Integer.getInteger("lab." + name + "Ms");
            int pending = active.incrementAndGet();
            int feedbackInFlight = name.equals("feedback") ? scoring.incrementAndGet() : 0;
            long start = System.currentTimeMillis();
            try {
                Thread.sleep(delay);
            } finally {
                if (name.equals("feedback")) scoring.decrementAndGet();
                active.decrementAndGet();
            }
            synchronized (this) {
                Files.writeString(Path.of("timing.csv"), name + "," + start + "," + pending + "," + delay + "," + feedbackInFlight + "\n",
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            }
            String body = json.writeValueAsString(Map.of("candidates", List.of(Map.of("finishReason", "STOP",
                    "content", Map.of("parts", List.of(Map.of("text", text)))))));
            return (HttpResponse<T>) new Reply(request, body);
        }

        private record Reply(HttpRequest request, String body) implements HttpResponse<String> {
            public int statusCode() { return 200; }
            public Optional<HttpResponse<String>> previousResponse() { return Optional.empty(); }
            public Optional<SSLSession> sslSession() { return Optional.empty(); }
            public HttpHeaders headers() { return HttpHeaders.of(Map.of(), (a,b) -> true); }
            public URI uri() { return request.uri(); }
            public Version version() { return Version.HTTP_1_1; }
        }
        public Optional<CookieHandler> cookieHandler() { return Optional.empty(); }
        public Optional<Duration> connectTimeout() { return Optional.empty(); }
        public Redirect followRedirects() { return Redirect.NEVER; }
        public Optional<ProxySelector> proxy() { return Optional.empty(); }
        public SSLContext sslContext() { throw new UnsupportedOperationException(); }
        public SSLParameters sslParameters() { throw new UnsupportedOperationException(); }
        public Optional<Authenticator> authenticator() { return Optional.empty(); }
        public Version version() { return Version.HTTP_1_1; }
        public Optional<Executor> executor() { return Optional.empty(); }
        public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest req, HttpResponse.BodyHandler<T> handler) {
            throw new UnsupportedOperationException();
        }
        public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest req, HttpResponse.BodyHandler<T> handler,
                HttpResponse.PushPromiseHandler<T> push) { throw new UnsupportedOperationException(); }
    }
}
