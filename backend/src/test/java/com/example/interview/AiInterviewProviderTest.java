package com.example.interview;

import static com.example.interview.InterviewData.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

class AiInterviewProviderTest {
    private final ModelClient client = mock(ModelClient.class);
    private final ModelAdapter adapter = new GeminiAdapter("test", "model");
    private final InterviewProvider provider = new AiInterviewProvider(adapter, client);
    private final Setup setup = new Setup("Backend", "Job text", "Résumé text", Focus.TECHNICAL, 2);
    private final Question question = new Question("Java", "What did you build?", "", "", "Explain choices.");
    private final Turn main = Turn.start(1, false, "Java", question.question()).answered("A REST API.");
    private final Turn followUp = Turn.start(1, true, "Java", "How did you test it?").answered("With JUnit.");
    private final Session session = new Session(setup, Mode.GEMINI, List.of(question), List.of(main, followUp), null, null);

    @Test
    void rejectsDuplicateMainQuestionsAndKeepsTheLocalFollowUpForBlankText() {
        var prompt = new PlannedQuestion("Java", "How?", "Explain.");
        when(client.generate(eq(adapter), any(), eq(Plan.class))).thenReturn(new Plan(List.of(prompt, prompt)));
        assertThatThrownBy(() -> provider.plan(setup)).isInstanceOf(ResponseStatusException.class);

        when(client.generate(eq(adapter), any(), eq(FollowUp.class))).thenReturn(new FollowUp("   "));
        assertThat(provider.followUp(Focus.TECHNICAL, question, main.answer())).contains("edge case", "Java");
        var request = requestFor(FollowUp.class);
        assertThat(request.background()).isFalse();
        assertThat(request.context().toString()).contains(main.answer()).doesNotContain(setup.resume());
    }

    @Test
    void scoresBothTurnsAsOneAnswerAndRecomputesTheAverage() {
        when(client.generate(eq(adapter), any(), eq(Feedback.class))).thenReturn(
                new Feedback("Review", List.of(item(1, 8)), List.of("Practice"), 99.0));

        var feedback = provider.feedback(session, session.turns());
        assertThat(feedback.overallScore()).isEqualTo(8.0);
        var task = requestFor(Feedback.class);
        assertThat(task.name()).isEqualTo("interview_feedback");
        assertThat(task.background()).isTrue();
        var context = new ObjectMapper().valueToTree(task.context());
        assertThat(context.size()).isOne();
        assertThat(context.at("/0/turns/0/answer").asString()).isEqualTo(main.answer());
        assertThat(context.at("/0/turns/1/answer").asString()).isEqualTo(followUp.answer());
        assertThat(task.toString()).doesNotContain(main.answer(), followUp.answer());
    }

    @Test
    void systemDesignUsesOnlySubmittedStagesAndKeepsTheOriginalNumbers() {
        var design = new DesignScenario(Difficulty.MEDIUM, "Reservations", "Prevent overselling.");
        var turns = List.of(main, Turn.start(2, false, "API", "Define endpoints."),
                Turn.start(3, false, "Data", "Define keys.").answered("Hold ID."));
        var practice = new Session(null, Mode.GEMINI, List.of(question, question, question), turns, null, design);
        when(client.generate(eq(adapter), any(), eq(Feedback.class))).thenReturn(
                new Feedback("Review", List.of(item(3, 9), item(1, 6)), List.of("Practice"), null));

        var feedback = provider.feedback(practice, turns);
        assertThat(feedback.overallScore()).isEqualTo(7.5);
        assertThat(feedback.questions()).extracting(FeedbackItem::number).containsExactly(1, 3);
        var context = new ObjectMapper().valueToTree(requestFor(Feedback.class).context());
        assertThat(context.at("/scenario/title").asString()).isEqualTo(design.title());
        assertThat(context.path("stages").size()).isEqualTo(2);
        assertThat(context.at("/stages/1/number").intValue()).isEqualTo(3);
    }

    @Test
    void invalidScoresOrWrongQuestionNumbersCannotReplaceFeedback() {
        when(client.generate(eq(adapter), any(), eq(Feedback.class))).thenReturn(
                new Feedback("Review", List.of(item(2, 7)), List.of("Practice"), null));
        assertThatThrownBy(() -> provider.feedback(session, session.turns())).isInstanceOf(ResponseStatusException.class);

        when(client.generate(eq(adapter), any(), eq(ScoreReport.class)))
                .thenReturn(new ScoreReport(List.of(new QuestionScore(1, 11))));
        assertThatThrownBy(() -> provider.scores(session)).isInstanceOf(ResponseStatusException.class);
        var task = requestFor(ScoreReport.class);
        assertThat(task.name()).isEqualTo("interview_scores");
        assertThat(task.background()).isTrue();
    }

    private ModelRequest requestFor(Class<?> type) {
        var captured = ArgumentCaptor.forClass(ModelRequest.class);
        verify(client).generate(eq(adapter), captured.capture(), eq(type));
        return captured.getValue();
    }

    private static FeedbackItem item(int number, int score) {
        return new FeedbackItem(number, "Strength", "Improvement", score);
    }
}
