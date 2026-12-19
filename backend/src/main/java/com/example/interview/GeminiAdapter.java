package com.example.interview;

import static com.example.interview.ProviderErrors.unavailable;

import com.example.interview.InterviewData.Mode;
import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
final class GeminiAdapter implements ModelAdapter {
    private final String key;
    private final String model;

    GeminiAdapter(@Value("${interview.gemini.key}") String key, @Value("${interview.gemini.model}") String model) {
        this.key = key.strip();
        this.model = model.strip();
    }

    @Override
    public Mode mode() {
        return Mode.GEMINI;
    }

    @Override
    public String displayName() {
        return "Gemini";
    }

    @Override
    public boolean configured() {
        return !key.isBlank();
    }

    @Override
    public String cacheScope() {
        return "gemini:" + model;
    }

    @Override
    public HttpRequest request(ModelRequest task, ObjectMapper json) {
        if (!configured()) {
            throw new ProviderConfigurationException("Set GEMINI_API_KEY to continue this interview.");
        }
        if (!model.matches("[A-Za-z0-9._-]+")) {
            throw new ProviderConfigurationException("Set GEMINI_MODEL to a Gemini model ID.");
        }
        String input = json.writeValueAsString(task.context());
        var body = Map.of(
                "systemInstruction", Map.of("parts", List.of(Map.of("text", task.instructions()))),
                "contents", List.of(Map.of("role", "user", "parts", List.of(Map.of("text", input)))),
                "generationConfig", Map.of("responseMimeType", "application/json", "responseJsonSchema", task.schema(),
                        "maxOutputTokens", 8192));
        var uri = URI.create("https://generativelanguage.googleapis.com/v1beta/models/" + model + ":generateContent");
        var timeout = Duration.ofSeconds(task.background() ? 90 : 45);
        return ModelAdapter.post(uri, json.writeValueAsString(body), timeout).header("x-goog-api-key", key).build();
    }

    @Override
    public String text(JsonNode result) {
        var candidate = result.path("candidates").path(0);
        if (!"STOP".equals(candidate.path("finishReason").asString(""))) throw unavailable();
        var text = new StringBuilder();
        for (JsonNode part : candidate.path("content").path("parts")) {
            if (!part.path("thought").asBoolean(false) && part.path("text").isString()) {
                text.append(part.path("text").asString());
            }
        }
        if (text.isEmpty()) throw unavailable();
        return text.toString();
    }
}
