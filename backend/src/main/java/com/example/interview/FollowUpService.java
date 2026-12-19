package com.example.interview;

import static com.example.interview.InterviewData.*;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

@Service
class FollowUpService {
    private static final Logger log = LoggerFactory.getLogger(FollowUpService.class);
    // Covers both 45-second interactive attempts. A stopped process cannot hold a turn forever.
    private static final int LEASE_SECONDS = 150;
    private final InterviewRepository interviews;
    private final JdbcClient db;
    private final TransactionTemplate transactions;
    private final ObjectMapper json;
    private final InterviewCoach coach;
    private final AiAccess access;

    FollowUpService(InterviewRepository interviews, JdbcClient db, TransactionTemplate transactions,
                    ObjectMapper json, InterviewCoach coach, AiAccess access) {
        this.interviews = interviews;
        this.db = db;
        this.transactions = transactions;
        this.json = json;
        this.coach = coach;
        this.access = access;
    }

    private record Work(UUID owner, UUID interviewId, UUID turnId, UUID claimId,
                        Mode mode, Focus focus, Question question, String answer) {}

    void submit(UUID owner, UUID interviewId, Answer answer) {
        generate(transactions.execute(tx -> claim(owner, interviewId, answer.turnId(), answer.text().strip())));
    }

    void retry(UUID owner, UUID interviewId, UUID turnId) {
        generate(transactions.execute(tx -> claim(owner, interviewId, turnId, null)));
    }

    // A retry supplies only a turn ID. A repeated answer never starts a new attempt.
    private Work claim(UUID owner, UUID id, UUID turnId, String text) {
        var row = interviews.lockForUpdate(id, owner)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Interview not found."));
        var session = json.readValue(row.payload, Session.class);
        var turns = session.turns();
        var turn = turns.stream().filter(t -> t.id().equals(turnId)).findFirst().orElseThrow(FollowUpService::changed);
        if (session.design() != null || turn.followUp()) throw changed();
        boolean retry = text == null;
        if (turn.answer() != null) {
            if (!retry && !turn.answer().equals(text)) throw changed();
            if (!retry || !turns.get(turns.size() - 1).id().equals(turnId) || session.feedback() != null) return null;
        } else {
            if (retry || !turns.get(turns.size() - 1).id().equals(turnId) || session.feedback() != null) throw changed();
            var updated = new ArrayList<>(turns);
            updated.set(updated.size() - 1, turn.answered(text));
            row.update(session.withProgress(updated, null), json);
        }

        var claimId = UUID.randomUUID();
        var expires = OffsetDateTime.now(ZoneOffset.UTC).plusSeconds(LEASE_SECONDS);
        if (retry) {
            int claimed = db.sql("""
                    UPDATE follow_up_jobs SET claim_id = ?, state = 'PROCESSING', lease_until = ?
                    WHERE interview_id = ? AND turn_id = ?
                      AND (state = 'FAILED' OR (state = 'PROCESSING' AND lease_until <= CURRENT_TIMESTAMP))
                    """).params(claimId, expires, id, turnId).update();
            if (claimed == 0) return null;
        } else {
            db.sql("""
                    INSERT INTO follow_up_jobs (interview_id, turn_id, claim_id, state, lease_until)
                    VALUES (?, ?, ?, 'PROCESSING', ?)
                    """).params(id, turnId, claimId, expires).update();
        }
        return new Work(owner, id, turnId, claimId, session.mode(), session.setup().focus(),
                session.plan().get(turn.number() - 1), retry ? turn.answer() : text);
    }

    private void generate(Work work) {
        if (work == null) return;
        // The answer and exclusive claim are committed before either network call.
        try {
            access.check(work.owner());
        } catch (RuntimeException limited) {
            finish(work, null);
            throw limited;
        }
        String question;
        try {
            question = coach.followUp(work.mode(), work.focus(), work.question(), work.answer());
        } catch (ProviderBusyException busy) {
            finish(work, null);
            throw busy; // The answer is safe. Let the client show when to retry this follow-up.
        } catch (RuntimeException failure) {
            log.warn("Follow-up generation failed ({})", failure.getClass().getSimpleName());
            question = null;
        }
        finish(work, question);
    }

    private void finish(Work work, String question) {
        transactions.executeWithoutResult(tx -> {
            var row = interviews.lockForUpdate(work.interviewId(), work.owner()).orElse(null);
            if (row == null) return; // Deleted while the provider was running.
            var session = json.readValue(row.payload, Session.class);
            var turns = new ArrayList<>(session.turns());
            var last = turns.get(turns.size() - 1);
            if (!session.awaitingFollowUp() || !last.id().equals(work.turnId())) return;
            boolean success = question != null && !question.isBlank();
            int updated = db.sql("""
                    UPDATE follow_up_jobs SET state = ?, lease_until = NULL
                    WHERE interview_id = ? AND turn_id = ? AND claim_id = ?
                      AND state = 'PROCESSING' AND lease_until > CURRENT_TIMESTAMP
                    """).params(success ? "COMPLETED" : "FAILED", work.interviewId(),
                            work.turnId(), work.claimId()).update();
            if (updated == 0 || !success) return; // An expired or superseded attempt cannot append a turn.
            turns.add(Turn.start(last.number(), true, last.skill(), question));
            row.update(session.withProgress(turns, null), json);
        });
    }

    // Only queried for an owned interview ending in an answered main turn.
    FollowUpStatus status(UUID interviewId, UUID turnId) {
        return db.sql("""
                SELECT CASE WHEN state = 'PROCESSING' AND lease_until <= CURRENT_TIMESTAMP
                            THEN 'FAILED' ELSE state END
                FROM follow_up_jobs WHERE interview_id = ? AND turn_id = ?
                """).params(interviewId, turnId).query(String.class).optional()
                .filter(state -> !state.equals("COMPLETED")).map(FollowUpStatus::valueOf).orElse(null);
    }

    private static ResponseStatusException changed() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "This question has changed. Reopen the interview.");
    }
}
