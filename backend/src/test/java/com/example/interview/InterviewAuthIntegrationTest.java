package com.example.interview;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.port=0",
        "server.address=127.0.0.1",
        "spring.datasource.url=jdbc:h2:mem:authtest;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "interview.ai.requests-per-minute=5",
        "interview.openai.key=",
        "interview.gemini.key="
})
class InterviewAuthIntegrationTest {
    private static final String AUTH = "/api/auth/";
    private static final String INTERVIEWS = "/api/interviews";
    private static final String LEGACY = AUTH + "legacy";
    private static final String PASSWORD = "Integration-test-password!42";

    @LocalServerPort
    private int port;
    @Autowired
    private JdbcTemplate database;
    @Autowired
    private ObjectMapper json;

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    @Autowired
    private JwtDecoder jwtDecoder;
    @Autowired
    private JwtEncoder jwtEncoder;

    @Test
    void matchIsValidatedCachedAndRateLimitedPerAccount() throws Exception {
        var owner = register("match-owner@example.test");
        var other = register("match-reader@example.test");
        var path = "/api/match";
        var documents = Map.of("role", "Java developer",
                "resume", "Built Java services and REST APIs for a retail application.",
                "jobDescription", "Build Java services with PostgreSQL and REST APIs.");
        assertThat(send("POST", path, owner, null, Map.of("role", "Missing documents")).statusCode()).isEqualTo(400);
        var first = send("POST", path, owner, null, documents);
        assertThat(first.statusCode()).isEqualTo(200);
        assertThat(read(first).path("demo").asBoolean()).isTrue();
        assertThat(read(first).path("score").asInt()).isEqualTo(67);
        assertThat(read(first).path("gaps").path(0).asString()).isEqualTo("PostgreSQL");
        var changed = new java.util.HashMap<>(documents);
        for (int i = 0; i < 4; i++) {
            changed.put("role", "Software engineer " + i);
            assertThat(send("POST", path, owner, null, changed).statusCode()).isEqualTo(200);
        }
        changed.put("role", "Another role");
        assertThrottled(send("POST", path, owner, null, changed));
        assertThat(read(send("POST", path, owner, null, documents))).isEqualTo(read(first));
        assertThat(send("POST", path, other, null, changed).statusCode()).isEqualTo(200);
        assertThat(list(owner, null)).isEmpty();
    }

    @Test
    void expiredAccessTokenIsRejectedEvenWhenTheSessionCanStillRefresh() throws Exception {
        var owner = register("expiry@example.test");
        var jwt = jwtDecoder.decode(owner.token());
        assertThat(Duration.between(jwt.getIssuedAt(), jwt.getExpiresAt())).isEqualTo(Duration.ofMinutes(15));

        Instant expired = Instant.now().minusSeconds(30);
        var claims = JwtClaimsSet.builder().claims(values -> values.putAll(jwt.getClaims()))
                .issuedAt(expired.minusSeconds(900)).expiresAt(expired).build();
        var header = JwsHeader.with(MacAlgorithm.HS256).build();
        String expiredToken = jwtEncoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
        var expiredAuth = new Auth(owner.id(), expiredToken, owner.cookie());

        assertThat(send("GET", INTERVIEWS, expiredAuth, null, null).statusCode()).isEqualTo(401);
        assertThat(send("GET", INTERVIEWS, owner, null, null).statusCode()).isEqualTo(200);
        var refreshed = send("POST", AUTH + "refresh", owner.cookieOnly(), null, null);
        assertThat(refreshed.statusCode()).isEqualTo(200);
        assertThat(read(refreshed).path("id").asString()).isEqualTo(owner.id().toString());
    }

