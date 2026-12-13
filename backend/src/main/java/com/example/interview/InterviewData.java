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

    record Question(String skill, String question, String requirement, String resumeEvidence, String rubric) {
    }

    record PlannedQuestion(String skill, String question, String rubric) {
    }

    record Plan(List<PlannedQuestion> questions) {
    }

    record FollowUp(String question) {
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
    }

    record Session(Setup setup, Mode mode, List<Question> plan, List<Turn> turns, Feedback feedback,
            DesignScenario design) {
        String title() {
            return design == null ? setup.role() : design.title();
        }

        Session withProgress(List<Turn> turns, Feedback feedback) {
            return new Session(setup, mode, plan, turns, feedback, design);
        }
    }

    record Details(UUID id, String role, Mode mode, int questionCount, List<Turn> turns, Feedback feedback,
            DesignScenario design) {
    }

    record History(UUID id, String role, Mode mode, int answered, int total, boolean completed, Instant updatedAt,
            Difficulty designDifficulty) {
    }
}
