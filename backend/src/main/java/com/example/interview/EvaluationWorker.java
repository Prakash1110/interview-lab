package com.example.interview;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;

@Service
class EvaluationWorker {
    private static final Logger log = LoggerFactory.getLogger(EvaluationWorker.class);
    private final EvaluationJobs jobs;
    private final InterviewCoach coach;
    private final boolean enabled;
    private final ThreadPoolTaskExecutor pool;
    private final Set<UUID> dispatched = ConcurrentHashMap.newKeySet();

    EvaluationWorker(EvaluationJobs jobs, InterviewCoach coach,
            @Value("${interview.evaluation.enabled:true}") boolean enabled,
            @Qualifier("feedbackExecutor") ThreadPoolTaskExecutor pool) {
        this.jobs = jobs;
        this.coach = coach;
        this.enabled = enabled;
        this.pool = pool;
    }

    @Scheduled(fixedDelayString = "${interview.evaluation.poll-ms:1000}")
    void poll() {
        if (!enabled) return;
        for (var id : jobs.expired()) jobs.fail(id, true);
        if (pool.getQueueSize() >= pool.getQueueCapacity()) return;
        for (var id : jobs.due()) {
            // Repeated polls can see a job until its thread claims it in the database.
            if (!dispatched.add(id)) continue;
            try {
                pool.execute(() -> runJob(id));
            } catch (TaskRejectedException fullOrClosing) {
                dispatched.remove(id);
                return; // Still due in PostgreSQL. Never fall back to scoring on the scheduler.
            }
            if (pool.getQueueSize() >= pool.getQueueCapacity()) break;
        }
    }

    private void runJob(UUID id) {
        try {
            // Start the lease only when a worker is ready to make the provider call.
            evaluate(id);
        } catch (RuntimeException failure) {
            // A failed claim stays due. A failed commit is recovered when the lease expires.
            log.error("Evaluation {} could not be processed ({})", id, failure.getClass().getSimpleName());
        } finally {
            dispatched.remove(id);
        }
    }

    void evaluate(UUID eventId) {
        var work = jobs.claim(eventId);
        if (work == null) return; // Already claimed, superseded or deleted.
        var session = work.session();
        InterviewData.Feedback feedback;
        try {
            // Keep provider calls outside both database transactions.
            feedback = session.feedback() == null
                    ? coach.feedback(session, session.turns()) : coach.scoreCompleted(session);
        } catch (ProviderBusyException busy) {
            if (busy.contacted()) {
                jobs.fail(eventId, true, busy.retrySeconds());
            } else {
                jobs.defer(eventId, busy.retrySeconds());
            }
            return;
        } catch (RuntimeException failure) {
            log.warn("Evaluation {} failed ({})", eventId, failure.getClass().getSimpleName());
            jobs.fail(eventId, !(failure instanceof ProviderConfigurationException));
            return;
        }
        jobs.complete(work, feedback);
    }
}
