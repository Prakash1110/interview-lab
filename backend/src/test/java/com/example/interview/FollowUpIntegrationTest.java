package com.example.interview;

import static com.example.interview.InterviewData.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import java.security.Principal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:followuptest;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa", "spring.datasource.password=",
        "interview.gemini.key=", "interview.openai.key=",
        "interview.evaluation.enabled=false"
})
class FollowUpIntegrationTest {
    @Autowired InterviewController controller;
    @Autowired InterviewRepository interviews;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    @MockitoBean InterviewCoach coach;
    @MockitoBean AiAccess access;

    private final UUID owner = UUID.randomUUID();
    private final Principal user = owner::toString;
    private final Question question = new Question("SQL", "How did you reserve stock?", "", "", "Explain atomicity.");
    private final Answer answer = new Answer(UUID.randomUUID(), "I used a conditional update.");
    private final FollowUpRetry retry = new FollowUpRetry(answer.turnId());
    private final CountDownLatch started = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private UUID id;

    @BeforeEach
    void setUp() {
        db.update("INSERT INTO app_users (id, email, password_hash) VALUES (?, ?, ?)",
                owner, owner + "@example.test", "unused");
        var setup = new Setup("Java", "Implement REST APIs using Spring Boot.", "I wrote tests for transaction isolation.",
                Focus.TECHNICAL, 3);
        var plan = List.of(question, new Question("Java", "Why Java?", "", "", "Explain"),
                new Question("REST", "How do clients retry?", "", "", "Explain"));
        var turn = new Turn(answer.turnId(), 1, false, question.skill(), question.question(), null);
        var session = new Session(setup, Mode.GEMINI, plan, List.of(turn), null, null);
        id = interviews.saveAndFlush(new InterviewRow(owner, session, json)).id;
    }

    @Test
    void answerIsDurableWhileGeneratingAndConcurrentReplaysSpendNoExtraQuota() throws Exception {
        when(coach.followUp(any(), any(), any(), any())).thenAnswer(call -> delayedQuestion());
        var result = whileGenerating(() -> controller.answer(user, id, answer), () -> {
            var saved = controller.get(user, id);
            assertThat(saved.followUpStatus()).isEqualTo(FollowUpStatus.PROCESSING);
            assertThat(saved.turns()).hasSize(1);
            assertThat(saved.turns().get(0).answer()).isEqualTo(answer.text());
            var duplicate = controller.answer(user, id, answer);
            assertThat(duplicate.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
            assertThat(duplicate.getBody()).isEqualTo(saved);
            assertThat(controller.retryFollowUp(user, id, retry).getBody()).isEqualTo(saved);
        });
        assertThat(result.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertDelivered("How did you test that update?");
        assertThat(controller.answer(user, id, answer).getBody()).isEqualTo(result.getBody());
        verify(coach).followUp(Mode.GEMINI, Focus.TECHNICAL, question, answer.text());
        verify(access).check(owner);
    }

    @Test
    void refusedFollowUpKeepsTheMainAnswerAndReturnsARetryHint() {
        var busy = ProviderBusyException.local(HttpStatus.TOO_MANY_REQUESTS, "AI busy.", 23);
        when(coach.followUp(any(), any(), any(), any())).thenThrow(busy).thenReturn("Try again?");
        assertThatThrownBy(() -> controller.answer(user, id, answer)).isSameAs(busy);
        var saved = controller.get(user, id);
        assertThat(saved.followUpStatus()).isEqualTo(FollowUpStatus.FAILED);
        assertThat(saved.turns().get(0).answer()).isEqualTo(answer.text());
        assertThat(controller.answer(user, id, answer).getBody()).isEqualTo(saved);
        verify(coach).followUp(any(), any(), any(), any());
        controller.retryFollowUp(user, id, retry);
        assertDelivered("Try again?");
    }

    @Test
    void timeoutKeepsTheAnswerAndOnlyExplicitRetryCanRestartTheCall() throws Exception {
        when(coach.followUp(any(), any(), any(), any()))
                .thenThrow(new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT))
                .thenAnswer(call -> delayedQuestion());
        var failed = controller.answer(user, id, answer);
        assertThat(failed.getStatusCode()).isEqualTo(HttpStatus.OK);
        var saved = controller.get(user, id);
        assertThat(saved.followUpStatus()).isEqualTo(FollowUpStatus.FAILED);
        assertThat(saved.turns().get(0).answer()).isEqualTo(answer.text());
        assertThat(controller.answer(user, id, answer).getBody()).isEqualTo(saved);
        verify(access).check(owner);

        var recovered = whileGenerating(() -> controller.retryFollowUp(user, id, retry), () -> {
            var repeated = controller.retryFollowUp(user, id, retry);
            assertThat(repeated.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
            assertThat(repeated.getBody().followUpStatus()).isEqualTo(FollowUpStatus.PROCESSING);
        });
        assertDelivered("How did you test that update?");
        assertThat(controller.retryFollowUp(user, id, retry).getBody()).isEqualTo(recovered.getBody());
        verify(coach, times(2)).followUp(Mode.GEMINI, Focus.TECHNICAL, question, answer.text());
        verify(access, times(2)).check(owner);
    }

    @Test
    void lateProviderResponseCannotOverwriteTheResultOfAReplacementClaim() throws Exception {
        when(coach.followUp(any(), any(), any(), any()))
                .thenAnswer(call -> delayedQuestion()).thenReturn("Which race condition did you prevent?");
        whileGenerating(() -> controller.answer(user, id, answer), () -> {
            assertThat(db.update("UPDATE follow_up_jobs SET lease_until = ? WHERE interview_id = ? AND turn_id = ?",
                    OffsetDateTime.now().minusMinutes(1), id, answer.turnId())).isOne();
            assertThat(controller.get(user, id).followUpStatus()).isEqualTo(FollowUpStatus.FAILED);
            controller.retryFollowUp(user, id, retry);
            assertDelivered("Which race condition did you prevent?");
        });
        assertDelivered("Which race condition did you prevent?");
    }

    @Test
    void onlyTheOwnerCanRetryAndReplayingDifferentTextCannotReplaceTheSavedAnswer() {
        when(coach.followUp(any(), any(), any(), any())).thenThrow(new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT));
        controller.answer(user, id, answer);
        Principal other = UUID.randomUUID()::toString;
        assertThatThrownBy(() -> controller.retryFollowUp(other, id, retry))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        assertThatThrownBy(() -> controller.answer(user, id, new Answer(answer.turnId(), "Different answer")))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        assertThat(controller.get(user, id).turns().get(0).answer()).isEqualTo(answer.text());
        verify(coach).followUp(Mode.GEMINI, Focus.TECHNICAL, question, answer.text());
        verify(access).check(owner);
    }

    @Test
    void quotaRejectionKeepsTheAnswerAndAllowsRetryWithoutResubmittingText() {
        doThrow(new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS)).doNothing().when(access).check(owner);
        assertThatThrownBy(() -> controller.answer(user, id, answer)).isInstanceOfSatisfying(
                ResponseStatusException.class, problem -> assertThat(problem.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS));
        var saved = controller.get(user, id);
        assertThat(saved.followUpStatus()).isEqualTo(FollowUpStatus.FAILED);
        assertThat(saved.turns().get(0).answer()).isEqualTo(answer.text());
        verifyNoInteractions(coach);
        when(coach.followUp(any(), any(), any(), any())).thenReturn("What happens on contention?");
        controller.retryFollowUp(user, id, retry);
        assertDelivered("What happens on contention?");
    }

