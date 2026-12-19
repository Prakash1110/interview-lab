package com.example.interview;

import static com.example.interview.InterviewData.*;

import com.example.interview.MatchAnalysis.Draft;
import com.example.interview.MatchAnalysis.Report;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

@Component
final class DemoProvider implements InterviewProvider {
    private static final List<String> TECHNICAL_SKILLS = List.of("Spring Boot", "PostgreSQL", "React", "Java", "Python",
            "JavaScript", "TypeScript", "SQL", "Docker", "AWS", "REST APIs", "testing", "data analysis");
    // Compare whole terms so JavaScript does not count as Java and PostgreSQL does not count as SQL.
    private static final Pattern TERM = Pattern.compile(
            "spring boot\\b|rest apis?\\b|ci/cd\\b|[\\p{L}][\\p{L}\\p{N}]*(?:\\.\\p{L}+)?(?:\\+\\+|#)?");
    private static final List<String> SKILLS = List.of("Java", "Spring Boot", "Hibernate", "JPA", "REST APIs",
            "PostgreSQL", "SQL", "MySQL", "Oracle", "MongoDB", "Redis", "Kafka", "Microservices", "Concurrency",
            "JUnit", "Mockito", "Git", "CI/CD", "Docker", "Kubernetes", "AWS", "Azure", "GCP", "Python", "C++",
            "C#", "JavaScript", "TypeScript", "React", "Angular", "Node.js", "HTML", "CSS", "Excel", "Tableau",
            "Analytics", "Forecasting", "Accounting", "Budgeting", "Sales", "Marketing", "Research", "Figma",
            "Recruiting", "Negotiation", "Communication", "Leadership");

    @Override
    public Mode mode() {
        return Mode.DEMO;
    }

    @Override
    public boolean configured() {
        return true;
    }

    @Override
    public String cacheScope() {
        return "demo";
    }

    @Override
    public List<Question> plan(Setup setup) {
        var technical = new ArrayList<Question>();
        for (String skill : TECHNICAL_SKILLS) {
            if (!contains(setup.jobDescription(), skill)) continue;
            boolean hasExperience = contains(setup.resume(), skill);
            String question = hasExperience
                    ? "Your résumé mentions " + skill + ". What did you implement with it, and how did you test that it worked?"
                    : "This role calls for " + skill + ". How would you design and test a solution that uses it?";
            technical.add(new Question(skill, question, skill, hasExperience ? skill : "",
                    "Explain the implementation, a technical trade-off, and how to verify the result."));
        }
        technical.addAll(List.of(
                prompt("Design", "Pick a technical requirement in the job description. How would you design the first working implementation?"),
                prompt("Debugging", "How would you investigate a production failure that you cannot reproduce locally?"),
                prompt("Testing", "How would you design a test for an intermittent regression?"),
                prompt("Data", "How would you handle invalid input at the boundary of a system?"),
                prompt("Reliability", "How would you make a retryable operation safe to run twice?"),
                prompt("Performance", "How would you identify and verify the biggest bottleneck in a slow workflow?"),
                prompt("Integration", "How would you monitor and handle failures in a dependency outside your control?")));
        var behavioral = List.of(
                prompt("Experience", "Which project on your résumé best prepares you for the "
                        + setup.role() + " role, and what did you personally deliver?"),
                prompt("Prioritization", "Tell me about a time you faced competing deadlines. How did you decide what to prioritize?"),
                prompt("Problem solving", "Describe an unexpected obstacle in a project on your résumé and how you resolved it."),
                prompt("Collaboration", "Tell me about a disagreement over an approach. How did you reach a decision?"),
                prompt("Communication", "Tell me about a time you had to explain a difficult trade-off to someone outside your team."),
                prompt("Learning", "Tell me about a time you had to learn a new skill to complete a project. How did you approach it?"),
                prompt("Ownership", "Tell me about a time you received critical feedback. What changed in your work afterward?"));
        var questions = new ArrayList<Question>();
        for (int i = 0; i < setup.questionCount(); i++) {
            questions.add(switch (setup.focus()) {
                case TECHNICAL -> technical.get(i);
                case BEHAVIORAL -> behavioral.get(i);
                case BALANCED -> (i % 2 == 0 ? technical : behavioral).get(i / 2);
            });
        }
        return List.copyOf(questions);
    }

    @Override
    public DesignScenario designScenario(Difficulty difficulty) {
        return switch (difficulty) {
            case EASY -> new DesignScenario(difficulty, "Team Room Booking", """
                    Design a room-booking service for 1,000 employees at one campus. Employees can find an available
                    room, reserve it, and cancel reservations. Thirty rooms receive about 300 bookings per day.
                    Prevent overlapping confirmations, even when two employees try to book the same period.
                    Search should usually respond within 500 ms.
                    """.strip());
            case MEDIUM -> new DesignScenario(difficulty, "Parcel Tracking Updates", """
                    Design a tracking service for 500,000 parcels per day. Several carriers submit events that can
                    be duplicated or arrive out of order. Customers can view the latest status and opt into
                    notifications. New events should appear within five seconds, and tracking history is retained
                    for 90 days. The tracking API targets 99.9% availability.
                    """.strip());
            case HARD -> new DesignScenario(difficulty, "Global Inventory Reservations", """
                    Design inventory reservations for a marketplace operating in four regions. Shoppers reserve
                    items during checkout and either confirm the purchase or let the hold expire after ten minutes.
                    Handle up to 60,000 reservation attempts per second during drops. Do not oversell, even during
                    a region failure. Inventory reads should finish within 150 ms in the shopper's home region.
                    Explain what customers can still do when a region is unreachable.
                    """.strip());
        };
    }

