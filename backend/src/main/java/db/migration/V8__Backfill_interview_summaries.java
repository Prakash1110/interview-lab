package db.migration;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.UUID;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Read the V1–V6 document format independently of future application DTO changes. */
public class V8__Backfill_interview_summaries extends BaseJavaMigration {
    private static final int BATCH = 64;
    private final JsonMapper json = JsonMapper.builder().build();

    @Override
    public void migrate(Context context) throws SQLException {
        var connection = context.getConnection();
        try (var update = connection.prepareStatement("""
                UPDATE interviews
                SET title = ?, interview_type = ?, difficulty = ?, provider = ?, status = ?,
                    completed_at = CASE WHEN ? THEN updated_at ELSE NULL END,
                    overall_score = ?, question_count = ?, answered_count = ?
                WHERE id = ?
                """)) {
            UUID after = null;
            int count;
            do {
                // Keyset pages bound memory even on drivers that buffer the entire result set.
                String page = "SELECT id, payload FROM interviews " + (after == null ? "" : "WHERE id > ? ")
                        + "ORDER BY id LIMIT " + BATCH;
                count = 0;
                try (var rows = connection.prepareStatement(page)) {
                    if (after != null) rows.setObject(1, after);
                    try (var result = rows.executeQuery()) {
                        while (result.next()) {
                            after = result.getObject(1, UUID.class);
                            addRow(update, after, result.getString(2));
                            count++;
                        }
                    }
                }
                if (count > 0) update.executeBatch();
            } while (count == BATCH);
        }
    }

    private void addRow(PreparedStatement update, UUID id, String payload) throws SQLException {
        JsonNode session;
        try {
            session = json.readTree(payload);
        } catch (tools.jackson.core.JacksonException invalid) {
            // Keep the original data and avoid including private text in migration logs.
            throw new SQLException("Cannot read the saved interview " + id);
        }
        if (session == null || !session.isObject()) throw new SQLException("Invalid saved interview " + id);
        var design = session.path("design");
        var setup = session.path("setup");
        boolean isDesign = design.isObject();
        var label = isDesign ? design.path("title") : setup.path("role");
        String title = label.isString() ? label.asString() : "Interview";
        // Earlier serializers may omit optional fields or write explicit JSON nulls.
        String type = isDesign ? "SYSTEM_DESIGN"
                : known(setup.path("focus"), "BALANCED", "TECHNICAL", "BEHAVIORAL");
        var report = session.path("feedback");
        boolean completed = report.isObject();
        var score = report.path("overallScore");
        BigDecimal value = score.isNumber() ? score.decimalValue() : null;
        if (value != null && (value.signum() < 0 || value.compareTo(BigDecimal.TEN) > 0)) value = null;

        int answered = 0;
        for (var turn : session.path("turns")) {
            if (!turn.path("followUp").asBoolean(false) && turn.hasNonNull("answer")) answered++;
        }
        update.setString(1, title);
        update.setString(2, type);
        update.setString(3, isDesign ? known(design.path("difficulty"), null, "EASY", "MEDIUM", "HARD") : null);
        update.setString(4, known(session.path("mode"), null, "DEMO", "GEMINI", "OPENAI"));
        update.setString(5, completed ? "COMPLETED" : "IN_PROGRESS");
        update.setBoolean(6, completed);
        update.setBigDecimal(7, value);
        update.setInt(8, session.path("plan").size());
        update.setInt(9, answered);
        update.setObject(10, id);
        update.addBatch();
    }

    private static String known(JsonNode node, String fallback, String... choices) {
        if (node.isString()) {
            for (String choice : choices) if (choice.equals(node.asString())) return choice;
        }
        return fallback;
    }
}
