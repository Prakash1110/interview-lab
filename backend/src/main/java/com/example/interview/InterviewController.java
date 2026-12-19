package com.example.interview;

import static com.example.interview.InterviewData.*;

import jakarta.validation.Valid;
import java.security.Principal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

@RestController
@RequestMapping("/api")
class InterviewController {
    private final InterviewRepository interviews;
    private final InterviewReports reports;
    private final InterviewCoach coach;
    private final SystemDesignPractice systemDesign;
    private final ObjectMapper json;
    private final EvaluationJobs evaluations;
    private final AiAccess access;
    private final FollowUpService followUps;

    InterviewController(InterviewRepository interviews, InterviewCoach coach, SystemDesignPractice systemDesign,
            ObjectMapper json, EvaluationJobs evaluations, AiAccess access,
            FollowUpService followUps, InterviewReports reports) {
        this.reports = reports;
        this.interviews = interviews;
        this.coach = coach;
        this.systemDesign = systemDesign;
        this.json = json;
        this.evaluations = evaluations;
        this.access = access;
        this.followUps = followUps;
    }

    @GetMapping("/status")
    Map<String, String> status() {
        return Map.of("mode", coach.mode().name(), "evaluationTransport", "DATABASE", "aiStorage", "LOCAL");
    }

    @PostMapping("/interviews")
    @ResponseStatus(HttpStatus.CREATED)
    Details create(Principal user, @Valid @RequestBody Setup setup) {
        if (!Set.of(3, 5, 7).contains(setup.questionCount())
                || setup.resume().strip().length() < 30 || setup.jobDescription().strip().length() < 30) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose 3, 5, or 7 questions and enter at least 30 characters per document.");
        }
        var cleanSetup = new Setup(setup.role().strip(), setup.jobDescription().strip(),
                setup.resume().strip(), setup.focus(), setup.questionCount());
        access.check(accountId(user));
        Mode mode = coach.mode();
        List<Question> plan = coach.plan(cleanSetup, mode);
        return createSession(user, new Session(cleanSetup, mode, plan, List.of(begin(plan, 1)), null, null));
    }

    @PostMapping("/system-design")
    @ResponseStatus(HttpStatus.CREATED)
    Details createSystemDesign(Principal user, @Valid @RequestBody DesignSetup setup) {
        access.check(accountId(user));
        Mode mode = coach.mode();
        var practice = systemDesign.prepare(setup.difficulty(), mode);
        var plan = practice.plan();
        return createSession(user, new Session(null, mode, plan, List.of(begin(plan, 1)), null, practice.design()));
    }

    private Details createSession(Principal user, Session session) {
        var row = interviews.saveAndFlush(new InterviewRow(accountId(user), session, json));
        return Details.of(row.id, session, null);
    }

    @GetMapping("/interviews")
    List<History> history(Principal user, @RequestParam(defaultValue = "0") int page) {
        if (page < 0 || page > Integer.MAX_VALUE / InterviewReports.PAGE_SIZE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid history page.");
        }
        return reports.history(accountId(user), page);
    }

    @GetMapping("/interviews/{id}")
    Details get(Principal user, @PathVariable UUID id) {
        var row = find(id, user);
        return details(user, row, read(row));
    }

    @GetMapping("/interviews/{id}/evaluation")
    EvaluationJobs.Status evaluation(Principal user, @PathVariable UUID id) {
        var status = evaluations.status(accountId(user), id);
        // Scored interviews created before V4 do not have an evaluation job.
        if (status.evaluation() == null && read(find(id, user)).scored()) {
            return new EvaluationJobs.Status(Evaluation.COMPLETED);
        }
        return status;
    }

    record Materials(String role, String resume, String jobDescription) {}

    @GetMapping("/interviews/{id}/materials")
    Materials materials(Principal user, @PathVariable UUID id) {
        var session = read(find(id, user));
        var setup = session.setup();
        if (session.design() != null || setup == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "This interview has no mock interview materials.");
        }
        return new Materials(setup.role(), setup.resume(), setup.jobDescription());
    }

    @DeleteMapping("/interviews/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(Principal user, @PathVariable UUID id) {
        interviews.delete(find(id, user));
    }

    @PostMapping("/interviews/{id}/answers")
    ResponseEntity<Details> answer(Principal user, @PathVariable UUID id,
            @Valid @RequestBody Answer answer) {
        var row = find(id, user);
        var session = read(row);
        String text = answer.text().strip();
        for (var turn : session.turns()) {
            if (turn.id().equals(answer.turnId()) && text.equals(turn.answer())) {
                return session.isFinal(turn)
                        ? response(evaluations.submit(accountId(user), id, answer))
                        : response(details(user, row, session));
            }
        }
        var turns = new ArrayList<>(session.turns());
        var current = turns.get(turns.size() - 1);
        if (!current.id().equals(answer.turnId()) || current.answer() != null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This question has already changed. Reopen the session to continue.");
        }
        if (session.isFinal(current)) return response(evaluations.submit(accountId(user), id, answer));
        if (session.design() == null && !current.followUp()) {
            followUps.submit(accountId(user), id, answer);
            return response(get(user, id));
        }
        turns.set(turns.size() - 1, current.answered(text));
        turns.add(begin(session.plan(), current.number() + 1));
        var next = session.withProgress(turns, null);
        row.update(next, json);
        interviews.saveAndFlush(row);
        return response(Details.of(id, next, null));
    }

    @PostMapping("/interviews/{id}/follow-up")
    ResponseEntity<Details> retryFollowUp(Principal user, @PathVariable UUID id,
            @Valid @RequestBody FollowUpRetry retry) {
        followUps.retry(accountId(user), id, retry.turnId());
        return response(get(user, id));
    }

    @PostMapping("/interviews/{id}/score")
    ResponseEntity<Details> score(Principal user, @PathVariable UUID id) {
        var row = find(id, user);
        var session = read(row);
        var state = evaluations.status(accountId(user), id).evaluation();
        if (!session.scored() && (state == null || state == Evaluation.FAILED)) {
            access.check(accountId(user));
        }
        return response(evaluations.submit(accountId(user), id, null));
    }

    private static ResponseEntity<Details> response(Details details) {
        return ResponseEntity.status(details.pending() ? HttpStatus.ACCEPTED : HttpStatus.OK).body(details);
    }

    @ExceptionHandler(OptimisticLockingFailureException.class)
    ProblemDetail concurrentUpdate() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, "The session changed in another request. Reopen it to continue.");
    }

    private static UUID accountId(Principal user) {
        return UUID.fromString(user.getName());
    }

    private InterviewRow find(UUID id, Principal user) {
        return interviews.findByIdAndAccountId(id, accountId(user))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Interview not found."));
    }

    private Session read(InterviewRow row) {
        return json.readValue(row.payload, Session.class);
    }

    private static Turn begin(List<Question> plan, int number) {
        var question = plan.get(number - 1);
        return Turn.start(number, false, question.skill(), question.question());
    }

    private Details details(Principal user, InterviewRow row, Session session) {
        if (session.awaitingFollowUp()) {
            var current = session.turns().get(session.turns().size() - 1);
            var status = followUps.status(row.id, current.id());
            if (status != null) return Details.of(row.id, session, null, status);
            // The follow-up may have committed between reading the session and checking its claim.
            session = read(find(row.id, user));
        }
        if (session.scored()) return Details.of(row.id, session, Evaluation.COMPLETED);
        var state = evaluations.status(accountId(user), row.id).evaluation();
        if (state == Evaluation.COMPLETED) session = read(find(row.id, user));
        return Details.of(row.id, session, state);
    }
}
