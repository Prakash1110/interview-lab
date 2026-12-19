"use client";

import { ArrowLeft, ArrowRight, AudioLines, BookOpen, BriefcaseBusiness, Check, ChevronRight, Clock3, LayoutDashboard,
  FileText, History as HistoryIcon, Lightbulb, ListChecks, LogOut, MessageSquare, Mic, Network, Plus, Sparkles, Square, Trash2, Upload, Volume2 } from "lucide-react";
import { FormEvent, useEffect, useRef, useState, useSyncExternalStore } from "react";
import { ApiError, request, type DesignDifficulty, type Focus, type History, type Interview, type Mode } from "./client";
import { accountRequest, currentViewer, legacyActiveKey, legacyKey, restoreAuth, serverViewer, signOut,
  subscribeAuth, watchAuthTabs, type Viewer } from "./auth";
import { AuthScreen } from "./auth-screen";
import { AccountProfile } from "./account-profile";
import { Dashboard } from "./dashboard";
import { ResumeMatch } from "./resume-match";
import { EvaluationPanel, FollowUpPanel, historyStatus, isEvaluating } from "./evaluation-panel";
import { DocumentTools, SavedDocuments, extractDocument, useLibrary } from "./documents";
import { useInterviewVoice } from "./interview-voice";
import { SystemDesignReference } from "./system-design-reference";

const ANSWER_LIMIT = 3000;
const SESSION_PAGE_SIZE = 30;

const sample = {
  role: "Backend Engineer",
  resume: "Backend developer who built a Spring Boot inventory platform with PostgreSQL, REST APIs, and Docker. Implemented transactional stock updates and role-based security, and used integration tests to verify partial purchase receipts.",
  jobDescription: "We are looking for a Backend Engineer to design REST APIs using Java and Spring Boot, write reliable PostgreSQL queries, and handle concurrent stock updates. You will write integration tests, review production incidents, and communicate trade-offs to the team.",
};

const focusOptions: { id: Focus; title: string; description: string }[] = [
  { id: "BALANCED", title: "Balanced", description: "A mix of technical and behavioral questions" },
  { id: "TECHNICAL", title: "Technical", description: "Implementation, testing, and technical trade-offs" },
  { id: "BEHAVIORAL", title: "Behavioral", description: "Specific situations, personal actions, and outcomes" },
];

const designDifficulties: { id: DesignDifficulty; title: string; description: string }[] = [
  { id: "EASY", title: "Easy", description: "Core components and straightforward requirements" },
  { id: "MEDIUM", title: "Medium", description: "Realistic traffic, trade-offs, and reliability" },
  { id: "HARD", title: "Hard", description: "Complex scale, failure recovery, and architecture trade-offs" },
];

const modeLabels = { DEMO: "Demo mode", OPENAI: "OpenAI mode" };

export default function Page() {
  const viewer = useSyncExternalStore(subscribeAuth, currentViewer, serverViewer);
  const [notice, setNotice] = useState("");

  useEffect(() => {
    const stopWatching = watchAuthTabs();
    void restoreAuth();
    return stopWatching;
  }, []);

  function logout() {
    setNotice("");
    void signOut().catch(problem => {
      setNotice(problem instanceof Error ? problem.message : "The server could not finish signing out.");
    });
  }

  if (!viewer) return <AuthScreen loading={viewer === undefined} notice={notice} />;
  return <Workspace key={viewer.id} viewer={viewer} logout={logout} />;
}

