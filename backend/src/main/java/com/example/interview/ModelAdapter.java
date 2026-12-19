package com.example.interview;

import com.example.interview.InterviewData.Mode;
import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

interface ModelAdapter {
    Mode mode();

    String displayName();

    boolean configured();

    String cacheScope();

    HttpRequest request(ModelRequest task, ObjectMapper json);

    String text(JsonNode result);

    static HttpRequest.Builder post(URI uri, String body, Duration timeout) {
        return HttpRequest.newBuilder(uri).header("Content-Type", "application/json")
                .timeout(timeout).POST(HttpRequest.BodyPublishers.ofString(body));
    }
}
