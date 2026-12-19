package com.example.interview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.example.interview.InterviewData.Mode;
import com.example.interview.MatchAnalysis.Draft;
import jakarta.validation.Validation;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class MatchAnalysisTest {
    private final ModelClient client = mock(ModelClient.class);
    private final DemoProvider demo = new DemoProvider();
    private final ObjectMapper json = new ObjectMapper();
    private final Draft draft = new Draft("Backend developer",
            "Built JavaScript services with SpringBoot, REST API endpoints and Postgres.",
            "Build Java services using Spring Boot, PostgreSQL, REST APIs and SQL.");

    @Test
    void inputsAreTrimmedBeforeValidation() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            var clean = new Draft("  Backend developer  ", " " + draft.resume(), draft.jobDescription() + "\n");
            assertThat(clean).isEqualTo(draft);
            assertThat(validator.validate(clean)).isEmpty();
            var invalid = new Draft("  ", "  " + "a".repeat(29), "a".repeat(16_001));
            assertThat(validator.validate(invalid)).hasSize(3);
            assertThat(validator.validate(new Draft("x".repeat(101), draft.resume(), draft.jobDescription()))).hasSize(1);
        }
    }

    @Test
    void demoUsesDistinctWholeTermsAndRecognizesCommonAliases() {
        var report = demo.match(draft);
        assertThat(report.demo()).isTrue();
        assertThat(report.score()).isEqualTo(60);
        assertThat(report.strengths()).containsExactlyInAnyOrder("Spring Boot", "REST APIs", "PostgreSQL");
        assertThat(report.gaps()).containsExactlyInAnyOrder("Java", "SQL");
        assertThat(report.suggestions()).isNotEmpty();
    }

    @Test
    void demoWorksOutsideTheSkillDictionaryAndHandlesNoKeywords() {
        var form = new Draft("Baker", "Baked sourdough every day for four years.",
                "Sourdough, sourdough, pastries and croissants");
        assertThat(demo.match(form).score()).isEqualTo(33);
        var empty = demo.match(new Draft("Baker", form.resume(), ".".repeat(30)));
        assertThat(empty.score()).isZero();
        assertThat(empty.suggestions()).isNotEmpty();
    }

    @Test
    void acceptsStructuredAiFeedbackIncludingZeroAndFullCoverage() {
        for (Mode mode : List.of(Mode.OPENAI, Mode.GEMINI)) {
            int score = mode == Mode.OPENAI ? 100 : 0;
            var result = json.readTree("""
                    {"score":%d,"summary":" Review the evidence. ","strengths":%s,"gaps":%s,
                    "suggestions":["Describe a concrete project."]}
                    """.formatted(score, score == 100 ? "[\"Spring Boot\"]" : "[]", score == 0 ? "[\"Java\"]" : "[]"));
            var report = responding(mode, result).match(draft);
            assertThat(report.demo()).isFalse();
            assertThat(report.score()).isEqualTo(score);
            assertThat(report.summary()).isEqualTo("Review the evidence.");
        }
    }

    @Test
    void rejectsInvalidProviderResponsesBeforeTheyCanBeCached() {
        String valid = """
                {"score":80,"summary":"Clear strengths.","strengths":["Spring Boot"],"gaps":["Java"],
                "suggestions":["Show how you used Java."]}
                """;
        for (String invalid : List.of("{}", valid.replace("80", "-1"), valid.replace("80", "101"),
                valid.replace("80", "60.9"), valid.replace("80", "\"90\""), valid.replace("80", "null"),
                valid.replace("Clear strengths.", " "), valid.replace("Clear strengths.", "a".repeat(401)),
                valid.replace("[\"Java\"]", "[null]"), valid.replace("[\"Spring Boot\"]", "\"fake\""),
                valid.replace("[\"Show how you used Java.\"]", "[]"))) {
            var provider = responding(Mode.GEMINI, json.readTree(invalid));
            var failure = assertThrows(ResponseStatusException.class, () -> provider.match(draft));
            assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
        }
    }

    @Test
    void cacheHitsUseOwnerAndPreferredModelWithoutCallingTheProvider() {
        var owner = UUID.randomUUID();
        var access = new AiAccess(json, 1);
        var cached = new MatchAnalysis.Report(75, "Saved match", List.of("Java"), List.of(), List.of("Test"), false);
        var openAi = new AiInterviewProvider(new OpenAiAdapter("key", "openai-v1"), client);
        var gemini = new AiInterviewProvider(new GeminiAdapter("key", "gemini-v2"), client);
        var analysis = new MatchAnalysis(new ProviderRegistry(List.of(demo, openAi, gemini)), access);
        access.cachedMatch(owner, "gemini:gemini-v2", draft, () -> cached);

        assertThat(analysis.analyze(owner, draft)).isSameAs(cached);
        assertThat(openAi.cacheScope()).isEqualTo("openai:openai-v1");
        assertThat(demo.cacheScope()).isEqualTo("demo");
        verifyNoInteractions(client);
    }

    private InterviewProvider responding(Mode mode, JsonNode result) {
        ModelAdapter adapter = mode == Mode.GEMINI ? new GeminiAdapter("key", "gemini") : new OpenAiAdapter("key", "openai");
        when(client.generate(eq(adapter), argThat(task -> task.name().equals("resume_match")
                && task.context().equals(draft) && !task.background()), eq(JsonNode.class))).thenReturn(result);
        return new AiInterviewProvider(adapter, client);
    }
}
