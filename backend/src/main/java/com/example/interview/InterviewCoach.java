package com.example.interview;

import static com.example.interview.InterviewData.*;

import java.util.List;
import org.springframework.stereotype.Service;

@Service
class InterviewCoach {
    private final ProviderRegistry providers;

    InterviewCoach(ProviderRegistry providers) {
        this.providers = providers;
    }

    Mode mode() {
        return providers.preferred().mode();
    }

    List<Question> plan(Setup setup, Mode mode) {
        return providers.forMode(mode).plan(setup);
    }

    DesignScenario designScenario(Difficulty difficulty, Mode mode) {
        return providers.forMode(mode).designScenario(difficulty);
    }

    String followUp(Mode mode, Focus focus, Question question, String answer) {
        return providers.forMode(mode).followUp(focus, question, answer);
    }

    Feedback feedback(Session session, List<Turn> turns) {
        return providers.forMode(session.mode()).feedback(session, turns);
    }

    Feedback scoreCompleted(Session session) {
        Feedback existing = session.feedback();
        var scores = providers.forMode(session.mode()).scores(session);
        if (existing.questions().stream().anyMatch(item -> !scores.containsKey(item.number()))) {
            throw ProviderErrors.unavailable();
        }
        var questions = existing.questions().stream()
                .map(item -> new FeedbackItem(item.number(), item.strength(), item.improvement(), scores.get(item.number())))
                .toList();
        return Feedback.scored(existing.summary(), questions, existing.nextSteps());
    }
}
