import { CircleCheck, FileSearch, Lightbulb, LoaderCircle, PencilLine, ScanSearch, Search } from "lucide-react";
import { useEffect, useMemo, useRef, useState } from "react";
import { ApiError } from "./client";
import styles from "./resume-match.module.css";

type Materials = { role: string; resume: string; jobDescription: string };
type Match = {
  score: number;
  summary: string;
  strengths: string[];
  gaps: string[];
  suggestions: string[];
  demo: boolean;
};
type Props = Materials & {
  api: <T>(path: string, init?: RequestInit) => Promise<T>;
  disabled: boolean;
};

function validate({ role, resume, jobDescription }: Materials) {
  if (!role || role.length > 100) return "Enter a target role of up to 100 characters in Session settings.";
  if (resume.length < 30 || jobDescription.length < 30) {
    return "Add at least 30 characters each for the résumé and job description.";
  }
  if (resume.length > 16000 || jobDescription.length > 16000) return "Shorten each document to 16,000 characters or fewer.";
}

export function ResumeMatch({ role, resume, jobDescription, api, disabled }: Props) {
  const input = useMemo(() => ({
    role: role.trim(), resume: resume.trim(), jobDescription: jobDescription.trim(),
  }), [role, resume, jobDescription]);
  const [request, setRequest] = useState<{ input: Materials; report?: Match; error?: string }>();
  const controller = useRef<AbortController | null>(null);
  const panel = useRef<HTMLElement>(null);
  // Ignore a previous result immediately, including when a saved document replaces the text.
  const current = request?.input === input ? request : undefined;
  const report = current?.report;
  const pending = !!current && !report && !current.error;

  useEffect(() => () => controller.current?.abort(), [input]);

  useEffect(() => {
    if (report && document.activeElement === document.body) panel.current?.scrollIntoView({ block: "nearest" });
  }, [report]);

  async function analyze() {
    if (disabled || pending) return;
    const error = validate(input);
    if (error) {
      setRequest({ input, error });
      return;
    }
    const attempt = new AbortController();
    controller.current = attempt;
    setRequest({ input });
    try {
      const result = await api<Match>("/match", {
        method: "POST", body: JSON.stringify(input), signal: attempt.signal,
      });
      if (!attempt.signal.aborted) setRequest({ input, report: result });
    } catch (problem) {
      if (attempt.signal.aborted) return;
      setRequest({ input, error: problem instanceof ApiError && problem.message
        ? problem.message : "Couldn’t analyze these documents. Try again or start your interview." });
    }
  }

  return <section ref={panel} className={`card ${styles.panel}`} aria-labelledby="match-title">
    <div className={styles.header}>
      <span className="icon-tile"><FileSearch size={20} aria-hidden="true" /></span>
      <div>
        <h2 id="match-title">Résumé match</h2>
        <p>{report ? input.role : "Check which job requirements your résumé covers and where to add detail."}</p>
      </div>
      {report ? <button type="button" className="text-button" disabled={disabled}
        onClick={() => document.getElementById("resume")?.focus()}>
        <PencilLine size={16} aria-hidden="true" /> Edit résumé
      </button> : <button type="button" className={styles.analyze} disabled={disabled || pending} onClick={analyze}>
        {pending ? <LoaderCircle className={styles.loader} size={17} aria-hidden="true" />
          : <ScanSearch size={17} aria-hidden="true" />}
        {pending ? "Comparing…" : "Analyze match"}
      </button>}
    </div>
    {current?.error && <p className={styles.error} role="alert">{current.error}</p>}
    <div role="status" aria-atomic="true">
      {pending && <p className={styles.wait}>Comparing your résumé with the job description…</p>}
      {report && <div className={styles.overview}>
        <div className={styles.score}>
          <strong>{report.score}<span> / 100</span></strong>
          <small>Practice estimate</small>
        </div>
        <div>
          {report.demo && <strong className={styles.demo}>Demo · Keyword comparison</strong>}
          <p>{report.summary}</p>
        </div>
      </div>}
    </div>
    {report && <div className={styles.sections}>
      {[
        { title: "Strengths", icon: CircleCheck, items: report.strengths, empty: "No clear matches found." },
        { title: "Gaps to review", icon: Search, items: report.gaps, empty: "No specific gaps found." },
        { title: "Suggested edits", icon: Lightbulb, items: report.suggestions, empty: "No edits suggested." },
      ].map(({ title, icon: Icon, items, empty }) => <div key={title}>
        <h3><Icon size={17} aria-hidden="true" />{title}</h3>
        {items.length ? <ul>{items.map((entry, index) => <li key={index}>{entry}</li>)}</ul> : <p>{empty}</p>}
      </div>)}
    </div>}
  </section>;
}