    @Test
    void displayNameIsScopedToTheSignedInAccountAndSurvivesRefreshAndLogin() throws Exception {
        String email = "named@example.test";
        var created = send("POST", AUTH + "register", null, null,
                Map.of("name", "  Alex Chen  ", "email", email, "password", PASSWORD));
        assertThat(created.statusCode()).isEqualTo(201);
        assertThat(read(created).path("name").asString()).isEqualTo("Alex Chen");
        var owner = readAuth(created, email);
        assertThat(jwtDecoder.decode(owner.token()).getClaims()).doesNotContainKeys("name", "email");
        var other = register("unnamed@example.test");
        var path = AUTH + "profile";
        assertThat(send("PUT", path, owner.cookieOnly(), null, Map.of("name", "Denied")).statusCode()).isEqualTo(401);

        var updated = send("PUT", path, owner, null, Map.of("name", "  Zoë Pérez  ",
                "id", other.id().toString(), "email", "hijack@example.test"));
        assertThat(updated.statusCode()).isEqualTo(200);
        assertThat(read(updated).path("id").asString()).isEqualTo(owner.id().toString());
        assertThat(read(updated).path("email").asString()).isEqualTo(email);
        assertThat(read(updated).path("name").asString()).isEqualTo("Zoë Pérez");
        assertThat(read(updated).has("accessToken")).isFalse();
        assertThat(send("GET", INTERVIEWS, owner, null, null).statusCode()).isEqualTo(200);

        var renewed = send("POST", AUTH + "refresh", owner.cookieOnly(), null, null);
        assertThat(renewed.statusCode()).isEqualTo(200);
        assertThat(read(renewed).path("name").asString()).isEqualTo("Zoë Pérez");
        var login = send("POST", AUTH + "login", null, null, credentials(email));
        assertThat(login.statusCode()).isEqualTo(200);
        assertThat(read(login).path("name").asString()).isEqualTo("Zoë Pérez");
        var legacy = send("POST", AUTH + "refresh", other.cookieOnly(), null, null);
        assertThat(legacy.statusCode()).isEqualTo(200);
        assertThat(read(legacy).path("name").isNull()).isTrue();
        assertThat(read(legacy).path("email").asString()).isEqualTo("unnamed@example.test");
        // Accounts with no name can choose one, including one already used by someone else.
        assertThat(send("PUT", path, other, null, Map.of("name", "Zoë Pérez")).statusCode()).isEqualTo(200);
    }

    @Test
    void displayNameValidationMatchesRegistrationAndProfileEdits() throws Exception {
        var owner = register("edit-profile@example.test");
        var path = AUTH + "profile";
        String name = "A".repeat(80);
        assertThat(send("PUT", path, owner, null, Map.of("name", name)).statusCode()).isEqualTo(200);
        assertThat(send("PUT", path, owner, null, Map.of()).statusCode()).isEqualTo(400);
        for (String invalid : List.of("", "   ", "\u00a0", "A\nB", "Test\t", name + "B")) {
            var result = send("POST", AUTH + "register", null, null,
                    Map.of("email", "bad-name@example.test", "password", PASSWORD, "name", invalid));
            assertThat(result.statusCode()).isEqualTo(400);
            assertThat(send("PUT", path, owner, null, Map.of("name", invalid)).statusCode()).isEqualTo(400);
        }
        assertThat(database.queryForObject("SELECT display_name FROM app_users WHERE id = ?",
                String.class, owner.id())).isEqualTo(name);
    }

    @Test
    void everyPrivateRouteRequiresAuthentication() throws Exception {
        String interview = INTERVIEWS + "/" + UUID.randomUUID();
        for (String path : List.of(INTERVIEWS, interview, interview + "/materials", interview + "/evaluation", LEGACY, "/api/documents", "/api/dashboard")) {
            assertThat(send("GET", path, null, null, null).statusCode()).as("GET %s", path).isEqualTo(401);
        }
        for (String path : List.of(INTERVIEWS, "/api/system-design", "/api/resumes/extract", "/api/match",
                interview + "/answers", interview + "/follow-up", interview + "/score", LEGACY)) {
            assertThat(send("POST", path, null, null, null).statusCode()).as("POST %s", path).isEqualTo(401);
        }
        assertThat(send("DELETE", interview, null, null, null).statusCode()).isEqualTo(401);
    }