    @Test
    void aRejectedJobInsertRollsBackTheAnswerBeforeCallingTheProvider() {
        db.update("""
                INSERT INTO follow_up_jobs (interview_id, turn_id, claim_id, state)
                VALUES (?, ?, ?, 'FAILED')
                """, id, answer.turnId(), UUID.randomUUID());
        assertThatThrownBy(() -> controller.answer(user, id, answer)).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(controller.get(user, id).turns().get(0).answer()).isNull();
        verifyNoInteractions(coach, access);
    }

    private void assertDelivered(String expected) {
        var saved = controller.get(user, id);
        assertThat(saved.followUpStatus()).isNull();
        assertThat(saved.turns()).hasSize(2);
        assertThat(saved.turns().get(0).answer()).isEqualTo(answer.text());
        assertThat(saved.turns().get(1).followUp()).isTrue();
        assertThat(saved.turns().get(1).question()).isEqualTo(expected);
        assertThat(db.queryForObject("SELECT state FROM follow_up_jobs WHERE interview_id = ? AND turn_id = ?",
                String.class, id, answer.turnId())).isEqualTo("COMPLETED");
    }

    private String delayedQuestion() throws InterruptedException {
        started.countDown();
        assertThat(release.await(15, TimeUnit.SECONDS)).as("provider release").isTrue();
        return "How did you test that update?";
    }

    private ResponseEntity<Details> whileGenerating(Supplier<ResponseEntity<Details>> request, Runnable checks)
            throws Exception {
        var inFlight = CompletableFuture.supplyAsync(request);
        try {
            assertThat(started.await(10, TimeUnit.SECONDS)).as("provider started").isTrue();
            checks.run();
        } finally {
            release.countDown();
            inFlight.get(10, TimeUnit.SECONDS);
        }
        return inFlight.join();
    }
}