    @Override
    public String followUp(Focus focus, Question question, String answer) {
        return FollowUp.fallback(focus, question);
    }

    @Override
    public Feedback feedback(Session session, List<Turn> turns) {
        if (session.design() != null) {
            var items = turns.stream().filter(turn -> !turn.followUp() && turn.answer() != null)
                    .map(SystemDesignPractice::demoAssessment).toList();
            return Feedback.scored("Review your design for " + session.design().title() + " stage by stage.",
                    items, List.of("Connect architecture decisions to the capacity estimates and service targets.",
                            "Practice explaining a failure scenario and how your system recovers."));
        }
        List<FeedbackItem> items = turns.stream().filter(turn -> !turn.followUp())
                .map(turn -> new FeedbackItem(turn.number(),
                        "You addressed " + turn.skill() + " with: “" + excerpt(turn.answer(), 100) + "”",
                        "Add a concrete example, the trade-off you considered, and how you measured the result.",
                        demoScore(turns, turn.number())))
                .toList();
        return Feedback.scored("You completed the practice interview. Use these prompts to review your answers.",
                items, List.of("Prepare one measurable outcome for a relevant project.",
                        "Practice explaining one decision and the alternative you considered."));
    }

    @Override
    public Map<Integer, Integer> scores(Session session) {
        var scores = new HashMap<Integer, Integer>();
        if (session.design() != null) {
            session.turns().stream().filter(turn -> !turn.followUp() && turn.answer() != null)
                    .map(SystemDesignPractice::demoAssessment)
                    .forEach(item -> scores.put(item.number(), item.score()));
        } else {
            for (int number = 1; number <= session.plan().size(); number++) {
                scores.put(number, demoScore(session.turns(), number));
            }
        }
        return scores;
    }

    private static int demoScore(List<Turn> turns, int number) {
        String text = turns.stream().filter(turn -> turn.number() == number && turn.answer() != null)
                .map(Turn::answer).collect(java.util.stream.Collectors.joining(" ")).strip().toLowerCase(Locale.ROOT);
        int score = Math.min(4, text.split("\\s+").length / 8);
        if (text.matches("(?s).*\\b(built|designed|implemented|chose|changed|fixed|led)\\b.*")) score += 2;
        if (text.matches("(?s).*\\b(tested|verified|measured|checked|monitored)\\b.*")) score += 2;
        if (text.matches("(?s).*\\d.*")) score += 2;
        return score;
    }

    private static Question prompt(String skill, String question) {
        return new Question(skill, question, "", "", "Use a specific example and explain your reasoning.");
    }

    private static boolean contains(String text, String needle) {
        return java.util.regex.Pattern.compile("(?<![\\p{L}\\p{N}])"
                + java.util.regex.Pattern.quote(needle.toLowerCase(Locale.ROOT)) + "(?![\\p{L}\\p{N}])")
                .matcher(text.toLowerCase(Locale.ROOT)).find();
    }

    private static String excerpt(String text, int limit) {
        return text.length() <= limit ? text : text.substring(0, limit) + "…";
    }

    @Override
    public Report match(Draft draft) {
        var required = terms(draft.jobDescription());
        var resume = terms(draft.resume());
        var keywords = SKILLS.stream().filter(skill -> required.contains(skill.toLowerCase(Locale.ROOT))).toList();
        if (keywords.isEmpty()) {
            var common = Set.of("with", "will", "this", "your", "have", "that", "from", "experience",
                    "years", "required", "work", "team", "looking", "skills", "role", "must", "should");
            keywords = required.stream().filter(t -> t.length() >= 4 && t.length() <= 24 && !common.contains(t))
                    .limit(12).toList();
        }
        var matched = new ArrayList<String>();
        var missing = new ArrayList<String>();
        for (String term : keywords) {
            if (resume.contains(term.toLowerCase(Locale.ROOT))) matched.add(term);
            else missing.add(term);
        }
        var suggestions = new ArrayList<String>();
        if (!matched.isEmpty()) {
            suggestions.add("Show how you used " + matched.get(0) + " in a project and how you verified the result.");
        }
        if (!missing.isEmpty()) {
            suggestions.add("If you have used " + missing.get(0)
                    + ", describe a specific contribution. Otherwise, practice it before the interview.");
        }
        if (keywords.isEmpty()) suggestions.add("Include more specific responsibilities or skills in the job description.");
        int score = keywords.isEmpty() ? 0 : (int) Math.round(100.0 * matched.size() / keywords.size());
        String summary = keywords.isEmpty() ? "No keywords could be compared."
                : "Your résumé mentions " + matched.size() + " of " + keywords.size() + " terms selected from the job description.";
        return new Report(score, summary, List.copyOf(matched), List.copyOf(missing), List.copyOf(suggestions), true);
    }

    private static Set<String> terms(String content) {
        var terms = new LinkedHashSet<String>();
        var matcher = TERM.matcher(content.toLowerCase(Locale.ROOT).replaceAll("\\s+", " "));
        while (matcher.find()) {
            terms.add(switch (matcher.group()) {
                case "springboot" -> "spring boot";
                case "rest api", "restful" -> "rest apis";
                case "postgres" -> "postgresql";
                case "k8s" -> "kubernetes";
                case "react.js", "reactjs" -> "react";
                default -> matcher.group();
            });
        }
        return terms;
    }
}
