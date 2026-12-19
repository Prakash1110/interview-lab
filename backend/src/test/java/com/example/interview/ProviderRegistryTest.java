package com.example.interview;

import static com.example.interview.InterviewData.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.net.http.HttpClient;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

class ProviderRegistryTest {
    private final HttpClient http = mock(HttpClient.class);
    private final ModelClient client = new ModelClient(http, AiProviderGuardTest.limited(60, 8, 10), new ObjectMapper());
    private final Question first = new Question("SQL", "Which index?", "", "", "Justify the index.");
    private final Question second = new Question("Java", "How would you test it?", "", "", "Describe a test.");
    private final Session saved = new Session(new Setup("Engineer", "Job", "Résumé", Focus.TECHNICAL, 2),
            Mode.OPENAI, List.of(first, second), List.of(
                    Turn.start(1, false, first.skill(), first.question()).answered("A unique index."),
                    Turn.start(2, false, second.skill(), second.question()).answered("Insert duplicates.")), null, null);

    @Test
    void newInterviewsUseKeyPriorityRegardlessOfRegistrationOrder() {
        assertThat(coach("gemini", openAi("openai")).mode()).isEqualTo(Mode.GEMINI);
        assertThat(coach("  ", openAi("openai")).mode()).isEqualTo(Mode.OPENAI);
        assertThat(coach("", openAi("  ")).mode()).isEqualTo(Mode.DEMO);
        verifyNoInteractions(http);
    }

    @Test
    void duplicateStrategiesFailAtStartup() {
        assertThatThrownBy(() -> new ProviderRegistry(List.of(new DemoProvider(), new DemoProvider())))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("DEMO");
    }

    @Test
    void evenInactiveProvidersMustBeRegisteredForSavedInterviews() {
        var gemini = new AiInterviewProvider(new GeminiAdapter("key", "model"), client);
        assertThatThrownBy(() -> new ProviderRegistry(List.of(gemini, new DemoProvider())))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("OPENAI");
    }

    @Test
    void followUpAndFeedbackUseSavedProviderWhenGeminiBecomesPreferred() {
        var original = mock(InterviewProvider.class);
        when(original.mode()).thenReturn(Mode.OPENAI);
        var coach = coach("gemini", original);
        var feedback = new Feedback("Review", List.of(), List.of(), null);
        when(original.followUp(Focus.TECHNICAL, first, "A unique index.")).thenReturn("Which columns?");
        when(original.feedback(saved, saved.turns())).thenReturn(feedback);

        assertThat(coach.mode()).isEqualTo(Mode.GEMINI);
        assertThat(coach.followUp(saved.mode(), Focus.TECHNICAL, first, "A unique index.")).isEqualTo("Which columns?");
        assertThat(coach.feedback(saved, saved.turns())).isSameAs(feedback);
        verifyNoInteractions(http);
    }

    @Test
    void missingOriginalKeyFailsWithoutSendingSavedAnswersToAnotherProvider() {
        var coach = coach("gemini", openAi(""));
        assertThatThrownBy(() -> coach.feedback(saved, saved.turns()))
                .isInstanceOf(ProviderConfigurationException.class).hasMessageContaining("OPENAI_API_KEY");
        verifyNoInteractions(http);
    }

    @Test
    void retryAfterIncompleteScoresMergesByQuestionNumberWithoutReplacingLegacyFeedback() {
        var legacy = new Feedback("Summary", List.of(new FeedbackItem(2, "Test", "Add a case", null),
                new FeedbackItem(1, "Index", "Discuss cost", null)), List.of("Practice"), null);
        var completed = saved.withProgress(saved.turns(), legacy);
        var original = mock(InterviewProvider.class);
        when(original.mode()).thenReturn(Mode.OPENAI);
        when(original.scores(completed)).thenReturn(Map.of(1, 8)).thenReturn(Map.of(1, 8, 2, 7));
        var coach = coach("gemini", original);

        assertThatThrownBy(() -> coach.scoreCompleted(completed)).isInstanceOf(ResponseStatusException.class);
        assertThat(completed.feedback()).isEqualTo(legacy);
        assertThat(coach.scoreCompleted(completed)).isEqualTo(new Feedback("Summary", List.of(
                new FeedbackItem(2, "Test", "Add a case", 7), new FeedbackItem(1, "Index", "Discuss cost", 8)),
                List.of("Practice"), 7.5));
        verifyNoInteractions(http);
    }

    private InterviewProvider openAi(String key) {
        return new AiInterviewProvider(new OpenAiAdapter(key, "model"), client);
    }

    private InterviewCoach coach(String geminiKey, InterviewProvider openAi) {
        var gemini = new AiInterviewProvider(new GeminiAdapter(geminiKey, "model"), client);
        return new InterviewCoach(new ProviderRegistry(List.of(new DemoProvider(), openAi, gemini)));
    }
}
