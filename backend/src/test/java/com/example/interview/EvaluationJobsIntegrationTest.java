package com.example.interview;

import static com.example.interview.InterviewData.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:evaltest;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa", "spring.datasource.password=",
        "interview.gemini.key=", "interview.openai.key=",
        "interview.evaluation.enabled=false", "interview.evaluation.workers=10"
})
class EvaluationJobsIntegrationTest {
    @Autowired EvaluationJobs jobs;
    @Autowired EvaluationWorker worker;
    @Autowired @Qualifier("feedbackExecutor") ThreadPoolTaskExecutor pool;
    @Autowired InterviewRepository interviews;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    @Autowired TransactionTemplate transaction;

    private final UUID owner = UUID.randomUUID();
    private final Answer answer = new Answer(UUID.randomUUID(), "I verified that the update affected only one row.");
    private UUID id;

    @BeforeEach
    void setUp() {
        db.update("INSERT INTO app_users (id, email, password_hash) VALUES (?, ?, ?)",
                owner, owner + "@example.test", "unused");
        var setup = new Setup("Java", "Implement REST APIs using Spring Boot.", "I wrote tests for transaction isolation.",
                Focus.TECHNICAL, 1);
        var session = new Session(setup, Mode.DEMO, List.of(new Question("SQL", "How?", "Locks", "Tests", "Explain")),
                List.of(new Turn(UUID.randomUUID(), 1, false, "SQL", "How?", "I locked the row."),
                        new Turn(answer.turnId(), 1, true, "SQL", "How did you test it?", null)), null, null);
        id = interviews.saveAndFlush(new InterviewRow(owner, session, json)).id;
    }

    @Test
    void rollbackDiscardsTheAnswerAndJobTogether() {
        transaction.executeWithoutResult(tx -> {
            jobs.submit(owner, id, answer);
            assertThat(jobs.status(owner, id).evaluation()).isEqualTo(Evaluation.QUEUED);
            tx.setRollbackOnly();
        });
        assertThat(session().turns().get(1).answer()).isNull();
        assertThat(jobs.status(owner, id).evaluation()).isNull();
        assertThat(jobs.due()).isEmpty();
    }

    @Test
    void concurrentIdenticalSubmissionsAndRepeatedClaimsAreIdempotent() {
        var first = CompletableFuture.supplyAsync(() -> jobs.submit(owner, id, answer));
        var second = jobs.submit(owner, id, answer);
        assertThat(first.join()).isEqualTo(second);
        assertThat(second.evaluation()).isEqualTo(Evaluation.QUEUED);
        assertThat(jobs.due()).hasSize(1);
        var event = jobs.due().get(0);
        assertThatThrownBy(() -> jobs.submit(owner, id, new Answer(answer.turnId(), "Change my answer")))
                .isInstanceOf(ResponseStatusException.class);
        worker.evaluate(event);
        worker.evaluate(event);
        assertThat(jobs.status(owner, id).evaluation()).isEqualTo(Evaluation.COMPLETED);
        assertThat(jobs.claim(event)).isNull();
        assertThat(jobs.submit(owner, id, answer).feedback().overallScore()).isBetween(0.0, 10.0);
        assertThat(jobs.due()).isEmpty();
    }

    @Test
    void expiredWorkerCannotOverwriteTheReplacementResult() {
        jobs.submit(owner, id, answer);
        var old = jobs.claim(jobs.due().get(0));
        assertThat(jobs.claim(old.eventId())).isNull();
        makeDue();
        assertThat(jobs.expired()).contains(old.eventId());
        jobs.fail(old.eventId(), true);
        assertThat(jobs.status(owner, id).evaluation()).isEqualTo(Evaluation.RETRYING);
        makeDue();
        var current = jobs.claim(jobs.due().get(0));
        assertThat(current.eventId()).isNotEqualTo(old.eventId());
        jobs.complete(old, new Feedback("Stale", List.of(), List.of(), 10.0));
        assertThat(session().feedback()).isNull();
        jobs.complete(current, new Feedback("Current", List.of(), List.of(), 0.0));
        assertThat(jobs.submit(owner, id, null).feedback().overallScore()).isZero();
        assertThat(jobs.due()).isEmpty();
    }

    @Test
    void disabledPollingLeavesQueuedWorkAvailableForAnotherInstance() {
        jobs.submit(owner, id, answer);
        worker.poll();
        assertThat(countJobs("QUEUED", 0)).isOne();
        worker.evaluate(jobs.due().get(0));
        assertThat(countJobs("COMPLETED", 1)).isOne();
    }

