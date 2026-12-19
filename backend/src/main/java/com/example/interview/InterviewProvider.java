package com.example.interview;

import static com.example.interview.InterviewData.*;

import java.util.List;
import java.util.Map;

/** One strategy per persisted interview mode. */
interface InterviewProvider {
    Mode mode();

    boolean configured();

    String cacheScope();

    List<Question> plan(Setup setup);

    DesignScenario designScenario(Difficulty difficulty);

    String followUp(Focus focus, Question question, String answer);

    Feedback feedback(Session session, List<Turn> turns);

    Map<Integer, Integer> scores(Session session);

    MatchAnalysis.Report match(MatchAnalysis.Draft draft);
}
