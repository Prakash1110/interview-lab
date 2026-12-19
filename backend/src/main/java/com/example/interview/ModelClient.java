package com.example.interview;

import static com.example.interview.ProviderErrors.unavailable;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

final class ModelClient {
    private static final Logger LOG = LoggerFactory.getLogger(ModelClient.class);
    private final HttpClient http;
    private final AiProviderGuard guard;
    private final ObjectMapper json;

    ModelClient(HttpClient http, AiProviderGuard guard, ObjectMapper json) {
        this.http = http;
        this.guard = guard;
        this.json = json;
    }

    <T> T generate(ModelAdapter adapter, ModelRequest task, Class<T> type) {
        // Validate configuration before reserving a circuit breaker call.
        var request = adapter.request(task, json);
        return guard.execute(adapter.mode(), task.background(), () -> exchange(adapter, task.name(), request, type));
    }

    private <T> T exchange(ModelAdapter adapter, String name, HttpRequest request, Class<T> type) {
        var mode = adapter.mode();
        try {
            var response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                LOG.warn("{} returned HTTP {} for {}", mode, response.statusCode(), name);
                throw ProviderErrors.fromHttp(adapter.displayName(), response.statusCode(),
                        response.headers().firstValue("Retry-After").orElse(""));
            }
            JsonNode result = json.readTree(response.body());
            String output = adapter.text(result);
            T parsed = json.readValue(output, type);
            if (parsed == null) throw unavailable();
            return parsed;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (HttpTimeoutException exception) {
            LOG.warn("{} timed out after {} seconds for {}", mode, request.timeout().orElseThrow().toSeconds(), name);
            throw new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT,
                    adapter.displayName() + " took too long to respond. Try again.");
        } catch (IOException | tools.jackson.core.JacksonException exception) {
            LOG.warn("{} failed for {} ({})", mode, name, exception.getClass().getSimpleName());
            throw unavailable();
        }
    }
}
