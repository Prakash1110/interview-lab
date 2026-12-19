package com.example.interview;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

final class InterviewData {
    private InterviewData() {
    }

    enum Focus { BALANCED, TECHNICAL, BEHAVIORAL }
    enum Difficulty { EASY, MEDIUM, HARD }
    enum Evaluation { QUEUED, PROCESSING, RETRYING, FAILED, COMPLETED }
    enum FollowUpStatus { PROCESSING, FAILED }
    enum Mode { DEMO, OPENAI, GEMINI }

    record Setup(
            @NotBlank @Size(max = 100) String role,
            @NotBlank @Size(min = 30, max = 16_000) String jobDescription,
            @NotBlank @Size(min = 30, max = 16_000) String resume,
            @NotNull Focus focus,
            int questionCount) {
    }

    record DesignSetup(@NotNull Difficulty difficulty) {
    }

    record DesignScenario(Difficulty difficulty, String title, String brief) {
    }

    record Answer(@NotNull UUID turnId, @NotBlank @Size(max = 3000) String text) {
    }

    record FollowUpRetry(@NotNull UUID turnId) {}

    record Question(String skill, String question, String requirement, String resumeEvidence, String rubric) {
    }

    record PlannedQuestion(String skill, String question, String rubric) {
    }

    record Plan(List<PlannedQuestion> questions) {
    }

    record FollowUp(String question) {
        private static final List<String> BEHAVIORAL_TOPICS = List.of("Experience", "Prioritization", "Problem solving",
                "Collaboration", "Communication", "Learning", "Ownership", "Reflection");

        static String fallback(Focus focus, Question question) {
            boolean behavioral = focus == Focus.BEHAVIORAL
                    || (focus == Focus.BALANCED && BEHAVIORAL_TOPICS.contains(question.skill()));
            return behavioral
                    ? "For your example about " + question.skill() + ", what changed because of your actions?"
                    : "What edge case would you test first when applying that approach to " + question.skill() + "?";
        }
    }

    record Turn(UUID id, int number, boolean followUp, String skill, String question, String answer) {
        static Turn start(int number, boolean followUp, String skill, String question) {
            return new Turn(UUID.randomUUID(), number, followUp, skill, question, null);
        }

        Turn answered(String text) {
            return new Turn(id, number, followUp, skill, question, text);
        }
    }

    record QuestionScore(int number, Integer score) {
    }

    record ScoreReport(List<QuestionScore> questions) {
    }

    record FeedbackItem(int number, String strength, String improvement, Integer score) {
    }

    record Feedback(String summary, List<FeedbackItem> questions, List<String> nextSteps, Double overallScore) {
        static Feedback scored(String summary, List<FeedbackItem> questions, List<String> nextSteps) {
            double average = questions.stream().mapToInt(FeedbackItem::score).average().orElseThrow();
            return new Feedback(summary, questions, nextSteps, Math.round(average * 10) / 10.0);
        }
    }

    record Session(Setup setup, Mode mode, List<Question> plan, List<Turn> turns, Feedback feedback,
            DesignScenario design) {
        boolean isFinal(Turn turn) {
            return turn.number() == plan.size() && (design != null || turn.followUp());
        }

        boolean awaitingFollowUp() {
            if (design != null || feedback != null || turns.isEmpty()) return false;
            var last = turns.get(turns.size() - 1);
            return !last.followUp() && last.answer() != null;
        }

        boolean scored() {
            return feedback != null && feedback.overallScore() != null;
        }

        String title() {
            return design == null ? setup.role() : design.title();
        }

        Session withProgress(List<Turn> turns, Feedback feedback) {
            return new Session(setup, mode, plan, turns, feedback, design);
        }
    }

    record Details(UUID id, String role, Mode mode, int questionCount, List<Turn> turns, Feedback feedback,
            DesignScenario design, Evaluation evaluation, FollowUpStatus followUpStatus) {
        static Details of(UUID id, Session session, Evaluation state) {
            return of(id, session, state, null);
        }

        static Details of(UUID id, Session session, Evaluation state, FollowUpStatus followUp) {
            return new Details(id, session.title(), session.mode(), session.plan().size(), session.turns(),
                    session.feedback(), session.design(), session.scored() ? Evaluation.COMPLETED : state, followUp);
        }

        boolean pending() {
            return followUpStatus == FollowUpStatus.PROCESSING || evaluation == Evaluation.QUEUED
                    || evaluation == Evaluation.PROCESSING || evaluation == Evaluation.RETRYING;
        }
    }

    record History(UUID id, String role, Mode mode, int answered, int total, boolean completed, Instant updatedAt,
            Difficulty designDifficulty, Evaluation evaluation) {
    }
}
