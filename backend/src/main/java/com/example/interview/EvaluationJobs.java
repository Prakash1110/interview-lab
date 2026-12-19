package com.example.interview;

import static com.example.interview.InterviewData.*;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

@Service
class EvaluationJobs {
    private static final int MAX_ATTEMPTS = 3;
    // Longer than the coach's longest provider deadline (90 seconds).
    private static final int LEASE_SECONDS = 150;
    private final JdbcClient db;
    private final InterviewRepository interviews;
    private final ObjectMapper json;

    EvaluationJobs(JdbcClient db, InterviewRepository interviews, ObjectMapper json) {
        this.db = db;
        this.interviews = interviews;
        this.json = json;
    }

    record Work(UUID eventId, UUID interviewId, UUID owner, Session session, long version) {}
    record Status(Evaluation evaluation) {}

    Status status(UUID owner, UUID id) {
        return db.sql("""
                SELECT j.state FROM interviews i LEFT JOIN evaluation_jobs j ON i.id = j.interview_id
                WHERE i.id = ? AND i.account_id = ?
                """).params(id, owner).query((rs, index) -> {
                    String state = rs.getString(1);
                    return new Status(state == null ? null : Evaluation.valueOf(state));
                }).optional().orElseThrow(EvaluationJobs::missing);
    }

    // A null answer denotes an explicit score request, including for pre-migration feedback.
    @Transactional
    Details submit(UUID owner, UUID id, Answer answer) {
        var row = interviews.lockForUpdate(id, owner).orElseThrow(EvaluationJobs::missing);
        var session = json.readValue(row.payload, Session.class);
        var last = session.turns().get(session.turns().size() - 1);
        if (answer != null) {
            String text = answer.text().strip();
            if (!session.isFinal(last) || !last.id().equals(answer.turnId())
                    || (last.answer() != null && !last.answer().equals(text))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "This question has changed. Reopen the interview.");
            }
            if (last.answer() == null) {
                var turns = new ArrayList<>(session.turns());
                turns.set(turns.size() - 1, last.answered(text));
                session = session.withProgress(turns, null);
                row.update(session, json);
                interviews.flush();
            }
        } else if (session.feedback() == null && (!session.isFinal(last) || last.answer() == null)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Complete the interview before scoring it.");
        }

        if (session.scored()) return Details.of(id, session, Evaluation.COMPLETED);
        var state = status(owner, id).evaluation();
        // A repeated answer must never reset an exhausted retry budget.
        if (state != null && (state != Evaluation.FAILED || answer != null)) return Details.of(id, session, state);
        UUID event = UUID.randomUUID();
        if (state == null) {
            db.sql("""
                    INSERT INTO evaluation_jobs (interview_id, event_id, state, due_at, source_version)
                    VALUES (?, ?, 'QUEUED', CURRENT_TIMESTAMP, ?)
                    """).params(id, event, row.version).update();
        } else {
            db.sql("""
                    UPDATE evaluation_jobs SET event_id = ?, state = 'QUEUED', attempts = 0,
                        due_at = CURRENT_TIMESTAMP, source_version = ? WHERE interview_id = ?
                    """).params(event, row.version, id).update();
        }
        return Details.of(id, session, Evaluation.QUEUED);
    }

    List<UUID> due() {
        return db.sql("""
                SELECT event_id FROM evaluation_jobs
                WHERE state IN ('QUEUED','RETRYING') AND due_at <= CURRENT_TIMESTAMP
                ORDER BY due_at, event_id LIMIT 16
                """).query(UUID.class).list();
    }

    @Transactional
    Work claim(UUID eventId) {
        int count = db.sql("""
                UPDATE evaluation_jobs SET state = 'PROCESSING', attempts = attempts + 1, due_at = ?
                WHERE event_id = ? AND state IN ('QUEUED','RETRYING') AND due_at <= CURRENT_TIMESTAMP
                """).params(now().plusSeconds(LEASE_SECONDS), eventId).update();
        if (count == 0) return null;
        return db.sql("""
                SELECT i.id, i.account_id, i.payload, j.source_version FROM interviews i
                JOIN evaluation_jobs j ON j.interview_id = i.id WHERE j.event_id = ?
                """).param(eventId).query((rs, index) -> new Work(eventId, rs.getObject(1, UUID.class),
                        rs.getObject(2, UUID.class), json.readValue(rs.getString(3), Session.class),
                        rs.getLong(4))).single();
    }

    @Transactional
    void complete(Work work, Feedback feedback) {
        var row = interviews.lockForUpdate(work.interviewId(), work.owner()).orElse(null);
        if (row == null) return; // Deleted during evaluation.
        if (row.version != work.version()) {
            fail(work.eventId(), false);
            return;
        }
        var updated = db.sql("""
                UPDATE evaluation_jobs SET state = 'COMPLETED' WHERE event_id = ? AND state = 'PROCESSING'
                """).param(work.eventId()).update();
        if (updated == 1) {
            row.update(work.session().withProgress(work.session().turns(), feedback), json);
        }
    }

    @Transactional
    void defer(UUID eventId, int seconds) {
        // claim() counted an attempt, but admission failed before the HTTP request.
        // Rotate the ID so an old callback cannot refund or complete this job twice.
        db.sql("""
                UPDATE evaluation_jobs SET state = CASE WHEN attempts = 1 THEN 'QUEUED' ELSE 'RETRYING' END,
                    attempts = attempts - 1, event_id = ?, due_at = ?
                WHERE event_id = ? AND state = 'PROCESSING' AND attempts > 0
                """).params(UUID.randomUUID(), now().plusSeconds(seconds), eventId).update();
    }

    @Transactional
    void fail(UUID eventId, boolean retryable) {
        fail(eventId, retryable, 0);
    }

    @Transactional
    void fail(UUID eventId, boolean retryable, int retryAfterSeconds) {
        var attempts = db.sql("""
                SELECT attempts FROM evaluation_jobs WHERE event_id = ? AND state = 'PROCESSING' FOR UPDATE
                """).param(eventId).query(Integer.class).optional().orElse(null);
        if (attempts == null) return;
        boolean retry = retryable && attempts < MAX_ATTEMPTS;
        OffsetDateTime due = retry ? now().plusSeconds(Math.max(retryAfterSeconds, attempts == 1 ? 5 : 20)) : now();
        // A fresh ID prevents a late worker from completing a replacement attempt.
        db.sql("UPDATE evaluation_jobs SET state = ?, event_id = ?, due_at = ? WHERE event_id = ?")
                .params(retry ? "RETRYING" : "FAILED", UUID.randomUUID(), due, eventId).update();
    }

    List<UUID> expired() {
        return db.sql("""
                SELECT event_id FROM evaluation_jobs WHERE state = 'PROCESSING' AND due_at <= CURRENT_TIMESTAMP
                ORDER BY due_at LIMIT 16
                """).query(UUID.class).list();
    }

    private static OffsetDateTime now() {
        return OffsetDateTime.now(ZoneOffset.UTC);
    }

    private static ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Interview not found.");
    }
}
