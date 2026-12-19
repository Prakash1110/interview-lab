package com.example.interview;

import static com.example.interview.DashboardController.*;
import static com.example.interview.InterviewData.*;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Account-scoped summary queries. Full transcripts are only needed when opening a session. */
@Repository
class InterviewReports {
    static final int PAGE_SIZE = 30;
    private static final int TREND_LIMIT = 30;
    private final JdbcClient db;

    InterviewReports(JdbcClient db) {
        this.db = db;
    }

    enum Source { ALL, AI, DEMO }

    record Bucket(Category category, Difficulty difficulty, int completed, int scored, BigDecimal sum) {}

    // Use the same selection for totals and trend. Legacy records without a provider stay in ALL.
    private static final String SOURCE_FILTER = """
             AND (:source = 'ALL' OR (:source = 'DEMO' AND provider = 'DEMO')
                 OR (:source = 'AI' AND provider IN ('GEMINI', 'OPENAI')))
            """;

    List<Bucket> totals(UUID accountId, Source source) {
        return db.sql("""
                SELECT interview_type, difficulty, COUNT(*) AS completed,
                       COUNT(overall_score) AS scored, COALESCE(SUM(overall_score), 0) AS score_sum
                FROM interviews WHERE account_id = :account AND status = 'COMPLETED'
                """ + SOURCE_FILTER + " GROUP BY interview_type, difficulty")
                .param("account", accountId).param("source", source.name())
                .query((rs, n) -> new Bucket(Category.valueOf(rs.getString("interview_type")),
                        difficulty(rs.getString("difficulty")), rs.getInt("completed"), rs.getInt("scored"),
                        rs.getBigDecimal("score_sum"))).list();
    }

    List<Point> trend(UUID accountId, Source source) {
        return db.sql("""
                SELECT id, title, interview_type, overall_score, updated_at
                FROM interviews WHERE account_id = :account AND overall_score IS NOT NULL
                """ + SOURCE_FILTER + " ORDER BY updated_at DESC, id ASC LIMIT :limit")
                .param("account", accountId).param("source", source.name()).param("limit", TREND_LIMIT)
                .query((rs, n) -> new Point(rs.getObject("id", UUID.class), rs.getString("title"),
                        Category.valueOf(rs.getString("interview_type")), rs.getDouble("overall_score"),
                        rs.getObject("updated_at", OffsetDateTime.class).toInstant())).list();
    }

    List<History> history(UUID accountId, int page) {
        return db.sql("""
                SELECT i.id, i.title, i.provider, i.answered_count, i.question_count, i.status,
                       i.updated_at, i.difficulty,
                       CASE WHEN i.overall_score IS NOT NULL THEN 'COMPLETED' ELSE j.state END AS evaluation
                FROM interviews i LEFT JOIN evaluation_jobs j ON j.interview_id = i.id
                WHERE i.account_id = ? ORDER BY i.updated_at DESC, i.id ASC LIMIT ? OFFSET ?
                """).params(accountId, PAGE_SIZE, page * PAGE_SIZE).query((rs, n) -> {
            String provider = rs.getString("provider");
            String evaluation = rs.getString("evaluation");
            return new History(rs.getObject("id", UUID.class), rs.getString("title"),
                    provider == null ? null : Mode.valueOf(provider), rs.getInt("answered_count"),
                    rs.getInt("question_count"), "COMPLETED".equals(rs.getString("status")),
                    rs.getObject("updated_at", OffsetDateTime.class).toInstant(), difficulty(rs.getString("difficulty")),
                    evaluation == null ? null : Evaluation.valueOf(evaluation));
        }).list();
    }

    private static Difficulty difficulty(String value) {
        return value == null ? null : Difficulty.valueOf(value);
    }
}
