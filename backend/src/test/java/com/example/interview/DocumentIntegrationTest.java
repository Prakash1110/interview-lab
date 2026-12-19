package com.example.interview;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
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
        "spring.datasource.url=jdbc:h2:mem:documenttest;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "interview.openai.key=",
        "interview.gemini.key="
})
class DocumentIntegrationTest {
    private static final String DOCS = "/api/documents";
    private static final String RESUME = "Built and tested inventory services in Java and Spring Boot.";
    private static final String JOB = "Design APIs, improve database queries, and review code.";
    private final HttpClient http = HttpClient.newHttpClient();

    @LocalServerPort
    private int port;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate database;

    @Test
    void saveListEditReadAndDeleteBothDocumentKinds() throws Exception {
        String user = register("library@example.test");
        var resume = request("POST", DOCS, user, draft("RESUME", "  Java résumé  ", "  " + RESUME + "\n"), 201);
        String resumeId = resume.path("id").asString();
        String path = DOCS + "/" + resumeId;
        assertThat(resume.path("name").asString()).isEqualTo("Java résumé");
        assertThat(resume.path("content").asString()).isEqualTo(RESUME);
        assertThat(resume.path("kind").asString()).isEqualTo("RESUME");
        assertThat(Instant.parse(resume.path("updatedAt").asString())).isAfter(Instant.EPOCH);
        assertThat(request("GET", path, user, null, 200)).isEqualTo(resume);

        database.update("UPDATE saved_documents SET updated_at = ? WHERE id = ?",
                OffsetDateTime.parse("2020-01-01T00:00:00Z"), UUID.fromString(resumeId));
        var job = request("POST", DOCS, user, draft("JOB_DESCRIPTION", "API engineer", JOB), 201);
        var list = request("GET", DOCS, user, null, 200);
        assertThat(list.size()).isEqualTo(2);
        assertThat(list.path(0).path("id").asString()).isEqualTo(job.path("id").asString());
        assertThat(list.path(0).path("kind").asString()).isEqualTo("JOB_DESCRIPTION");
        assertThat(list.path(1).path("id").asString()).isEqualTo(resumeId);
        for (var item : list.values()) {
            assertThat(item.has("content")).isFalse();
            assertThat(item.has("accountId")).isFalse();
        }

        var edited = request("PUT", path, user, draft("RESUME", "Revised", RESUME + "\n" + JOB), 200);
        assertThat(edited.path("id").asString()).isEqualTo(resumeId);
        assertThat(edited.path("name").asString()).isEqualTo("Revised");
        assertThat(edited.path("content").asString()).isEqualTo(RESUME + "\n" + JOB);
        request("PUT", path, user, draft("JOB_DESCRIPTION", "Wrong type", JOB), 400);
        assertThat(request("GET", path, user, null, 200)).isEqualTo(edited);
        request("DELETE", path, user, null, 204);
        request("GET", path, user, null, 404);
        assertThat(request("GET", DOCS, user, null, 200).size()).isEqualTo(1);
    }

    @Test
    void everyOperationIsPrivateAndAnotherAccountCannotAccessTheDocument() throws Exception {
        String owner = register("library-owner@example.test");
        String other = register("library-other@example.test");
        var body = draft("RESUME", "Private résumé", RESUME);
        var saved = request("POST", DOCS, owner, body, 201);
        String path = DOCS + "/" + saved.path("id").asString();

        request("GET", DOCS, null, null, 401);
        request("POST", DOCS, null, body, 401);
        assertThat(request("GET", DOCS, other, null, 200).size()).isZero();
        for (String method : List.of("GET", "PUT", "DELETE")) {
            var input = method.equals("PUT") ? draft("RESUME", "Edited", JOB) : null;
            request(method, path, null, input, 401);
            request(method, path, other, input, 404);
        }
        assertThat(request("GET", path, owner, null, 200)).isEqualTo(saved);
    }

    @Test
    void rejectsInvalidNamesKindsAndContentAfterTrimming() throws Exception {
        String user = register("library-validation@example.test");
        for (var invalid : List.of(
                draft("OTHER", "Title", RESUME),
                draft("RESUME", "   ", RESUME),
                draft("RESUME", "a".repeat(101), RESUME),
                draft("JOB_DESCRIPTION", "Title", "   " + "a".repeat(29)),
                draft("RESUME", "Title", "a".repeat(16_001)),
                Map.of("name", "Title", "content", RESUME))) {
            request("POST", DOCS, user, invalid, 400);
        }
        assertThat(request("GET", DOCS, user, null, 200).size()).isZero();
        var saved = request("POST", DOCS, user, draft("RESUME", "a".repeat(100), "b".repeat(16_000)), 201);
        String path = DOCS + "/" + saved.path("id").asString();
        request("PUT", path, user, draft("RESUME", "Revised", "too short"), 400);
        assertThat(request("GET", path, user, null, 200)).isEqualTo(saved);
    }

    private static Map<String, String> draft(String kind, String name, String content) {
        return Map.of("kind", kind, "name", name, "content", content);
    }

    private String register(String email) throws Exception {
        var credentials = Map.of("email", email, "password", "Document-test-password!42");
        return request("POST", "/api/auth/register", null, credentials, 201).path("accessToken").asString();
    }

    private JsonNode request(String method, String path, String token, Map<String, String> body,
            int expected) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(15))
                .header("X-Interview-Lab", "1");
        if (token != null) builder.header("Authorization", "Bearer " + token);
        if (body != null) builder.header("Content-Type", "application/json");
        var data = body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body));
        var reply = http.send(builder.method(method, data).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(reply.statusCode()).as("%s %s", method, path).isEqualTo(expected);
        return reply.body().isEmpty() ? null : json.readTree(reply.body());
    }
}
