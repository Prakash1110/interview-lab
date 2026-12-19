package com.example.interview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class ModelAdapterTest {
    private static final String GEMINI_RESULT = """
            {"candidates":[{"finishReason":"STOP","content":{"parts":[
              {"thought":true,"text":"ignore this"},{"text":"{\\"score\\":"},{"text":"8}"}]}}]}
            """;
    private static final String OPENAI_RESULT = """
            {"status":"completed","output":[{"type":"reasoning"},{"type":"message",
             "content":[{"type":"output_text","text":"{\\"score\\":8}"}]}]}
            """;
    private final HttpClient http = mock(HttpClient.class);
    private final ObjectMapper json = new ObjectMapper();
    private final ModelClient client = new ModelClient(http, AiProviderGuardTest.limited(60, 8, 10), json);
    private final ModelAdapter gemini = new GeminiAdapter("sample-key", "gemini-test");
    private final ModelAdapter openAi = new OpenAiAdapter("sample-key", "openai-test");

    private ModelRequest task(boolean background) {
        return new ModelRequest(background ? "interview_scores" : "resume_match",
                Map.of("type", "object"), "Assess the evidence.", Map.of("answer", "Test answer"), background);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void geminiSendsJsonSchemaAndJoinsOnlyVisibleParts(boolean background) throws Exception {
        respond(200, GEMINI_RESULT);
        var task = task(background);
        var result = client.generate(gemini, task, JsonNode.class);
        assertThat(result.path("score").intValue()).isEqualTo(8);

        var post = capturedPost(background ? 90 : 45);
        assertThat(post.uri().toString()).isEqualTo(
                "https://generativelanguage.googleapis.com/v1beta/models/gemini-test:generateContent");
        assertThat(post.headers().firstValue("x-goog-api-key")).contains("sample-key");
        assertThat(post.headers().firstValue("Authorization")).isEmpty();
        var body = body(post);
        assertThat(body.at("/systemInstruction/parts/0/text").asString()).contains("Assess the evidence.");
        assertThat(body.at("/contents/0/parts/0/text").asString()).isEqualTo("{\"answer\":\"Test answer\"}");
        assertThat(body.at("/generationConfig/responseMimeType").asString()).isEqualTo("application/json");
        assertThat(body.at("/generationConfig/responseJsonSchema/type").asString()).isEqualTo("object");
        assertThat(body.at("/generationConfig/maxOutputTokens").intValue()).isEqualTo(8192);
    }

    @Test
    void openAiRequestsStrictNonStoredOutputAndReadsTheMessage() throws Exception {
        respond(200, OPENAI_RESULT);
        var result = client.generate(openAi, task(true), JsonNode.class);
        assertThat(result.path("score").intValue()).isEqualTo(8);

        var post = capturedPost(45);
        assertThat(post.uri().toString()).isEqualTo("https://api.openai.com/v1/responses");
        assertThat(post.headers().firstValue("Authorization")).contains("Bearer sample-key");
        assertThat(post.headers().firstValue("x-goog-api-key")).isEmpty();
        var body = body(post);
        assertThat(body.path("model").asString()).isEqualTo("openai-test");
        assertThat(body.path("store").asBoolean(true)).isFalse();
        assertThat(body.path("max_output_tokens").intValue()).isEqualTo(3800);
        assertThat(body.path("instructions").asString()).contains("Assess the evidence.");
        assertThat(body.path("input").asString()).isEqualTo("{\"answer\":\"Test answer\"}");
        assertThat(body.at("/text/format/type").asString()).isEqualTo("json_schema");
        assertThat(body.at("/text/format/name").asString()).isEqualTo("interview_scores");
        assertThat(body.at("/text/format/strict").asBoolean(false)).isTrue();
        assertThat(body.at("/text/format/schema/type").asString()).isEqualTo("object");
    }

    @Test
    void invalidConfigurationNeverSendsTheTranscript() {
        for (ModelAdapter adapter : List.of(new GeminiAdapter(" ", "gemini-test"),
                new OpenAiAdapter("", "openai-test"), new GeminiAdapter("sample-key", "bad/model"))) {
            assertThrows(ProviderConfigurationException.class, () -> client.generate(adapter, task(false), JsonNode.class));
        }
        verifyNoInteractions(http);
    }

    @Test
    void incompleteEnvelopesAreRejectedEvenWithValidJsonInside() throws Exception {
        respond(200, GEMINI_RESULT.replace("STOP", "MAX_TOKENS"));
        var partial = assertThrows(ResponseStatusException.class, () -> client.generate(gemini, task(true), JsonNode.class));
        assertThat(partial.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
        respond(200, OPENAI_RESULT.replace("completed", "incomplete"));
        var unfinished = assertThrows(ResponseStatusException.class, () -> client.generate(openAi, task(true), JsonNode.class));
        assertThat(unfinished.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
    }

    @ParameterizedTest
    @ValueSource(ints = {403, 429})
    void rejectedInteractiveRequestsAreNotReplayedOrExposed(int status) throws Exception {
        respond(status, "private response");
        var error = assertThrows(ResponseStatusException.class, () -> client.generate(openAi, task(false), JsonNode.class));
        if (status == 429) assertThat(error.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        else assertThat(error).isInstanceOf(ProviderConfigurationException.class);
        assertThat(error.getMessage()).doesNotContain("private response", "sample-key", "Test answer");
        verify(http).send(any(), any());
    }

    private void respond(int status, String content) throws Exception {
        respond(status, content, Map.of());
    }

    @Test
    void retryAfterAppliesToBothWorkloadsWithoutResendingTheRequest() throws Exception {
        respond(503, "private", Map.of("Retry-After", List.of("120")));
        var upstream = assertThrows(ProviderBusyException.class,
                () -> client.generate(gemini, task(false), JsonNode.class));
        assertThat(upstream.contacted()).isTrue();
        assertThat(upstream.retrySeconds()).isEqualTo(120);
        var local = assertThrows(ProviderBusyException.class,
                () -> client.generate(gemini, task(true), JsonNode.class));
        assertThat(local.contacted()).isFalse();
        assertThat(local.retrySeconds()).isBetween(110, 120);
        verify(http).send(any(), any());
    }

    @Test
    void quotaHandlesHttpDateAndMalformedHeaders() {
        var time = java.time.ZonedDateTime.now(java.time.ZoneOffset.UTC).plusSeconds(180);
        var date = time.format(java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME);
        var busy = (ProviderBusyException) ProviderErrors.fromHttp("Gemini", 429, date);
        assertThat(busy.retrySeconds()).isBetween(175, 181);
        assertThat(ProviderErrors.fromHttp("Gemini", 429, "invalid").getHeaders()
                .getFirst("Retry-After")).isEqualTo("20");
    }

    @SuppressWarnings("unchecked")
    private void respond(int status, String content, Map<String, List<String>> headers) throws Exception {
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(status);
        when(response.headers()).thenReturn(java.net.http.HttpHeaders.of(headers, (k, v) -> true));
        when(response.body()).thenReturn(content);
        when(http.<String>send(any(), any())).thenReturn(response);
    }

    private HttpRequest capturedPost(int seconds) throws Exception {
        var request = ArgumentCaptor.forClass(HttpRequest.class);
        verify(http).send(request.capture(), any());
        var post = request.getValue();
        assertThat(post.method()).isEqualTo("POST");
        assertThat(post.headers().firstValue("Content-Type")).contains("application/json");
        assertThat(post.timeout()).contains(Duration.ofSeconds(seconds));
        return post;
    }

    private JsonNode body(HttpRequest post) throws Exception {
        var text = HttpResponse.BodySubscribers.ofString(StandardCharsets.UTF_8);
        post.bodyPublisher().orElseThrow().subscribe(new Flow.Subscriber<>() {
            public void onSubscribe(Flow.Subscription subscription) { text.onSubscribe(subscription); }
            public void onNext(ByteBuffer buffer) { text.onNext(List.of(buffer)); }
            public void onError(Throwable error) { text.onError(error); }
            public void onComplete() { text.onComplete(); }
        });
        String raw = text.getBody().toCompletableFuture().get(2, TimeUnit.SECONDS);
        assertThat(raw).doesNotContain("sample-key");
        return json.readTree(raw);
    }
}
