package com.example.interview;

import static com.example.interview.ProviderErrors.unavailable;

import com.example.interview.InterviewData.Mode;
import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
final class OpenAiAdapter implements ModelAdapter {
    private final String key;
    private final String model;

    OpenAiAdapter(@Value("${interview.openai.key}") String key, @Value("${interview.openai.model}") String model) {
        this.key = key.strip();
        this.model = model.strip();
    }

    @Override
    public Mode mode() {
        return Mode.OPENAI;
    }

    @Override
    public String displayName() {
        return "OpenAI";
    }

    @Override
    public boolean configured() {
        return !key.isBlank();
    }

    @Override
    public String cacheScope() {
        return "openai:" + model;
    }

    @Override
    public HttpRequest request(ModelRequest task, ObjectMapper json) {
        if (!configured()) {
            throw new ProviderConfigurationException("Set OPENAI_API_KEY to continue this interview.");
        }
        var body = Map.of("model", model, "store", false, "max_output_tokens", 3800,
                "instructions", task.instructions(), "input", json.writeValueAsString(task.context()),
                "text", Map.of("format", Map.of("type", "json_schema", "name", task.name(), "strict", true,
                        "schema", task.schema())));
        return ModelAdapter.post(URI.create("https://api.openai.com/v1/responses"),
                json.writeValueAsString(body), Duration.ofSeconds(45))
                .header("Authorization", "Bearer " + key).build();
    }

    @Override
    public String text(JsonNode result) {
        if (!"completed".equals(result.path("status").asString(""))) throw unavailable();
        for (JsonNode output : result.path("output")) {
            if (!"message".equals(output.path("type").asString(""))) continue;
            for (JsonNode content : output.path("content")) {
                if ("output_text".equals(content.path("type").asString(""))) return content.path("text").asString("");
            }
        }
        throw unavailable();
    }
}
