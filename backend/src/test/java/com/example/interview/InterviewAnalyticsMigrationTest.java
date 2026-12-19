package com.example.interview;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.DriverManager;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

class InterviewAnalyticsMigrationTest {
    private static final OffsetDateTime UPDATED = OffsetDateTime.parse("2025-10-11T12:13:14.123456Z");
    private static final String HISTORY = """
            SELECT id, account_id, workspace, updated_at, version, payload FROM interviews ORDER BY id
            """;
    private static final String JOBS = "SELECT * FROM evaluation_jobs ORDER BY interview_id";

    @Test
    void upgradeFromV6PreservesHistoryAndInFlightScoringWhileBackfillingAnalytics() throws Exception {
        var url = "jdbc:h2:mem:" + UUID.randomUUID();
        try (var connection = DriverManager.getConnection(url, "sa", "")) {
            var dataSource = new SingleConnectionDataSource(connection, true);
            Flyway.configure().dataSource(dataSource).target("6").load().migrate();
            var db = new JdbcTemplate(dataSource);
            var owner = UUID.randomUUID();
            db.update("INSERT INTO app_users (id, email, password_hash) VALUES (?, ?, ?)",
                    owner, "upgrade@example.test", "unused");

            var technical = insert(db, owner, """
                    {"setup":{"role":"Backend","focus":"TECHNICAL","resume":"Private résumé"},"mode":"DEMO",
                     "plan":[{}],"turns":[{"followUp":false,"answer":"First"},{"followUp":true,"answer":"Second"}],
                     "feedback":{"overallScore":0},"legacyField":"keep this too"}
                    """);
            var design = insert(db, owner, """
                    {"design":{"title":"Parcel tracking","difficulty":"MEDIUM"},"mode":"GEMINI",
                     "plan":[{},{}],"turns":[{"answer":"Scope"},{"answer":"Traffic"}],"feedback":{"overallScore":8.6}}
                    """);
            var legacyDesign = insert(db, owner, """
                    {"design":{"title":"News feed","difficulty":null},"mode":null,
                     "plan":[{}],"turns":[{"answer":"Read model"}],"feedback":{"overallScore":5.5}}
                    """);
            var guest = insert(db, null, """
                    {"setup":{"role":"Guest"},"plan":[{}],"turns":[{"answer":"Saved"}],"feedback":{"summary":"Older report"}}
                    """);
            var invalid = insert(db, owner, """
                    {"setup":{"role":"Analyst","focus":"BEHAVIORAL"},"mode":"OPENAI",
                     "plan":[{}],"turns":[{"answer":"Example"}],"feedback":{"overallScore":"9"}}
                    """);
            var pending = insert(db, owner, """
                    {"setup":{"role":"Engineer"},"mode":"OPENAI","plan":[{}],
                     "turns":[{"answer":"Main"},{"followUp":true,"answer":"Detail"}],"feedback":null}
                    """);
            db.update("""
                    INSERT INTO evaluation_jobs (interview_id, event_id, state, due_at, source_version)
                    VALUES (?, ?, 'PROCESSING', ?, 11)
                    """, pending, UUID.randomUUID(), UPDATED.plusMinutes(2));
            var queued = insert(db, owner, """
                    {"setup":{"role":"Engineer"},"mode":"DEMO","plan":[{}],
                     "turns":[{"answer":"Main"},{"followUp":true,"answer":"Detail"}],"feedback":null}
                    """);
            var attempt = UUID.randomUUID();
            db.update("""
                    INSERT INTO evaluation_jobs (interview_id, event_id, state, due_at, source_version)
                    VALUES (?, ?, 'QUEUED', ?, 11)
                    """, queued, attempt, UPDATED);
            db.update("""
                    INSERT INTO evaluation_outbox (event_id, interview_id, dead_letter, publish_at)
                    VALUES (?, ?, FALSE, ?)
                    """, attempt, queued, UPDATED);
            // Cross multiple backfill pages, including older rows with explicit nulls.
            for (int index = 0; index < 128; index++) {
                insert(db, owner, """
                        {"setup":{"role":"Practice","focus":null},"design":null,"mode":"DEMO",
                         "plan":[],"turns":[],"feedback":{"overallScore":11}}
                        """);
            }
            var history = db.queryForList(HISTORY);
            var jobs = db.queryForList(JOBS);

            var latest = Flyway.configure().dataSource(dataSource).load();
            latest.migrate();
            assertThat(latest.migrate().migrationsExecuted).isZero();
            assertThat(db.queryForList(HISTORY)).isEqualTo(history);
            assertThat(db.queryForList(JOBS)).isEqualTo(jobs);
            assertThat(db.queryForObject("""
                    SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE LOWER(TABLE_NAME) = 'evaluation_outbox'
                    """, Integer.class)).isZero();
            assertThat(db.queryForObject("""
                    SELECT COUNT(*) FROM interviews WHERE title = 'Practice' AND interview_type = 'BALANCED'
                    AND status = 'COMPLETED' AND overall_score IS NULL
                    """, Integer.class)).isEqualTo(128);

            assertThat(summary(db, technical)).isEqualTo(
                    new Summary("Backend", "TECHNICAL", null, "DEMO", "COMPLETED", UPDATED, 0.0, 1, 1));
            assertThat(summary(db, design)).isEqualTo(
                    new Summary("Parcel tracking", "SYSTEM_DESIGN", "MEDIUM", "GEMINI", "COMPLETED", UPDATED, 8.6, 2, 2));
            assertThat(summary(db, legacyDesign)).isEqualTo(
                    new Summary("News feed", "SYSTEM_DESIGN", null, null, "COMPLETED", UPDATED, 5.5, 1, 1));
            assertThat(summary(db, guest)).isEqualTo(
                    new Summary("Guest", "BALANCED", null, null, "COMPLETED", UPDATED, null, 1, 1));
            assertThat(summary(db, invalid)).isEqualTo(
                    new Summary("Analyst", "BEHAVIORAL", null, "OPENAI", "COMPLETED", UPDATED, null, 1, 1));
            assertThat(summary(db, pending)).isEqualTo(
                    new Summary("Engineer", "BALANCED", null, "OPENAI", "IN_PROGRESS", null, null, 1, 1));
        }
    }

    private UUID insert(JdbcTemplate db, UUID owner, String payload) {
        var id = UUID.randomUUID();
        db.update("""
                INSERT INTO interviews (id, account_id, workspace, updated_at, version, payload)
                VALUES (?, ?, ?, ?, 11, ?)
                """, id, owner, owner == null ? UUID.randomUUID() : null, UPDATED, payload);
        return id;
    }

    private record Summary(String title, String type, String difficulty, String provider, String status,
                           OffsetDateTime completedAt, Double score, int total, int answered) {}

    private Summary summary(JdbcTemplate db, UUID id) {
        return db.queryForObject("""
                SELECT title, interview_type, difficulty, provider, status, completed_at, overall_score,
                       question_count, answered_count FROM interviews WHERE id = ?
                """, (row, index) -> new Summary(row.getString(1), row.getString(2), row.getString(3),
                row.getString(4), row.getString(5), row.getObject(6, OffsetDateTime.class),
                row.getObject(7, Double.class), row.getInt(8), row.getInt(9)), id);
    }
}
