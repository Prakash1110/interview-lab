package com.example.interview;

import static com.example.interview.InterviewData.*;

import jakarta.validation.Valid;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

@RestController
@RequestMapping("/api")
class InterviewController {
    private final InterviewRepository interviews;
    private final InterviewCoach coach;
    private final SystemDesignPractice systemDesign;
    private final ObjectMapper json;

    InterviewController(InterviewRepository interviews, InterviewCoach coach, SystemDesignPractice systemDesign,
            ObjectMapper json) {
        this.interviews = interviews;
        this.coach = coach;
        this.systemDesign = systemDesign;
        this.json = json;
    }

    @GetMapping("/status")
    Map<String, Mode> status() {
        return Map.of("mode", coach.mode());
    }

    @PostMapping("/interviews")
    @ResponseStatus(HttpStatus.CREATED)
    Details create(@RequestHeader("X-Workspace-Key") UUID workspace, @Valid @RequestBody Setup setup) {
        if (!Set.of(3, 5, 7).contains(setup.questionCount())
                || setup.resume().strip().length() < 30 || setup.jobDescription().strip().length() < 30) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose 3, 5, or 7 questions and enter at least 30 characters per document.");
        }
        var cleanSetup = new Setup(setup.role().strip(), setup.jobDescription().strip(),
                setup.resume().strip(), setup.focus(), setup.questionCount());
        Mode mode = coach.mode();
        List<Question> plan = coach.plan(cleanSetup, mode);
        return createSession(workspace, new Session(cleanSetup, mode, plan, List.of(begin(plan, 1)), null, null));
    }

    @PostMapping("/system-design")
    @ResponseStatus(HttpStatus.CREATED)
    Details createSystemDesign(@RequestHeader("X-Workspace-Key") UUID workspace, @Valid @RequestBody DesignSetup setup) {
        Mode mode = coach.mode();
        var practice = systemDesign.prepare(setup.difficulty(), mode);
        var plan = practice.plan();
        return createSession(workspace, new Session(null, mode, plan, List.of(begin(plan, 1)), null, practice.design()));
    }

    private Details createSession(UUID workspace, Session session) {
        var row = interviews.saveAndFlush(new InterviewRow(workspace, json.writeValueAsString(session)));
        return details(row, session);
    }

    @GetMapping("/interviews")
    List<History> history(@RequestHeader("X-Workspace-Key") UUID workspace) {
        return interviews.findByWorkspaceOrderByUpdatedAtDesc(workspace, PageRequest.of(0, 30)).stream()
                .map(row -> {
                    var session = read(row);
                    int answered = (int) session.turns().stream()
                            .filter(turn -> !turn.followUp() && turn.answer() != null).count();
                    return new History(row.id, session.title(), session.mode(), answered,
                            session.plan().size(), session.feedback() != null, row.updatedAt,
                            session.design() == null ? null : session.design().difficulty());
                }).toList();
    }

    @GetMapping("/interviews/{id}")
    Details get(@RequestHeader("X-Workspace-Key") UUID workspace, @PathVariable UUID id) {
        var row = find(id, workspace);
        return details(row, read(row));
    }

    @DeleteMapping("/interviews/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@RequestHeader("X-Workspace-Key") UUID workspace, @PathVariable UUID id) {
        interviews.delete(find(id, workspace));
    }

    @PostMapping("/interviews/{id}/answers")
    Details answer(@RequestHeader("X-Workspace-Key") UUID workspace, @PathVariable UUID id,
            @Valid @RequestBody Answer answer) {
        var row = find(id, workspace);
        var session = read(row);
        String text = answer.text().strip();
        for (var turn : session.turns()) {
            if (turn.id().equals(answer.turnId()) && text.equals(turn.answer())) {
                return session.feedback() == null && isFinalTurn(session, turn)
                        ? score(workspace, id) : details(row, session);
            }
        }
        var turns = new ArrayList<>(session.turns());
        var current = turns.get(turns.size() - 1);
        if (!current.id().equals(answer.turnId()) || current.answer() != null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This question has already changed. Reopen the session to continue.");
        }
        turns.set(turns.size() - 1, current.answered(text));
        boolean finalAnswer = isFinalTurn(session, current);
        if (session.design() == null && !current.followUp()) {
            var question = session.plan().get(current.number() - 1);
            String followUp = coach.followUp(session.mode(), session.setup().focus(), question, text);
            turns.add(Turn.start(current.number(), true, current.skill(), followUp));
        } else if (!finalAnswer) {
            turns.add(begin(session.plan(), current.number() + 1));
        }
        // Keep the final answer available if the provider cannot return feedback.
        var saved = save(row, session.withProgress(turns, null));
        return finalAnswer ? score(workspace, id) : saved;
    }

    @PostMapping("/interviews/{id}/score")
    Details score(@RequestHeader("X-Workspace-Key") UUID workspace, @PathVariable UUID id) {
        var row = find(id, workspace);
        var session = read(row);
        Feedback feedback;
        if (session.feedback() == null) {
            var last = session.turns().get(session.turns().size() - 1);
            if (!isFinalTurn(session, last) || last.answer() == null) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Complete the interview before scoring it.");
            }
            feedback = coach.feedback(session, session.turns());
        } else {
            if (session.feedback().overallScore() != null) {
                return details(row, session);
            }
            feedback = coach.scoreCompleted(session);
        }
        return save(row, session.withProgress(session.turns(), feedback));
    }

    private static boolean isFinalTurn(Session session, Turn turn) {
        return turn.number() == session.plan().size() && (session.design() != null || turn.followUp());
    }

    private Details save(InterviewRow row, Session session) {
        row.update(json.writeValueAsString(session));
        return details(interviews.saveAndFlush(row), session);
    }

    @ExceptionHandler(OptimisticLockingFailureException.class)
    ProblemDetail concurrentUpdate() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, "The session changed in another request. Reopen it to continue.");
    }

    private InterviewRow find(UUID id, UUID workspace) {
        return interviews.findByIdAndWorkspace(id, workspace)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Interview not found."));
    }

    private Session read(InterviewRow row) {
        return json.readValue(row.payload, Session.class);
    }

    private static Turn begin(List<Question> plan, int number) {
        var question = plan.get(number - 1);
        return Turn.start(number, false, question.skill(), question.question());
    }

    private static Details details(InterviewRow row, Session session) {
        return new Details(row.id, session.title(), session.mode(),
                session.plan().size(), session.turns(), session.feedback(), session.design());
    }
}
