package com.example.interview;

import static com.example.interview.DashboardController.*;
import static com.example.interview.DashboardController.Category.*;
import static com.example.interview.InterviewData.Difficulty.*;
import static com.example.interview.InterviewData.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.port=0",
        "server.address=127.0.0.1",
        "spring.datasource.url=jdbc:h2:mem:dashboardtest;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "interview.openai.key=",
        "interview.gemini.key="
})
class DashboardIntegrationTest {
    private static final OffsetDateTime START = OffsetDateTime.parse("2026-01-01T00:00:00Z");
    private record Account(UUID id, String token) {}

    @LocalServerPort
    private int port;
    @Autowired
    private JdbcTemplate db;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private InterviewRepository interviews;
    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void dashboardRequiresLoginAndNeverIncludesAnotherAccountsResults() throws Exception {
        var anonymous = http.send(request("/dashboard").GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(anonymous.statusCode()).isEqualTo(401);
        var owner = register();
        var other = register();
        insert(owner, 1, "TECHNICAL", null, 9);
        assertThat(dashboard(owner).completed()).isEqualTo(1);

        var empty = dashboard(other);
        assertThat(empty.completed()).isZero();
        assertThat(empty.scored()).isZero();
        assertThat(empty.average()).isNull();
        assertThat(empty.trend()).isEmpty();
        assertThat(empty.performance()).hasSize(4).allSatisfy(row -> {
            assertThat(row.completed()).isZero();
            assertThat(row.scored()).isZero();
            assertThat(row.average()).isNull();
        });
        assertThat(empty.difficulties()).hasSize(3).allSatisfy(row -> assertThat(row.average()).isNull());
    }

    @Test
    void countsFeedbackOnceAndOnlyAveragesValidScoresIncludingZero() throws Exception {
        var owner = register();
        insert(owner, 1, "TECHNICAL", null, 7.9);
        insert(owner, 2, "TECHNICAL", null, 8);
        insert(owner, 3, "BEHAVIORAL", null, 3.1);
        insert(owner, 4, "BEHAVIORAL", null, null);
        insert(owner, 5, "BALANCED", null, 0);
        insert(owner, 6, null, "EASY", 10);
        insert(owner, 7, null, "MEDIUM", 5);
        var last = insert(owner, 8, null, "MEDIUM", 6);
        insert(owner, 9, null, "HARD", 11);
        insert(owner, 10, "TECHNICAL", null, -1);
        insert(owner, 11, null, null, "unknown");
        insert(owner, 12, "TECHNICAL", null, "in progress");

        var report = dashboard(owner);
        assertThat(report.completed()).isEqualTo(11);
        assertThat(report.scored()).isEqualTo(7);
        assertThat(report.average()).isEqualTo(5.7);
        assertThat(report.performance()).containsExactly(
                new Performance(TECHNICAL, 3, 2, 8.0),
                new Performance(BEHAVIORAL, 2, 1, 3.1),
                new Performance(BALANCED, 2, 1, 0.0),
                new Performance(SYSTEM_DESIGN, 4, 3, 7.0));
        assertThat(report.difficulties()).containsExactly(
                new DesignPerformance(EASY, 1, 1, 10.0),
                new DesignPerformance(MEDIUM, 2, 2, 5.5),
                new DesignPerformance(HARD, 1, 0, null));
        assertThat(report.trend()).extracting(Point::score).containsExactly(7.9, 8.0, 3.1, 0.0, 10.0, 5.0, 6.0);
        assertThat(report.trend().get(6)).isEqualTo(
                new Point(last, "Design 8", SYSTEM_DESIGN, 6, START.plusDays(8).toInstant()));
    }

    @Test
    void totalsIncludeOlderPagesWhileTrendKeepsTheLatestThirtyScoresInDateOrder() throws Exception {
        var owner = register();
        for (int i = 35; i > 0; i--) insert(owner, i, "TECHNICAL", null, i <= 5 ? 0 : 10);
        insert(owner, 36, "BEHAVIORAL", null, null);

        var report = dashboard(owner);
        assertThat(report.completed()).isEqualTo(36);
        assertThat(report.scored()).isEqualTo(35);
        assertThat(report.average()).isEqualTo(8.6);
        assertThat(report.trend()).hasSize(30);
        assertThat(report.trend().get(0).role()).isEqualTo("Role 6");
        assertThat(report.trend().get(29).role()).isEqualTo("Role 35");
        assertThat(report.trend()).extracting(Point::updatedAt).isSorted();
    }

    @Test
    void sourceFilterAppliesToTotalsBreakdownsAndRecentScores() throws Exception {
        var owner = register();
        insert(owner, 1, "TECHNICAL", null, 0, Mode.DEMO);
        insert(owner, 2, "TECHNICAL", null, 9, Mode.OPENAI);
        insert(owner, 3, null, "HARD", 6, Mode.GEMINI);
        insert(owner, 4, "BALANCED", null, null, Mode.GEMINI);
        insert(owner, 5, "BEHAVIORAL", null, 5, null);

        var all = dashboard(owner);
        assertThat(all.completed()).isEqualTo(5);
        assertThat(all.average()).isEqualTo(5.0);
        var ai = dashboard(owner, "?source=AI");
        assertThat(ai.completed()).isEqualTo(3);
        assertThat(ai.scored()).isEqualTo(2);
        assertThat(ai.average()).isEqualTo(7.5);
        assertThat(ai.performance()).contains(new Performance(TECHNICAL, 1, 1, 9.0));
        assertThat(ai.difficulties()).contains(new DesignPerformance(HARD, 1, 1, 6.0));
        assertThat(ai.trend()).extracting(Point::score).containsExactly(9.0, 6.0);
        var demo = dashboard(owner, "?source=DEMO");
        assertThat(demo.completed()).isEqualTo(1);
        assertThat(demo.average()).isZero();
        assertThat(demo.trend()).extracting(Point::score).containsExactly(0.0);
        var bad = request("/dashboard?source=invalid").header("Authorization", "Bearer " + owner.token()).GET().build();
        assertThat(http.send(bad, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(400);
    }

    @Test
    void dashboardAndHistoryAreIndependentOfTranscriptParsing() throws Exception {
        var owner = register();
        var id = insert(owner, 1, "TECHNICAL", null, 7.5);
        // An unreadable transcript in this disposable database must not affect either summary endpoint.
        db.update("UPDATE interviews SET payload = ? WHERE id = ?", "not a JSON document", id);
        assertThat(dashboard(owner).average()).isEqualTo(7.5);
        var history = request("/interviews").header("Authorization", "Bearer " + owner.token()).GET().build();
        var response = http.send(history, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        var first = json.readTree(response.body()).get(0);
        assertThat(first.path("id").asString()).isEqualTo(id.toString());
        assertThat(first.path("role").asString()).isEqualTo("Role 1");
        assertThat(first.path("evaluation").asString()).isEqualTo("COMPLETED");
        assertThat(first.path("answered").asInt()).isEqualTo(1);
        assertThat(first.path("total").asInt()).isEqualTo(1);
    }

    private Account register() throws Exception {
        var body = Map.of("email", UUID.randomUUID() + "@example.test", "password", UUID.randomUUID().toString());
        var request = request("/auth/register").header("X-Interview-Lab", "1")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(201);
        var data = json.readTree(response.body());
        return new Account(UUID.fromString(data.path("id").asString()), data.path("accessToken").asString());
    }

    private Dashboard dashboard(Account account) throws Exception {
        return dashboard(account, "");
    }

    private Dashboard dashboard(Account account, String query) throws Exception {
        var request = request("/dashboard" + query).header("Authorization", "Bearer " + account.token()).GET().build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).doesNotContain("private résumé", "private job description", "private notes");
        return json.readValue(response.body(), Dashboard.class);
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api" + path))
                .timeout(Duration.ofSeconds(15));
    }

    private UUID insert(Account owner, int day, String focus, String difficulty, Object score) {
        return insert(owner, day, focus, difficulty, score, Mode.DEMO);
    }

    private UUID insert(Account owner, int day, String focus, String difficulty, Object score, Mode mode) {
        var setup = difficulty == null ? new Setup("Role " + day, "private job description", "private résumé",
                focus == null ? null : Focus.valueOf(focus), 1) : null;
        var design = difficulty == null ? null : new DesignScenario(Difficulty.valueOf(difficulty),
                "Design " + day, "private notes");
        var feedback = "in progress".equals(score) ? null : new Feedback("private notes", List.of(), List.of(),
                score instanceof Number n ? n.doubleValue() : null);
        var turn = Turn.start(1, false, "SQL", "Explain indexes").answered("private notes");
        var session = new Session(setup, mode, List.of(new Question("SQL", "Explain indexes", "", "", "")),
                List.of(turn), feedback, design);
        var row = new InterviewRow(owner.id(), session, json);
        row.updatedAt = START.plusDays(day).toInstant();
        if (feedback != null) row.completedAt = row.updatedAt;
        return interviews.saveAndFlush(row).id;
    }
}
