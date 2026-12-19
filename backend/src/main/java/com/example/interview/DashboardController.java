package com.example.interview;

import com.example.interview.InterviewData.Difficulty;
import com.example.interview.InterviewReports.Bucket;
import com.example.interview.InterviewReports.Source;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.Principal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.UUID;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
class DashboardController {
    private final InterviewReports reports;

    DashboardController(InterviewReports reports) {
        this.reports = reports;
    }

    enum Category { TECHNICAL, BEHAVIORAL, BALANCED, SYSTEM_DESIGN }
    record Performance(Category category, int completed, int scored, Double average) {}
    record DesignPerformance(Difficulty difficulty, int completed, int scored, Double average) {}
    record Point(UUID id, String role, Category category, double score, Instant updatedAt) {}
    record Dashboard(int completed, int scored, Double average, List<Performance> performance,
            List<DesignPerformance> difficulties, List<Point> trend) {}

    // Combine only SQL groups. Weight scores by their counts and round once at the API boundary.
    private static final class Stats {
        int completed;
        int scored;
        BigDecimal sum = BigDecimal.ZERO;

        void add(Bucket group) {
            completed += group.completed();
            scored += group.scored();
            sum = sum.add(group.sum());
        }

        Double average() {
            return scored == 0 ? null : sum.divide(BigDecimal.valueOf(scored), 1, RoundingMode.HALF_UP).doubleValue();
        }
    }

    @GetMapping("/api/dashboard")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    Dashboard dashboard(Principal user, @RequestParam(defaultValue = "ALL") Source source) {
        UUID accountId = UUID.fromString(user.getName());
        var total = new Stats();
        var categories = new EnumMap<Category, Stats>(Category.class);
        for (var category : Category.values()) categories.put(category, new Stats());
        var levels = new EnumMap<Difficulty, Stats>(Difficulty.class);
        for (var difficulty : Difficulty.values()) levels.put(difficulty, new Stats());

        for (var group : reports.totals(accountId, source)) {
            total.add(group);
            categories.get(group.category()).add(group);
            if (group.difficulty() != null) levels.get(group.difficulty()).add(group);
        }
        var trend = new ArrayList<>(reports.trend(accountId, source));
        Collections.reverse(trend);
        var performance = new ArrayList<Performance>();
        categories.forEach((category, stats) -> performance.add(
                new Performance(category, stats.completed, stats.scored, stats.average())));
        var difficulties = new ArrayList<DesignPerformance>();
        levels.forEach((difficulty, stats) -> difficulties.add(
                new DesignPerformance(difficulty, stats.completed, stats.scored, stats.average())));
        return new Dashboard(total.completed, total.scored, total.average(), performance, difficulties, trend);
    }
}