    @Test
    void tenWorkersClaimOnlyWhenReadyAndDrainTheBacklogOnce() throws Exception {
        var coach = mock(InterviewCoach.class);
        var started = new CountDownLatch(10);
        var release = new CountDownLatch(1);
        when(coach.feedback(any(), any())).thenAnswer(call -> {
            started.countDown();
            if (!release.await(30, TimeUnit.SECONDS)) throw new IllegalStateException("Worker blocked");
            return new Feedback("Result", List.of(), List.of(), 8.0);
        });
        var parallel = new EvaluationWorker(jobs, coach, true, pool);
        var template = session();
        for (int i = 0; i < 25; i++) {
            var interview = interviews.saveAndFlush(new InterviewRow(owner, template, json));
            jobs.submit(owner, interview.id, answer);
        }
        try {
            parallel.poll();
            assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();
            parallel.poll();
            parallel.poll();
            assertThat(pool.getQueueSize()).isEqualTo(10);
            assertThat(countJobs("PROCESSING", 1)).isEqualTo(10);
            assertThat(countJobs("QUEUED", 0)).isEqualTo(15);
        } finally {
            release.countDown();
        }
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
            parallel.poll();
            assertThat(countJobs("COMPLETED", 1)).isEqualTo(25);
        });
        verify(coach, times(25)).feedback(any(), any());
    }

    private int countJobs(String state, int attempts) {
        return db.queryForObject("""
                SELECT COUNT(*) FROM evaluation_jobs j JOIN interviews i ON j.interview_id = i.id
                WHERE i.account_id = ? AND j.state = ? AND j.attempts = ?
                """, Integer.class, owner, state, attempts);
    }

    @Test
    void deferredClaimsAreFencedAndNeverSpendTheRetryBudget() {
        var coach = mock(InterviewCoach.class);
        var busy = ProviderBusyException.local(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,
                "At capacity.", 2);
        when(coach.feedback(any(), any())).thenThrow(busy);
        var limited = new EvaluationWorker(jobs, coach, true, pool);
        jobs.submit(owner, id, answer);
        for (int i = 0; i < 4; i++) {
            UUID event = jobs.due().get(0);
            limited.evaluate(event);
            assertThat(countJobs("QUEUED", 0)).isOne();
            assertThat(jobs.due()).isEmpty();
            makeDue();
            assertThat(jobs.due()).doesNotContain(event);
        }
        var old = jobs.claim(jobs.due().get(0));
        jobs.fail(old.eventId(), true);
        makeDue();
        var deferred = jobs.due().get(0);
        limited.evaluate(deferred);
        assertThat(countJobs("RETRYING", 1)).isOne();
        makeDue();
        var replacement = jobs.claim(jobs.due().get(0));
        jobs.defer(deferred, 60);
        assertThat(countJobs("PROCESSING", 2)).isOne();
        jobs.complete(replacement, new Feedback("Completed", List.of(), List.of(), 8.0));
        assertThat(countJobs("COMPLETED", 2)).isOne();
        assertThat(session().turns().get(1).answer()).isEqualTo(answer.text());
    }

    @Test
    void providerQuotaCountsAsAnAttemptAndHonorsLongerRetryAfter() {
        var coach = mock(InterviewCoach.class);
        when(coach.feedback(any(), any())).thenThrow(
                ProviderBusyException.upstream(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS, 120));
        var limited = new EvaluationWorker(jobs, coach, true, pool);
        jobs.submit(owner, id, answer);
        var earliest = java.time.OffsetDateTime.now().plusSeconds(119);
        limited.evaluate(jobs.due().get(0));
        assertThat(countJobs("RETRYING", 1)).isOne();
        assertThat(db.queryForObject("SELECT due_at FROM evaluation_jobs WHERE interview_id = ?",
                java.time.OffsetDateTime.class, id)).isAfter(earliest);
        for (int i = 0; i < 2; i++) {
            makeDue();
            limited.evaluate(jobs.due().get(0));
        }
        assertThat(countJobs("FAILED", 3)).isOne();
        assertThat(session().turns().get(1).answer()).isEqualTo(answer.text());
    }

    @Test
    void timeoutExhaustionStopsPollingUntilExplicitRetry() {
        var coach = mock(InterviewCoach.class);
        when(coach.feedback(any(), any())).thenThrow(new RuntimeException("timeout"));
        var failing = new EvaluationWorker(jobs, coach, true, pool);
        jobs.submit(owner, id, answer);
        for (int i = 1; i <= 3; i++) {
            makeDue();
            failing.poll();
            int attempt = i;
            await().untilAsserted(() -> {
                assertThat(db.queryForObject("SELECT attempts FROM evaluation_jobs WHERE interview_id = ?",
                        Integer.class, id)).isEqualTo(attempt);
                assertThat(jobs.status(owner, id).evaluation()).isEqualTo(
                        attempt == 3 ? Evaluation.FAILED : Evaluation.RETRYING);
            });
        }
        verify(coach, times(3)).feedback(any(), any());
        assertThat(jobs.submit(owner, id, answer).evaluation()).isEqualTo(Evaluation.FAILED);
        assertThat(jobs.due()).isEmpty();
        assertThat(jobs.submit(owner, id, null).evaluation()).isEqualTo(Evaluation.QUEUED);
        worker.evaluate(jobs.due().get(0));
        assertThat(session().turns().get(1).answer()).isEqualTo(answer.text());
        assertThat(session().scored()).isTrue();
    }

    @Test
    void rescoringALegacyReportPreservesExistingFeedback() {
        var row = interviews.findById(id).orElseThrow();
        var session = session();
        var existing = new Feedback("Existing summary",
                List.of(new FeedbackItem(1, "Original strength", "Original suggestion", null)),
                List.of("Original next step"), null);
        var answered = List.of(session.turns().get(0), session.turns().get(1).answered(answer.text()));
        row.update(session.withProgress(answered, existing), json);
        interviews.saveAndFlush(row);
        var before = interviews.findById(id).orElseThrow();
        assertThat(before.status).isEqualTo("COMPLETED");
        assertThat(before.overallScore).isNull();
        assertThat(before.completedAt).isNotNull();
        assertThat(jobs.submit(owner, id, null).feedback()).isEqualTo(existing);
        worker.evaluate(jobs.due().get(0));
        var scored = session().feedback();
        assertThat(scored.summary()).isEqualTo(existing.summary());
        assertThat(scored.questions().get(0).strength()).isEqualTo("Original strength");
        assertThat(scored.overallScore()).isBetween(0.0, 10.0);
        var after = interviews.findById(id).orElseThrow();
        assertThat(after.completedAt).isEqualTo(before.completedAt);
        assertThat(after.overallScore.doubleValue()).isEqualTo(scored.overallScore());
    }

    @Test
    void freshWorkerResumesQueuedWorkAndIgnoresFutureRetries() {
        jobs.submit(owner, id, answer);
        var event = jobs.due().get(0);
        assertThat(jobs.claim(event)).isNotNull();
        jobs.fail(event, true);
        db.update("UPDATE evaluation_jobs SET due_at = ? WHERE interview_id = ?",
                java.time.OffsetDateTime.now().plusHours(1), id);
        var resumed = new EvaluationWorker(jobs, mock(InterviewCoach.class), true, pool);
        resumed.poll();
        assertThat(jobs.status(owner, id).evaluation()).isEqualTo(Evaluation.RETRYING);
        assertThat(jobs.due()).isEmpty();
        makeDue();
        worker.evaluate(jobs.due().get(0));
        assertThat(session().scored()).isTrue();
    }

    @Test
    void competingWorkersCanOnlyClaimTheSameAttemptOnce() {
        jobs.submit(owner, id, answer);
        var event = jobs.due().get(0);
        var first = CompletableFuture.supplyAsync(() -> jobs.claim(event));
        var second = jobs.claim(event);
        var claimed = first.join();
        assertThat((claimed == null) != (second == null)).isTrue();
        assertThat(jobs.due()).isEmpty();
        assertThat(db.queryForObject("SELECT attempts FROM evaluation_jobs WHERE interview_id = ?",
                Integer.class, id)).isOne();
        jobs.complete(claimed == null ? second : claimed, new Feedback("Result", List.of(), List.of(), 7.0));
        assertThat(session().feedback().overallScore()).isEqualTo(7.0);
    }

    @Test
    void deletionCancelsOutstandingWork() {
        jobs.submit(owner, id, answer);
        var event = jobs.due().get(0);
        interviews.deleteById(id);
        assertThat(jobs.claim(event)).isNull();
        assertThat(jobs.due()).isEmpty();
    }

    private Session session() {
        return json.readValue(interviews.findById(id).orElseThrow().payload, Session.class);
    }

    private void makeDue() {
        db.update("UPDATE evaluation_jobs SET due_at = CURRENT_TIMESTAMP WHERE interview_id = ?", id);
    }
}