function Workspace({ viewer, logout }: { viewer: Viewer; logout: () => void }) {
  const activeKey = "interview-lab-active:" + viewer.id;
  const dismissedKey = "interview-lab-legacy-dismissed:" + viewer.id;
  function api<T>(path: string, init?: RequestInit) {
    return accountRequest<T>(viewer, path, init);
  }
  const [view, setView] = useState<"dashboard" | "setup" | "system-design" | "history" | "session">("dashboard");
  const [mode, setMode] = useState<Mode>();
  const [role, setRole] = useState("");
  const [resume, setResume] = useState("");
  const [jobDescription, setJobDescription] = useState("");
  const [focus, setFocus] = useState<Focus>("BALANCED");
  const [questionCount, setQuestionCount] = useState(5);
  const [designDifficulty, setDesignDifficulty] = useState<DesignDifficulty>("MEDIUM");
  const [session, setSession] = useState<Interview>();
  const [records, setRecords] = useState<History[]>([]);
  const [nextHistoryPage, setNextHistoryPage] = useState<number>();
  const [legacyCount, setLegacyCount] = useState(0);
  const [hasLegacy, setHasLegacy] = useState(false);
  const [legacyDismissed, setLegacyDismissed] = useState(false);
  const [answer, setAnswer] = useState("");
  const [busy, setBusy] = useState("");
  const [error, setError] = useState("");
  const [uploadName, setUploadName] = useState("");
  const [dragging, setDragging] = useState(false);
  const library = useLibrary(viewer, view === "dashboard" || view === "setup", item => {
    const isResume = item.kind === "RESUME";
    const current = isResume ? resume : jobDescription;
    if (current.trim() && current !== item.content &&
        !window.confirm("Replace the current " + (isResume ? "résumé" : "job description") + " in your interview setup?")) return;
    if (isResume) {
      setResume(item.content);
      setUploadName("");
    } else {
      setJobDescription(item.content);
    }
    if (view !== "setup") showSetup();
  });
  const locked = !!busy || library.pending;
  const upload = useRef<HTMLInputElement>(null);
  const answerInput = useRef<HTMLTextAreaElement>(null);
  const sendingTurn = useRef(false);
  const current = session?.turns.at(-1);
  const finished = session?.feedback;
  const design = session?.design;
  const mockView = view === "setup" || (view === "session" && !design);
  const designView = view === "system-design" || (view === "session" && Boolean(design));
  const isFinalAnswer = current?.number === session?.questionCount && Boolean(design || current?.followUp);
  const feedbackPending = !finished && isFinalAnswer && current?.answer != null;
  const followUpStatus = session?.followUpStatus;
  const voice = useInterviewVoice(view === "session" && !finished && !feedbackPending && !followUpStatus ? current?.id : undefined, text => {
    setAnswer(previous => {
      const separator = previous && !/\s$/.test(previous) ? " " : "";
      return (previous + separator + text).slice(0, ANSWER_LIMIT);
    });
  });

  useEffect(() => {
    let active = true;
    request<{ mode: Mode }>("/status").then(result => { if (active) setMode(result.mode); }).catch(() => {});
    const saved = localStorage.getItem(activeKey);
    if (saved) {
      accountRequest<Interview>(viewer, `/interviews/${saved}`).then(result => {
        if (active && localStorage.getItem(activeKey) === saved) {
          setSession(result);
          setView("session");
        }
      }).catch(() => {});
    }
    if (legacyKey()) {
      setHasLegacy(true);
      setLegacyDismissed(localStorage.getItem(dismissedKey) === "1");
      accountRequest<{ count: number }>(viewer, "/auth/legacy")
        .then(result => { if (active) setLegacyCount(result.count); })
        .catch(() => { if (active) setError("Could not check guest sessions. Open Session history to try again."); });
    }
    return () => { active = false; };
  }, [activeKey, dismissedKey, viewer]);

  useEffect(() => {
    window.scrollTo(0, 0);
  }, [view]);

  async function run(label: string, work: () => Promise<void>) {
    setBusy(label);
    setError("");
    try { await work(); }
    catch (problem) { setError(problem instanceof Error ? problem.message : "Something went wrong. Try again."); }
    finally { setBusy(""); }
  }

  function showSession(interview: Interview) {
    setSession(interview);
    setAnswer("");
    setView("session");
    localStorage.setItem(activeKey, interview.id);
  }

  function showSetup(destination: "setup" | "system-design" | "dashboard" = "setup") {
    library.clear();
    setError("");
    setView(destination);
    localStorage.removeItem(activeKey);
  }

  function openInterview(id: string) {
    void run("Opening interview…", async () => showSession(await api<Interview>("/interviews/" + id)));
  }

  function reuseMaterials(id: string) {
    void run("Loading materials…", async () => {
      const saved = await api<typeof sample>("/interviews/" + id + "/materials");
      if (((resume && resume !== saved.resume) || (jobDescription && jobDescription !== saved.jobDescription)
          || (role && role !== saved.role)) && !window.confirm("Replace the current role and documents in your interview setup?")) return;
      setRole(saved.role);
      setResume(saved.resume);
      setJobDescription(saved.jobDescription);
      setUploadName("");
      showSetup();
    });
  }

  async function loadHistory(page: number) {
    const results = await api<History[]>(`/interviews?page=${page}`);
    setRecords(previous => page === 0 ? results : [
      ...previous, ...results.filter(result => !previous.some(item => item.id === result.id)),
    ]);
    setNextHistoryPage(results.length === SESSION_PAGE_SIZE ? page + 1 : undefined);
  }

  function showHistory() {
    setView("history");
    localStorage.removeItem(activeKey);
    void run("Loading sessions…", async () => {
      await loadHistory(0);
      if (hasLegacy) {
        const preview = await api<{ count: number }>("/auth/legacy");
        setLegacyCount(preview.count);
      }
    });
  }

  function importGuestHistory() {
    void run("Importing guest sessions…", async () => {
      const { count } = await api<{ count: number }>("/auth/legacy", { method: "POST" });
      setLegacyCount(0);
      const guestActive = localStorage.getItem(legacyActiveKey);
      if (count > 0 && guestActive) {
        const imported = await api<Interview>(`/interviews/${guestActive}`).catch(problem => {
          if (problem instanceof ApiError && problem.status === 404) return undefined;
          throw problem;
        });
        if (imported) {
          showSession(imported);
          return;
        }
      }
      setView("history");
      await loadHistory(0);
    });
  }

  function declineImport() {
    localStorage.setItem(dismissedKey, "1");
    setLegacyDismissed(true);
  }

  function loadSample() {
    setRole(sample.role);
    setResume(sample.resume);
    setJobDescription(sample.jobDescription);
    setUploadName("");
    setError("");
  }

  async function extract(file?: File) {
    if (!file || busy) return;
    await run("Reading résumé…", async () => {
      setResume(await extractDocument(viewer, file));
      setUploadName(file.name);
    });
  }

  function start(event: FormEvent) {
    event.preventDefault();
    void run("Preparing questions…", async () => {
      if (resume.trim().length < 30 || jobDescription.trim().length < 30) {
        throw new Error("Enter at least 30 characters for the résumé and job description.");
      }
      if (resume.length > 16000 || jobDescription.length > 16000) {
        throw new Error("Shorten each document to 16,000 characters or fewer.");
      }
      showSession(await api<Interview>("/interviews", {
        method: "POST", body: JSON.stringify({ role, resume, jobDescription, focus, questionCount }),
      }));
    });
  }

  function startDesign(event: FormEvent) {
    event.preventDefault();
    void run("Preparing design challenge…", async () => {
      showSession(await api<Interview>("/system-design", {
        method: "POST", body: JSON.stringify({ difficulty: designDifficulty }),
      }));
    });
  }

  function submitTurn(action: "answers" | "follow-up") {
    if (locked || sendingTurn.current || !session || !current || feedbackPending || voice.dictating) return;
    const retry = action === "follow-up";
    if (retry ? followUpStatus !== "FAILED" : current.answer != null || !answer.trim()) return;
    sendingTurn.current = true;
    voice.stopReading();
    const path = `/interviews/${session.id}`;
    const body = retry ? { turnId: current.id } : { turnId: current.id, text: answer };
    const label = retry ? "Requesting follow-up…" : isFinalAnswer ? "Saving your final answer…" : "Saving your answer…";
    void run(label, async () => {
      try {
        showSession(await api<Interview>(path + "/" + action, { method: "POST", body: JSON.stringify(body) }));
      } catch (problem) {
        // The server may have saved this turn and advanced even if its response never arrived.
        const refreshed = await api<Interview>(path).catch(() => undefined);
        const saved = refreshed?.turns.find(turn => turn.id === current.id);
        if (!refreshed || saved?.answer == null) throw problem;
        showSession(refreshed);
        if (!retry && saved.answer !== answer.trim()) {
          throw new Error("A different answer was already saved for this question. Showing the saved interview.");
        }
        if (refreshed.followUpStatus === "FAILED") throw problem;
      } finally {
        sendingTurn.current = false;
      }
    });
  }

  function scoreSession(interview: Interview) {
    if (locked || isEvaluating(interview.evaluation)) return;
    const path = "/interviews/" + interview.id;
    void run("Requesting feedback…", async () => {
      try {
        showSession(await api<Interview>(path + "/score", { method: "POST" }));
      } catch (problem) {
        // A lost response can still mean the worker has the request.
        const saved = await api<Interview>(path).catch(() => undefined);
        if (!saved || (!isEvaluating(saved.evaluation) && saved.feedback?.overallScore == null)) throw problem;
        showSession(saved);
      }
    });
  }

  function deleteSession(record: History) {
    if (!window.confirm(`Delete your practice session for ${record.role}?`)) return;
    void run("Deleting session…", async () => {
      await api(`/interviews/${record.id}`, { method: "DELETE" });
      setRecords(current => current.filter(item => item.id !== record.id));
      if (session?.id === record.id) setSession(undefined);
      if (localStorage.getItem(activeKey) === record.id) localStorage.removeItem(activeKey);
      await loadHistory(0);
    });
  }

  const evaluationPanel = session && <EvaluationPanel key={session.id + ":" + session.evaluation}
    interview={session} viewer={viewer} setSession={setSession} onScore={() => scoreSession(session)} busy={locked} />;
  const displayedMode = view === "session" ? session?.mode : mode;
  const difficultyTitle = design && designDifficulties.find(option => option.id === design.difficulty)?.title;
  const showWindowsDictation = voice.enabled && !voice.dictating && /Windows/i.test(navigator.userAgent)
    && (!voice.canDictate || Boolean(voice.message));
  return (
    <div className="shell">
      <aside className="sidebar">
        <button className="brand" onClick={() => showSetup("dashboard")} disabled={locked} aria-label="Interview Lab home">
          <span className="brand-mark"><AudioLines size={21} /></span>
          <span>Interview Lab<small>Practice workspace</small></span>
        </button>
        <nav aria-label="Workspace">
          <button className={view === "dashboard" ? "nav-item selected" : "nav-item"}
            aria-current={view === "dashboard" ? "page" : undefined} disabled={locked} onClick={() => showSetup("dashboard")}>
            <LayoutDashboard size={18} /><span>Dashboard</span><ChevronRight className="nav-chevron" size={15} />
          </button>
          <button className={mockView ? "nav-item selected" : "nav-item"}
            aria-current={mockView ? "page" : undefined} disabled={locked} onClick={() => showSetup()}>
            <MessageSquare size={18} /><span>Mock interview</span><ChevronRight className="nav-chevron" size={15} />
          </button>
          <button className={designView ? "nav-item selected" : "nav-item"}
            aria-current={designView ? "page" : undefined} disabled={locked} onClick={() => showSetup("system-design")}>
            <Network size={18} /><span>System Design</span><ChevronRight className="nav-chevron" size={15} />
          </button>
          <button className={view === "history" ? "nav-item selected" : "nav-item"}
            aria-current={view === "history" ? "page" : undefined} disabled={locked} onClick={showHistory}>
            <HistoryIcon size={18} /><span>Session history</span><ChevronRight className="nav-chevron" size={15} />
          </button>
        </nav>
        <div className="side-note"><Lightbulb size={17} /><div><strong>Practice tip</strong><p>Use a real job description for more focused questions.</p></div></div>
      </aside>
      <main>
        <div className="topbar">
          <span>{view === "dashboard" ? "Dashboard" : view === "history" ? "Session history" : designView ? "System Design" : "Mock interview"}</span>
          <div className="account-menu">
            {(displayedMode === "DEMO" || displayedMode === "OPENAI") && (
              <span className="mode"><i className={displayedMode === "DEMO" ? "demo" : ""} />{modeLabels[displayedMode]}</span>
            )}
            <AccountProfile viewer={viewer} />
            <button type="button" className="text-button" onClick={logout} disabled={locked}><LogOut size={16} aria-hidden="true" /> Sign out</button>
          </div>
        </div>
        <div className="workspace">
          {error && <div className="error" role="alert">{error}</div>}
          {legacyCount > 0 && view !== "session" && (!legacyDismissed || view === "history") && (
            <section className="card legacy-card" aria-labelledby="legacy-title">
              <div>
                <h2 id="legacy-title">Import guest interview history</h2>
                <p>Move {legacyCount} saved {legacyCount === 1 ? "session" : "sessions"} from this browser to <strong>{viewer.email}</strong>.</p>
              </div>
              <div className="legacy-actions">
                {!legacyDismissed && <button type="button" className="text-button" onClick={declineImport} disabled={locked}>Decide later</button>}
                <button type="button" className="primary" onClick={importGuestHistory} disabled={locked}>Import {legacyCount === 1 ? "session" : "sessions"}</button>
              </div>
            </section>
          )}
          {view === "dashboard" && <>
            <Dashboard viewer={viewer} busy={locked} onNew={() => showSetup()}
              onDesign={() => showSetup("system-design")} onOpen={openInterview} />
            <SavedDocuments library={library} disabled={locked} />
          </>}
          {library.editor}
          {view === "setup" && <>
            <section className="hero">
              <div className="hero-content">
                <span className="hero-icon"><Sparkles size={20} /></span>
                <h1>Set up your interview</h1>
                <p>Compare your résumé with the job description or practice questions tailored to the role.</p>
              </div>
              <div className="hero-art" aria-hidden="true"><span /><span /><span /><i /><i /><i /></div>
            </section>
            <form onSubmit={start} className="setup-grid">
              <div className="documents">
                <div className="section-heading"><h2>Interview materials</h2><button type="button" className="text-button" onClick={loadSample} disabled={locked}><BookOpen size={16} /> Use sample</button></div>
                {library.notice}
                <section className="card document">
                  <div className="card-title"><span className="icon-tile"><FileText size={19} /></span><div><h3><label htmlFor="resume">Résumé</label></h3><p>Upload a file or paste your experience.</p></div></div>
                  <input type="file" accept=".pdf,.docx,.txt" ref={upload} className="file-input" aria-label="Upload résumé" onChange={event => {
                    const file = event.currentTarget.files?.[0];
                    event.currentTarget.value = "";
                    void extract(file);
                  }} />
                  <button type="button" className={dragging ? "drop-zone dragging" : "drop-zone"} disabled={locked}
                    onClick={() => upload.current?.click()} onDragOver={event => { event.preventDefault(); setDragging(true); }}
                    onDragLeave={() => setDragging(false)} onDrop={event => {
                      event.preventDefault(); setDragging(false); void extract(event.dataTransfer.files[0]);
                    }}>
                    <Upload size={17} /><span><strong>{uploadName || "Click to upload"}</strong><small>{uploadName ? "Upload a different file" : "or drag and drop · PDF, DOCX, TXT · up to 10 MB"}</small></span>
                  </button>
                  <textarea id="resume" value={resume} onChange={event => setResume(event.target.value)} maxLength={16000} placeholder="Or paste your résumé here…" rows={3} />
                  <DocumentTools library={library} kind="RESUME" content={resume}
                    name={uploadName.replace(/\.[^.]+$/, "")} disabled={locked} />
                </section>
                <section className="card document">
                  <div className="card-title"><span className="icon-tile"><BriefcaseBusiness size={19} /></span><div><h3><label htmlFor="job">Job description</label></h3><p>Include the responsibilities and required skills.</p></div></div>
                  <textarea id="job" value={jobDescription} onChange={event => setJobDescription(event.target.value)} maxLength={16000} placeholder="Paste the job description here…" rows={5} />
                  <DocumentTools library={library} kind="JOB_DESCRIPTION" content={jobDescription} name={role} disabled={locked} />
                </section>
              </div>
              <div className="settings">
                <div className="section-heading"><h2>Session settings</h2></div>
                <section className="card settings-card">
                  <label className="field-label" htmlFor="role">Target role</label>
                  <input id="role" value={role} onChange={event => setRole(event.target.value)} maxLength={100} required placeholder="e.g. Backend Engineer" />
                  <fieldset>
                    <legend>Interview focus</legend>
                    {focusOptions.map(option => <label className={focus === option.id ? "focus active" : "focus"} key={option.id}>
                      <input type="radio" name="focus" checked={focus === option.id} onChange={() => setFocus(option.id)} />
                      <span><strong>{option.title}</strong><small>{option.description}</small></span>
                    </label>)}
                  </fieldset>
                  <fieldset>
                    <legend>Main questions · one follow-up each</legend>
                    <div className="choices">{[3, 5, 7].map(count => <label key={count} className={questionCount === count ? "choice active" : "choice"}>
                      <input type="radio" name="count" checked={questionCount === count} onChange={() => setQuestionCount(count)} />{count}
                    </label>)}</div>
                  </fieldset>
                  <button type="submit" className="primary full" disabled={locked}><span>{busy || "Start interview"}</span><ArrowRight size={18} /></button>
                </section>
              </div>
              <ResumeMatch api={api} role={role} resume={resume} jobDescription={jobDescription} disabled={locked} />
            </form>
          </>}
          {view === "system-design" && <>
            <section className="hero">
              <div className="hero-content">
                <span className="hero-icon"><Network size={20} /></span>
                <h1>System Design</h1>
                <p>Work through a design challenge in 13 stages, from requirements to operations.</p>
              </div>
            </section>
            <form onSubmit={startDesign} className="card settings-card design-setup">
              <fieldset className="design-difficulty">
                <legend>Difficulty</legend>
                {designDifficulties.map(option => <label className={designDifficulty === option.id ? "focus active" : "focus"} key={option.id}>
                  <input type="radio" name="difficulty" checked={designDifficulty === option.id}
                    onChange={() => setDesignDifficulty(option.id)} disabled={locked} />
                  <span><strong>{option.title}</strong><small>{option.description}</small></span>
                </label>)}
              </fieldset>
              <button type="submit" className="primary full" disabled={locked}><span>{busy || "Start design challenge"}</span><ArrowRight size={18} /></button>
            </form>
          </>}
          {view === "session" && session && current && <>
            <div className="session-links">
              <button className="text-button back" onClick={showHistory} disabled={locked}><ArrowLeft size={16} /> Session history</button>
              {!design && <button className="text-button" onClick={() => reuseMaterials(session.id)} disabled={locked}>
                <FileText size={16} /> Reuse materials
              </button>}
            </div>
            <div className="page-heading">
              <div>
                <h1>{finished ? (design ? "Your system design feedback" : "Your interview feedback") : (design?.title ?? session.role)}</h1>
                {design
                  ? <p>{finished ? `${design.title} · ` : ""}{difficultyTitle ?? design.difficulty} difficulty</p>
                  : <p>{finished ? session.role : feedbackPending ? "All answers submitted." : "Answer one question at a time. Your progress is saved after each turn."}</p>}
              </div>
              {finished && <button className="primary" onClick={() => showSetup(design ? "system-design" : "setup")} disabled={locked}>
                <Plus size={17} /> {design ? "New design challenge" : "New interview"}
              </button>}
            </div>
            {design && <section className="card design-brief" aria-labelledby="design-brief-title">
              <h2 id="design-brief-title">Scenario brief</h2>
              <p>{design.brief}</p>
            </section>}
            {finished ? <div className="result-grid">
              <section className="card report"><div className="card-title"><span className="icon-tile"><Check size={20} /></span><div><h2>{design ? "Design challenge complete" : "Interview complete"}</h2><p>{finished.summary}</p></div></div>
                {session.mode === "DEMO" && finished.overallScore != null && <p className="notice">Demo scores estimate answer detail using simple checks.</p>}
                {finished.questions.slice().sort((a, b) => a.number - b.number).map(item => <article className="report-row" key={item.number}>
                  <div className="report-question">
                    <h3>{design ? `Stage ${item.number} ·` : `${item.number}.`} {session.turns.find(turn => turn.number === item.number && !turn.followUp)?.skill}</h3>
                    {item.score != null && <span className="question-score" aria-label={`Score ${item.score} out of 10`}>{item.score} / 10</span>}
                  </div>
                  <p><strong>What worked</strong> {item.strength}</p><p><strong>Improve</strong> {item.improvement}</p>
                </article>)}
              </section>
              <section className="card report">
                <h2><ListChecks size={20} /> Practice next</h2>
                <ul>{finished.nextSteps.map((step, index) => <li key={index}>{step}</li>)}</ul>
                {finished.overallScore != null ? <div className="overall-score">
                  <div><h3>Overall score</h3><p>Average of the {design ? "stage" : "question"} scores</p></div>
                  <strong>{finished.overallScore}<span> / 10</span></strong>
                </div> : evaluationPanel}
              </section>
              {design && <SystemDesignReference key={session.id} design={design} />}
            </div> : <div className="result-grid">
              {feedbackPending ? <section className="card interview-card">
                {design && <p className="progress-label">{session.questionCount} of {session.questionCount} stages answered</p>}
                {evaluationPanel}
              </section> : followUpStatus ? <section className="card interview-card">
                <p className="progress-label">Question {current.number} of {session.questionCount} · {current.skill}</p>
                <FollowUpPanel key={current.id + ":" + followUpStatus} interview={session} viewer={viewer}
                  setSession={setSession} onRetry={() => submitTurn("follow-up")} busy={locked} />
              </section> : <section className="card interview-card">
                <div className="progress-label">
                  <span>{design ? "Stage" : "Question"} {current.number} of {session.questionCount}</span>
                  <span>{current.followUp ? "Follow-up" : current.skill}</span>
                </div>
                <progress value={current.number} max={session.questionCount} aria-label={design ? "Design stage progress" : "Interview progress"} />
                <h2>{current.question}</h2>
                <div className="interview-voice">
                  <button type="button" className="voice-toggle" role="switch" aria-checked={voice.enabled}
                    aria-controls="interview-voice-options" disabled={locked} onClick={voice.toggle}>
                    <span className="voice-toggle-label"><AudioLines size={17} /> Voice controls</span>
                    <span className="voice-switch" aria-hidden="true" />
                  </button>
                  <div id="interview-voice-options" hidden={!voice.enabled}>
                    <div className="voice-actions">
                      <button type="button" className="voice-action" disabled={!!busy || !voice.canRead || voice.dictating}
                        onClick={() => voice.readQuestion(current.question)}>
                        {voice.reading ? <Square size={15} /> : <Volume2 size={17} />}
                        {voice.reading ? "Stop reading" : "Read question aloud"}
                      </button>
                      <button type="button" className="voice-action" disabled={!!busy || !voice.canDictate
                        || voice.mic === "finishing" || (!voice.dictating && answer.length >= ANSWER_LIMIT)}
                        onClick={voice.dictating ? voice.stopDictation : voice.beginDictation}>
                        {voice.dictating ? <Square size={15} /> : <Mic size={17} />}
                        {voice.mic === "finishing" ? "Finishing dictation…" : voice.mic === "starting" ? "Cancel dictation"
                          : voice.dictating ? "Stop dictation" : "Dictate answer"}
                      </button>
                    </div>
                    <p className="voice-hint">{voice.canDictate
                      ? "Your browser may send audio to its speech service. Review the text before submitting."
                      : "Dictation is unavailable in this browser. You can type your answer."}</p>
                    {!voice.canRead && <p className="voice-hint">Read aloud is unavailable in this browser.</p>}
                    {voice.mic === "starting" && <p className="voice-listening" role="status">Starting microphone…</p>}
                    {voice.mic === "listening" && <p className="voice-listening" role="status">Listening…</p>}
                    {voice.message && <p className="voice-message" role="alert">{voice.message}</p>}
                    {showWindowsDictation && <p className="voice-hint">
                      <button type="button" className="text-button" disabled={locked} onClick={() => {
                        voice.stopReading();
                        answerInput.current?.focus();
                      }}>Focus Your answer</button>
                      {" and press "}<kbd>Windows</kbd> + <kbd>H</kbd>{" to dictate with Windows voice typing."}
                    </p>}
                  </div>
                </div>
                <form onSubmit={event => { event.preventDefault(); submitTurn("answers"); }}>
                  <label className="field-label" htmlFor="answer">Your answer</label>
                  <textarea id="answer" ref={answerInput} readOnly={locked} value={answer} onChange={event => setAnswer(event.target.value)} placeholder="Explain your approach and give a specific example…" rows={7} maxLength={ANSWER_LIMIT} />
                  <div className="answer-actions"><small>{answer.length} / {ANSWER_LIMIT}</small><button className="primary" disabled={locked || voice.dictating || !answer.trim()}>{busy || "Submit answer"}<ArrowRight size={18} /></button></div>
                </form>
              </section>}
              <section className="card report transcript">
                <h2><MessageSquare size={19} /> Previous answers</h2>
                {session.turns.length === 1 && !current.answer && <p className="muted">Your submitted responses will appear here.</p>}
                {session.turns.filter(turn => turn.answer).slice().reverse().map(turn => <details key={turn.id} open={!!followUpStatus && turn.id === current.id}>
                  <summary>{turn.followUp ? "Follow-up" : `${design ? "Stage" : "Question"} ${turn.number}`} · {turn.skill}</summary><p>{turn.question}</p><p>{turn.answer}</p>
                </details>)}
              </section>
            </div>}
          </>}
          {view === "history" && <>
            <div className="page-heading"><div><h1>Session history</h1><p>Resume an interview or design challenge, or revisit your feedback.</p></div>
              <button className="primary" onClick={() => showSetup()} disabled={locked}><Plus size={17} /> New interview</button>
            </div>
            {!records.length ? <div className="card empty"><HistoryIcon size={30} /><h2>{busy || "No interviews yet"}</h2>
              {!busy && <button className="text-button" onClick={() => showSetup()}>Set up an interview <ArrowRight size={16} /></button>}
            </div> : <div className="card history-list">{records.map(record => <div className="history-row" key={record.id}>
              <span className="icon-tile">{record.designDifficulty ? <Network size={18} /> : <BriefcaseBusiness size={18} />}</span>
              <div className="history-title">
                <h2>{record.role}</h2>
                <p><Clock3 size={14} /> {new Date(record.updatedAt).toLocaleDateString()} · {historyStatus(record.evaluation) ?? (record.completed ? "Completed" : `${record.answered} / ${record.total}${record.designDifficulty ? " stages" : ""} answered`)}</p>
                {record.designDifficulty && <p>System Design · {designDifficulties.find(option => option.id === record.designDifficulty)?.title ?? record.designDifficulty}</p>}
              </div>
              <button className="text-button" disabled={locked} onClick={() => openInterview(record.id)}>{isEvaluating(record.evaluation) ? "View status" : record.evaluation === "FAILED" ? "Review" : record.completed ? "View feedback" : "Resume"} <ChevronRight size={16} /></button>
              <button className="icon-button" disabled={locked} onClick={() => deleteSession(record)} aria-label={`Delete interview for ${record.role}`}><Trash2 size={17} /></button>
            </div>)}</div>}
            {nextHistoryPage !== undefined && <div className="history-more">
              <button type="button" className="text-button" disabled={locked}
                onClick={() => void run("Loading more sessions…", () => loadHistory(nextHistoryPage))}>Load more <ChevronRight size={16} /></button>
            </div>}
          </>}
        </div>
      </main>
    </div>
  );
}
