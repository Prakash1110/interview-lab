package com.example.interview;

import static com.example.interview.InterviewData.*;

import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Service;

@Service
class SystemDesignPractice {
    private static final List<Stage> STAGES = List.of(
            new Stage("Understand Requirements",
                    "Restate the problem in your own words. Who is it for, and what assumptions need confirmation?",
                    "Identify the main users, the problem they need to solve, and assumptions that could change the design.",
                    List.of("user", "goal", "assumptions", "scope", "constraint")),
            new Stage("Clarify Functional Requirements",
                    "Define the essential workflows. What should the system do in exceptional cases, and what is out of scope?",
                    "Prioritize core capabilities and describe at least one edge case or non-goal.",
                    List.of("workflow", "create", "update", "error", "scope")),
            new Stage("Define Non-Functional Requirements",
                    "Set measurable targets for the quality attributes that matter most. What guarantees does the system need?",
                    "State measurable latency and availability targets and justify relevant consistency or durability guarantees.",
                    List.of("latency", "availability", "consistency", "durability", "p95")),
            new Stage("Estimate Scale (Capacity Estimation)",
                    "Estimate normal and peak load, storage, and any bandwidth needs. Show your assumptions and units.",
                    "Show transparent arithmetic for traffic and storage estimates and explain what the results mean for capacity.",
                    List.of("requests", "peak", "storage", "per second", "bytes")),
            new Stage("Define APIs",
                    "Sketch interfaces for the key workflows. Include inputs, results, and behavior on failure or retry.",
                    "Define the main interfaces and clarify validation, failure semantics, or idempotency where relevant.",
                    List.of("request", "response", "status", "retry", "idempotency")),
            new Stage("Design Data Model / Database Schema",
                    "Sketch the entities, relationships, and keys. How will the data model support the dominant access patterns?",
                    "Connect keys, relationships, indexes, or partitions to important queries and invariants.",
                    List.of("entity", "table", "key", "index", "partition")),
            new Stage("High-Level Architecture (HLD)",
                    "Name the main components and walk through the primary request or event path from start to finish.",
                    "Explain component boundaries, data flow, and how the architecture serves the core requirements.",
                    List.of("client", "service", "database", "queue", "storage")),
            new Stage("Deep Dive into Core Components",
                    "Pick the hardest component. Explain its internal behavior and what keeps it correct in a difficult case.",
                    "Describe concrete behavior, invariants, and correctness under concurrency, retries, or duplicate events.",
                    List.of("concurrent requests", "idempotency", "atomic", "lock", "duplicate")),
            new Stage("Identify Bottlenecks and Scaling Strategies",
                    "Where will your design hit its first limit? Name a metric that would reveal it and explain how you would scale.",
                    "Tie likely bottlenecks and measurable signals to suitable scaling options and their limits.",
                    List.of("throughput", "latency", "cache", "partition", "replica")),
            new Stage("Discuss Trade-offs",
                    "Compare two viable approaches to one important design decision. Why choose one under the scenario constraints?",
                    "Compare credible alternatives against the scenario and explain when the decision would change.",
                    List.of("trade-off", "alternatives", "cost", "consistency", "complexity")),
            new Stage("Address Reliability and Fault Tolerance",
                    "Walk through a plausible failure. How will you detect it, limit the impact, and recover?",
                    "Describe failure detection, degraded behavior, and recovery while protecting data and avoiding repeated side effects.",
                    List.of("monitor", "failover", "retry", "backup", "recovery")),
            new Stage("Security Considerations",
                    "Identify trust boundaries and sensitive data. How will you control access, protect data, and trace abuse?",
                    "Address relevant authorization, data protection, abuse prevention, or auditing at the trust boundaries.",
                    List.of("authorization", "encryption", "audit", "rate limit", "privilege")),
            new Stage("Summarize the Design",
                    "Give a brief walkthrough of your design, its main trade-off, and the highest priority issue to validate next.",
                    "Summarize how the design meets the key requirements, explain the main compromise, and identify a validation step.",
                    List.of("requirement", "trade-off", "risk", "test", "validation")));

    private final InterviewCoach coach;

    SystemDesignPractice(InterviewCoach coach) {
        this.coach = coach;
    }

    Practice prepare(Difficulty difficulty, Mode mode) {
        DesignScenario design = mode == Mode.DEMO ? demoScenario(difficulty) : coach.designScenario(difficulty, mode);
        List<Question> plan = STAGES.stream()
                .map(stage -> new Question(stage.label(), stage.prompt(), "", "", stage.rubric()))
                .toList();
        return new Practice(design, plan);
    }

    static FeedbackItem demoAssessment(Turn turn) {
        Stage stage = STAGES.get(turn.number() - 1);
        String answer = turn.answer().toLowerCase(Locale.ROOT);
        var covered = stage.cues().stream().filter(answer::contains).toList();
        String strength = covered.isEmpty() ? "The answer could be more specific to this stage."
                : "The answer touches on " + String.join(", ", covered) + ".";
        return new FeedbackItem(turn.number(), strength, stage.rubric(), covered.size() * 2);
    }

    private static DesignScenario demoScenario(Difficulty difficulty) {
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

    record Practice(DesignScenario design, List<Question> plan) {
    }

    private record Stage(String label, String prompt, String rubric, List<String> cues) {
    }
}
