"use client";

import { AlertCircle, Clock3, LoaderCircle } from "lucide-react";
import { useEffect, useState, type Dispatch, type SetStateAction } from "react";
import { accountRequest, type Viewer } from "./auth";
import { ApiError, type Evaluation, type Interview } from "./client";

const progress = {
  QUEUED: "Feedback queued",
  PROCESSING: "Scoring answers",
  RETRYING: "Retrying feedback",
};

export function isEvaluating(state: Interview["evaluation"]): state is keyof typeof progress {
  return state === "QUEUED" || state === "PROCESSING" || state === "RETRYING";
}

export function historyStatus(state: Interview["evaluation"]) {
  if (isEvaluating(state)) return progress[state];
  if (state === "FAILED") return "Scoring failed";
  return undefined;
}

type StatusProps = {
  interview: Interview;
  viewer: Viewer;
  setSession: Dispatch<SetStateAction<Interview | undefined>>;
  busy: boolean;
};

function useInterviewStatus({ interview, viewer, setSession }: StatusProps) {
  const [state, setState] = useState(interview.evaluation);
  const [pause, setPause] = useState("");
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    const waitingForQuestion = interview.followUpStatus === "PROCESSING";
    if (pause || (!waitingForQuestion && !isEvaluating(interview.evaluation))) return;
    const path = "/interviews/" + interview.id;
    let disposed = false;
    let inFlight: AbortController | undefined;
    let timer: number;
    let checks = 0;
    let failures = 0;

    // Schedule only after the previous check settles. Never resubmit an answer or score from a poll.
    async function check() {
      if (disposed || document.hidden || inFlight) return;
      const controller = new AbortController();
      inFlight = controller;
      const signal = controller.signal;
      const timeout = window.setTimeout(() => controller.abort(), 12_000);
      try {
        if (waitingForQuestion) {
          const result = await accountRequest<Interview>(viewer, path, { signal });
          if (disposed) return;
          if (result.followUpStatus !== "PROCESSING" || result.turns.at(-1)?.id !== interview.turns.at(-1)?.id) {
            setSession(current => current === interview ? result : current);
            return;
          }
        } else {
          const { evaluation } = await accountRequest<{ evaluation: Evaluation | null }>(
            viewer, path + "/evaluation", { signal },
          );
          if (disposed) return;
          if (!isEvaluating(evaluation)) {
            const result = evaluation === "FAILED" ? { ...interview, evaluation }
              : await accountRequest<Interview>(viewer, path, { signal });
            if (!disposed) setSession(current => current === interview ? result : current);
            return;
          }
          setState(evaluation);
        }
        failures = 0;
      } catch (problem) {
        if (disposed) return;
        if (++failures >= 4 || (problem instanceof ApiError && [401, 403, 404].includes(problem.status))) {
          setPause("Couldn’t reach this interview. Check again or return to Session history.");
          return;
        }
      } finally {
        window.clearTimeout(timeout);
        inFlight = undefined;
      }
      if (++checks >= 45) {
        setPause("This is taking longer than usual. Check again here or from Session history.");
        return;
      }
      timer = window.setTimeout(check, Math.min(1000 * (checks + 1), 8000));
    }

    function visibilityChanged() {
      window.clearTimeout(timer);
      if (!document.hidden) void check();
    }

    timer = window.setTimeout(check, attempt ? 0 : 1000);
    document.addEventListener("visibilitychange", visibilityChanged);
    return () => {
      disposed = true;
      inFlight?.abort();
      window.clearTimeout(timer);
      document.removeEventListener("visibilitychange", visibilityChanged);
    };
  }, [viewer, interview, setSession, attempt, pause]);

  function resumeChecks() {
    setPause("");
    setAttempt(value => value + 1);
  }

  return { state, pause, resumeChecks };
}

export function FollowUpPanel(props: StatusProps & { onRetry: () => void }) {
  const { interview, busy, onRetry } = props;
  const { pause, resumeChecks } = useInterviewStatus(props);
  const failed = interview.followUpStatus === "FAILED";
  const heading = pause ? "Status checks paused" : failed ? "Follow-up unavailable" : "Preparing your follow-up";
  const Icon = failed || pause ? AlertCircle : LoaderCircle;
  return <div className="evaluation">
    <div role="status" aria-atomic="true">
      <h2><Icon size={19} className={failed || pause ? "" : "evaluation-spinner"} aria-hidden="true" />{heading}</h2>
      <p>Your answer is saved. {pause || (failed
        ? "Retry the follow-up when you’re ready. You can also resume from Session history."
        : "The next question will appear here automatically. You can also return later from Session history.")}</p>
    </div>
    {pause ? <button type="button" className="primary" disabled={busy} onClick={resumeChecks}>Check status</button>
      : failed && <button type="button" className="primary" disabled={busy} onClick={onRetry}>
        {busy ? "Requesting follow-up…" : "Retry follow-up"}
      </button>}
  </div>;
}

export function EvaluationPanel(props: StatusProps & { onScore: () => void }) {
  const { interview, onScore, busy } = props;
  const { state, pause, resumeChecks } = useInterviewStatus(props);
  const priorReport = !!interview.feedback;
  const pending = isEvaluating(state);
  const failed = state === "FAILED";
  const Heading = priorReport ? "h3" : "h2";
  const title = pause ? "Status checks paused" : failed ? "Scoring failed" : pending ? progress[state]
    : priorReport ? "Score this report" : "Feedback pending";
  const description = pause || (failed ? "Your answers are saved. Try scoring them again when you’re ready."
    : pending ? "Your answers are saved. Feedback will appear here automatically. You can also return later from Session history."
    : priorReport ? "Use your saved answers to add scores to this report."
    : "Your answers are saved. Generate feedback to see your scores and practice suggestions.");
  const Icon = pause || failed ? AlertCircle : pending ? LoaderCircle : Clock3;

  return <div className={priorReport ? "evaluation evaluation-inline" : "evaluation"}>
    <div role="status" aria-atomic="true">
      <Heading><Icon size={19} className={pending && !pause ? "evaluation-spinner" : ""} aria-hidden="true" />{title}</Heading>
      <p>{description}</p>
    </div>
    {pause ? <button type="button" className="primary" disabled={busy}
      onClick={resumeChecks}>Check status</button>
      : !pending && <button type="button" className="primary" disabled={busy} onClick={onScore}>
        {busy ? "Requesting feedback…" : failed ? (priorReport ? "Retry scoring" : "Retry feedback")
          : priorReport ? "Score saved answers" : "Generate feedback"}
      </button>}
  </div>;
}