    @Test
    void failedLoginOffersRegistrationWithoutDisclosingWhetherAnEmailExists() throws Exception {
        String email = "first-visit@example.test";
        var missing = send("POST", AUTH + "login", null, null, credentials(email));
        register(email);
        var wrongPassword = send("POST", AUTH + "login", null, null,
                Map.of("email", email, "password", "not-the-password"));

        for (var result : List.of(missing, wrongPassword)) {
            assertThat(result.statusCode()).isEqualTo(401);
            assertThat(result.headers().allValues("Set-Cookie")).isEmpty();
            assertThat(read(result).has("accessToken")).isFalse();
        }
        assertThat(read(missing).path("detail").asString())
                .isEqualTo(read(wrongPassword).path("detail").asString())
                .contains("Create an account", "Check your email and password");
    }

    @Test
    void refreshAndLogoutWorkWithServerSideSessionsAndBcrypt() throws Exception {
        var status = send("GET", "/api/status", null, null, null);
        assertThat(status.statusCode()).isEqualTo(200);
        assertThat(read(status).path("mode").asString()).isEqualTo("DEMO");
        assertThat(send("GET", INTERVIEWS, null, null, null).statusCode()).isEqualTo(401);

        String email = "login@example.test";
        var unmarkedRegister = request(AUTH + "register")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(credentials(email))))
                .build();
        assertThat(http.send(unmarkedRegister, HttpResponse.BodyHandlers.ofString()).statusCode())
                .isBetween(400, 499);

        var registered = register(email);
        var passwordHash = database.queryForObject(
                "SELECT password_hash FROM app_users WHERE id = ?", String.class, registered.id());
        assertThat(new BCryptPasswordEncoder().matches(PASSWORD, passwordHash)).isTrue();

        assertThat(send("POST", AUTH + "register", null, null, credentials("LOGIN@example.test")).statusCode())
                .isEqualTo(409);
        var loginResponse = send("POST", AUTH + "login", null, null, credentials(email));
        assertThat(loginResponse.statusCode()).isEqualTo(200);
        var loggedIn = readAuth(loginResponse, email);
        assertThat(loggedIn.id()).isEqualTo(registered.id());

        var refreshedResponse = send("POST", AUTH + "refresh", loggedIn.cookieOnly(), null, null);
        assertThat(refreshedResponse.statusCode()).isEqualTo(200);
        var refreshed = readAuth(refreshedResponse, email);
        assertThat(refreshed.cookie()).isNotEqualTo(loggedIn.cookie());
        assertThat(send("POST", AUTH + "refresh", loggedIn.cookieOnly(), null, null).statusCode()).isEqualTo(401);
        assertThat(read(refreshedResponse).path("id").asString()).isEqualTo(registered.id().toString());
        assertThat(send("GET", INTERVIEWS, refreshed, null, null).statusCode()).isEqualTo(200);

        var loggedOut = send("POST", AUTH + "logout", refreshed, null, null);
        assertThat(loggedOut.statusCode()).isEqualTo(204);
        assertThat(send("GET", INTERVIEWS, refreshed, null, null).statusCode()).isEqualTo(401);
        assertThat(send("POST", AUTH + "refresh", refreshed.cookieOnly(), null, null).statusCode())
                .isIn(401, 403);
    }

    @Test
    void concurrentRefreshHasOneWinnerAndKeepsTheOriginalSessionDeadline() throws Exception {
        String email = "rotate@example.test";
        var owner = register(email);
        var expires = "SELECT expires_at FROM auth_sessions WHERE account_id = ?";
        var before = database.queryForObject(expires, java.time.OffsetDateTime.class, owner.id());
        var attempt = request(AUTH + "refresh").header("X-Interview-Lab", "1")
                .header("Cookie", owner.cookie()).POST(HttpRequest.BodyPublishers.noBody()).build();
        var first = http.sendAsync(attempt, HttpResponse.BodyHandlers.ofString());
        var second = http.sendAsync(attempt, HttpResponse.BodyHandlers.ofString());
        CompletableFuture.allOf(first, second).get(15, TimeUnit.SECONDS);
        assertThat(List.of(first.join().statusCode(), second.join().statusCode()))
                .containsExactlyInAnyOrder(200, 401);
        var accepted = first.join().statusCode() == 200 ? first.join() : second.join();
        var refused = first.join().statusCode() == 401 ? first.join() : second.join();
        assertThat(refused.headers().allValues("Set-Cookie")).isEmpty();
        var current = readAuth(accepted, email);
        assertThat(current.cookie()).isNotEqualTo(owner.cookie());
        assertThat(send("POST", AUTH + "refresh", current.cookieOnly(), null, null).statusCode()).isEqualTo(200);
        assertThat(database.queryForObject(expires, java.time.OffsetDateTime.class, owner.id())).isEqualTo(before);
    }

    @Test
    void loginAndRegistrationHaveIndependentLimitsForNormalizedEmails() throws Exception {
        String email = "throttle@example.test";
        for (int i = 0; i < 5; ++i) {
            var result = send("POST", AUTH + "login", null, null, credentials(email));
            assertThat(result.statusCode()).isEqualTo(401);
        }
        assertThrottled(send("POST", AUTH + "login", null, null, credentials("  THROTTLE@example.test ")));
        var owner = register(email);
        for (int i = 0; i < 2; ++i) {
            assertThat(send("POST", AUTH + "register", null, null, credentials(email)).statusCode()).isEqualTo(409);
        }
        assertThrottled(send("POST", AUTH + "register", null, null, credentials(email)));
        assertThat(send("GET", INTERVIEWS, owner, null, null).statusCode()).isEqualTo(200);
        assertThat(send("POST", AUTH + "logout", owner, null, null).statusCode()).isEqualTo(204);
    }

    private void assertThrottled(HttpResponse<String> response) {
        assertThat(response.statusCode()).isEqualTo(429);
        assertThat(response.headers().firstValue("Retry-After").map(Integer::parseInt).orElse(0)).isBetween(1, 60);
        assertThat(read(response).path("detail").asString()).contains("Try again in");
        assertThat(response.headers().allValues("Set-Cookie")).isEmpty();
    }

    @Test
    void newInterviewsBelongToTheSignedInAccountAndExpiredSessionsCannotAccessThem() throws Exception {
        var owner = register("design@example.test");
        var other = register("guest@example.test");
        var create = send("POST", "/api/system-design", owner, null, Map.of("difficulty", "MEDIUM"));
        assertThat(create.statusCode()).isEqualTo(201);
        var path = INTERVIEWS + "/" + read(create).path("id").asString();
        assertThat(list(owner, null)).hasSize(1);
        assertThat(list(other, null)).isEmpty();
        assertUnavailable(send("GET", path, other, null, null));
        assertThat(send("GET", path + "/materials", owner, null, null).statusCode()).isEqualTo(404);
        assertThat(send("POST", "/api/resumes/extract", null, null, null).statusCode()).isEqualTo(401);

        database.update("UPDATE auth_sessions SET expires_at = CURRENT_TIMESTAMP WHERE account_id = ?", owner.id());
        assertThat(send("GET", path, owner, null, null).statusCode()).isEqualTo(401);
        assertThat(send("POST", AUTH + "refresh", owner.cookieOnly(), null, null).statusCode()).isEqualTo(401);
    }

    @Test
    void legacyClaimPreservesInterviewAndIsolatesItFromOtherAccounts() throws Exception {
        var owner = register("owner@example.test");
        var other = register("other@example.test");
        UUID workspace = UUID.randomUUID();
        UUID interview = UUID.randomUUID();
        UUID turn = UUID.randomUUID();
        String payload = legacyPayload(turn);
        database.update("""
                INSERT INTO interviews (id, workspace, updated_at, version, payload, account_id,
                    title, interview_type, provider, status, question_count, answered_count)
                VALUES (?, ?, CURRENT_TIMESTAMP, 0, ?, NULL,
                    'Backend Engineer', 'TECHNICAL', 'DEMO', 'IN_PROGRESS', 3, 0)
                """, interview, workspace, payload);

        assertThat(send("GET", LEGACY, null, workspace, null).statusCode()).isEqualTo(401);
        assertThat(send("GET", LEGACY, owner, null, null).statusCode()).isBetween(400, 499);
        assertThat(count(send("GET", LEGACY, owner, UUID.randomUUID(), null))).isZero();
        assertThat(count(send("GET", LEGACY, owner, workspace, null))).isEqualTo(1);
        assertThat(count(send("GET", LEGACY, owner, workspace, null))).isEqualTo(1);

        String interviewPath = INTERVIEWS + "/" + interview;
        assertUnavailable(send("GET", interviewPath, owner, workspace, null));
        assertThat(count(send("POST", LEGACY, owner, workspace, null))).isEqualTo(1);
        assertThat(count(send("GET", LEGACY, owner, workspace, null))).isZero();
        assertThat(count(send("POST", LEGACY, owner, workspace, null))).isZero();
        assertThat(count(send("POST", LEGACY, other, workspace, null))).isZero();
        assertThat(database.queryForObject("SELECT account_id FROM interviews WHERE id = ?",
                UUID.class, interview)).isEqualTo(owner.id());
        assertThat(database.queryForObject("SELECT payload FROM interviews WHERE id = ?",
                String.class, interview)).isEqualTo(payload);
        assertThat(database.queryForObject("SELECT workspace FROM interviews WHERE id = ?",
                UUID.class, interview)).isNull();

        var materials = send("GET", interviewPath + "/materials", owner, null, null);
        assertThat(materials.statusCode()).isEqualTo(200);
        assertThat(read(materials).path("role").asString()).isEqualTo("Backend Engineer");
        assertThat(read(materials).path("resume").asString()).contains("Built backend APIs");
        assertThat(read(materials).path("jobDescription").asString()).contains("Spring Boot");
        assertUnavailable(send("GET", interviewPath + "/materials", other, null, null));
        assertUnavailable(send("GET", interviewPath + "/evaluation", other, null, null));
        var details = send("GET", interviewPath, owner, null, null);
        assertThat(details.statusCode()).isEqualTo(200);
        assertThat(read(details).path("id").asString()).isEqualTo(interview.toString());
        assertThat(read(details).path("turns").path(0).path("id").asString()).isEqualTo(turn.toString());
        assertThat(list(owner, null)).hasSize(1);
        assertThat(list(other, workspace)).isEmpty();
        assertUnavailable(send("GET", interviewPath, other, workspace, null));
        Map<String, String> answer = Map.of(
                "turnId", turn.toString(), "text", "I added database indexing and measured query latency.");
        assertUnavailable(send("POST", interviewPath + "/answers", other, workspace, answer));
        var retry = Map.of("turnId", turn.toString());
        assertUnavailable(send("POST", interviewPath + "/follow-up", other, workspace, retry));
        assertThat(send("POST", interviewPath + "/follow-up", owner, null, Map.of()).statusCode()).isEqualTo(400);
        assertThat(send("POST", interviewPath + "/follow-up", owner, null, retry).statusCode()).isEqualTo(409);
        assertUnavailable(send("DELETE", interviewPath, other, workspace, null));
        assertUnavailable(send("POST", interviewPath + "/score", other, workspace, null));

        var saved = send("POST", interviewPath + "/answers", owner, null, answer);
        assertThat(saved.statusCode()).isEqualTo(200);
        assertThat(read(saved).path("turns").size()).isEqualTo(2);
        var repeated = send("POST", interviewPath + "/answers", owner, null, answer);
        assertThat(repeated.statusCode()).isEqualTo(200);
        assertThat(read(repeated).path("turns")).isEqualTo(read(saved).path("turns"));
        var delivered = send("POST", interviewPath + "/follow-up", owner, null, retry);
        assertThat(delivered.statusCode()).isEqualTo(200);
        assertThat(read(delivered).path("turns")).isEqualTo(read(saved).path("turns"));
        var history = list(owner, null).iterator().next();
        assertThat(history.path("answered").asInt()).isEqualTo(1);
        assertThat(history.path("total").asInt()).isEqualTo(3);
        assertThat(history.path("role").asString()).isEqualTo("Backend Engineer");
    }

    private Auth register(String email) throws Exception {
        var response = send("POST", AUTH + "register", null, null, credentials(email));
        assertThat(response.statusCode()).isIn(200, 201);
        return readAuth(response, email);
    }

    private Auth readAuth(HttpResponse<String> response, String email) {
        var body = read(response);
        assertThat(body.path("email").asString()).isEqualTo(email);
        assertThat(body.path("expiresIn").asInt()).isPositive();
        String token = body.path("accessToken").asString("");
        assertThat(token.isBlank()).isFalse();
        String cookie = response.headers().allValues("Set-Cookie").stream()
                .filter(value -> value.matches("(?si).*;\\s*HttpOnly(?:;.*|\\s*)"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Expected an HttpOnly refresh cookie"));
        return new Auth(UUID.fromString(body.path("id").asString()), token, cookie.split(";", 2)[0]);
    }

    private static Map<String, String> credentials(String email) {
        return Map.of("email", email, "password", PASSWORD);
    }

    private int count(HttpResponse<String> response) {
        assertThat(response.statusCode()).isEqualTo(200);
        return read(response).path("count").asInt(-1);
    }

    private Collection<JsonNode> list(Auth auth, UUID workspace) throws Exception {
        var response = send("GET", INTERVIEWS, auth, workspace, null);
        assertThat(response.statusCode()).isEqualTo(200);
        var body = read(response);
        assertThat(body.isArray()).isTrue();
        return body.values();
    }

    private static void assertUnavailable(HttpResponse<String> response) {
        assertThat(response.statusCode()).isIn(403, 404);
    }

    private JsonNode read(HttpResponse<String> response) {
        return json.readTree(response.body());
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(15));
    }

    private HttpResponse<String> send(String method, String path, Auth auth, UUID workspace, Map<?, ?> body)
            throws Exception {
        var request = request(path).header("X-Interview-Lab", "1");
        if (auth != null && auth.token() != null) {
            request.header("Authorization", "Bearer " + auth.token());
        }
        if (auth != null && path.startsWith(AUTH)) {
            request.header("Cookie", auth.cookie());
        }
        if (workspace != null) {
            request.header("X-Workspace-Key", workspace.toString());
        }
        var publisher = HttpRequest.BodyPublishers.noBody();
        if (body != null) {
            request.header("Content-Type", "application/json");
            publisher = HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body));
        }
        return http.send(request.method(method, publisher).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String legacyPayload(UUID turn) {
        return """
                {
                  "setup": {
                    "role": "Backend Engineer",
                    "jobDescription": "Maintain a Spring Boot service and improve database query performance.",
                    "resume": "Built backend APIs and investigated database query performance.",
                    "focus": "TECHNICAL",
                    "questionCount": 3
                  },
                  "mode": "DEMO",
                  "plan": [
                    {"skill":"SQL","question":"How would you speed up a query?","requirement":"","resumeEvidence":"","rubric":"Explain the trade-off."},
                    {"skill":"Java","question":"How would you debug an API?","requirement":"","resumeEvidence":"","rubric":"Identify useful evidence."},
                    {"skill":"Spring Boot","question":"How would you test the service?","requirement":"","resumeEvidence":"","rubric":"Describe your test boundaries."}
                  ],
                  "turns": [
                    {"id":"%s","number":1,"followUp":false,"skill":"SQL","question":"How would you speed up a query?","answer":null}
                  ],
                  "feedback": null
                }
                """.formatted(turn);
    }

    private record Auth(UUID id, String token, String cookie) {
        Auth cookieOnly() {
            return new Auth(id, null, cookie);
        }
    }
}
