package com.example.interview;

import static com.example.interview.InterviewData.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.port=0",
        "server.address=127.0.0.1",
        "spring.datasource.url=jdbc:h2:mem:scheduledscoring;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "interview.openai.key=",
        "interview.gemini.key=",
        "interview.evaluation.poll-ms=100",
        "interview.evaluation.enabled=true"
})
class ScheduledScoringIntegrationTest {
    private static final Duration WAIT = Duration.ofSeconds(15);

    @LocalServerPort
    private int port;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate db;

    @Autowired
    private InterviewRepository interviews;
    @Autowired
    private EvaluationJobs jobs;

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void finalAnswerSchedulesScoringAndRepeatedSubmissionsPreserveFeedback() throws Exception {
        var user = request("/auth/register", null, Map.of(
                "email", UUID.randomUUID() + "@example.test", "password", UUID.randomUUID().toString()), 201);
        String token = user.path("accessToken").asString();
        var interview = request("/interviews", token, Map.of(
                "role", "Backend Engineer", "focus", "TECHNICAL", "questionCount", 3,
                "resume", "Built transactional REST APIs with Spring Boot and PostgreSQL.",
                "jobDescription", "Design and test reliable Java services using Spring Boot and SQL."), 201);
        assertThat(interview.path("mode").asString()).isEqualTo("DEMO");
        UUID id = UUID.fromString(interview.path("id").asString());
        String path = "/interviews/" + id;
        for (int i = 0; i < 6; i++) {
            var turns = interview.path("turns");
            assertThat(turns.size()).isEqualTo(i + 1);
            var current = turns.path(i);
            assertThat(current.path("number").asInt()).isEqualTo(i / 2 + 1);
            assertThat(current.path("followUp").asBoolean()).isEqualTo(i % 2 == 1);
            interview = request(path + "/answers", token, Map.of(
                    "turnId", current.path("id").asString(),
                    "text", "I implemented a conditional update and tested it with 10 concurrent requests. Step " + i),
                    i == 5 ? 202 : 200);
        }
        assertThat(interview.path("feedback").isNull()).isTrue();
        assertThat(interview.path("evaluation").asString()).isIn("QUEUED", "PROCESSING", "RETRYING");

        await().atMost(WAIT).untilAsserted(() ->
                assertThat(request(path + "/evaluation", token, null, 200).path("evaluation").asString())
                        .isEqualTo("COMPLETED"));
        var feedback = request(path, token, null, 200).path("feedback");
        assertThat(feedback.path("questions").size()).isEqualTo(3);
        assertThat(feedback.path("overallScore").isNumber()).isTrue();
        assertThat(feedback.path("overallScore").asDouble()).isBetween(0.0, 10.0);
        long version = version(id);

        var last = interview.path("turns").path(5);
        var replay = request(path + "/answers", token, Map.of("turnId", last.path("id").asString(),
                "text", last.path("answer").asString()), 200);
        assertThat(replay.path("feedback")).isEqualTo(feedback);
        assertThat(jobs.due()).isEmpty();
        assertThat(version(id)).isEqualTo(version);
        assertThat(request(path, token, null, 200).path("feedback")).isEqualTo(feedback);
    }

    @Test
    void missingProviderKeyFailsOnceAndKeepsTheAnswer() {
        var owner = UUID.randomUUID();
        db.update("INSERT INTO app_users (id, email, password_hash) VALUES (?, ?, ?)",
                owner, owner + "@example.test", "unused");
        var setup = new Setup("Java", "Design and build Spring Boot APIs.", "Tested SQL and Java applications.",
                Focus.TECHNICAL, 1);
        var last = Turn.start(1, true, "SQL", "What did you test?");
        var session = new Session(setup, Mode.GEMINI, List.of(new Question("SQL", "How?", "Locks", "Tests", "Explain")),
                List.of(Turn.start(1, false, "SQL", "How?").answered("I used row locking."), last), null, null);
        var id = interviews.saveAndFlush(new InterviewRow(owner, session, json)).id;
        var answer = new Answer(last.id(), "I tested two concurrent updates.");
        jobs.submit(owner, id, answer);
        await().atMost(WAIT).untilAsserted(() ->
                assertThat(jobs.status(owner, id).evaluation()).isEqualTo(Evaluation.FAILED));
        assertThat(db.queryForObject("SELECT attempts FROM evaluation_jobs WHERE interview_id = ?",
                Integer.class, id)).isOne();
        var saved = json.readValue(interviews.findById(id).orElseThrow().payload, Session.class);
        assertThat(saved.turns().get(1).answer()).isEqualTo(answer.text());
        assertThat(saved.feedback()).isNull();
    }

    private long version(UUID id) {
        return db.queryForObject("SELECT version FROM interviews WHERE id = ?", Long.class, id);
    }

    private JsonNode request(String path, String token, Map<String, ?> body, int expected) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api" + path))
                .timeout(Duration.ofSeconds(15)).header("X-Interview-Lab", "1");
        if (token != null) request.header("Authorization", "Bearer " + token);
        if (body != null) request.header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        var response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("HTTP status for %s", path).isEqualTo(expected);
        return json.readTree(response.body());
    }
}
