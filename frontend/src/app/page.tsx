"use client";

import { ArrowLeft, ArrowRight, AudioLines, BookOpen, BriefcaseBusiness, Check, ChevronRight, Clock3,
  FileText, History as HistoryIcon, Lightbulb, ListChecks, MessageSquare, Mic, Network, Plus, Sparkles, Square, Trash2, Upload, Volume2 } from "lucide-react";
import { FormEvent, useEffect, useRef, useState } from "react";
import { activeKey, api, type DesignDifficulty, type Focus, type History, type Interview, type Mode } from "./client";
import { useInterviewVoice } from "./interview-voice";
import { SystemDesignReference } from "./system-design-reference";

const ANSWER_LIMIT = 3000;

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
  const [view, setView] = useState<"setup" | "system-design" | "history" | "session">("setup");
  const [mode, setMode] = useState<Mode>();
  const [role, setRole] = useState("");
  const [resume, setResume] = useState("");
  const [jobDescription, setJobDescription] = useState("");
  const [focus, setFocus] = useState<Focus>("BALANCED");
  const [questionCount, setQuestionCount] = useState(5);
  const [designDifficulty, setDesignDifficulty] = useState<DesignDifficulty>("MEDIUM");
  const [session, setSession] = useState<Interview>();
  const [records, setRecords] = useState<History[]>([]);
  const [answer, setAnswer] = useState("");
  const [busy, setBusy] = useState("");
  const [error, setError] = useState("");
  const [uploadName, setUploadName] = useState("");
  const [dragging, setDragging] = useState(false);
  const upload = useRef<HTMLInputElement>(null);
  const answerInput = useRef<HTMLTextAreaElement>(null);
  const current = session?.turns.at(-1);
  const finished = session?.feedback;
  const design = session?.design;
  const designView = view === "system-design" || (view === "session" && Boolean(design));
  const isFinalAnswer = current?.number === session?.questionCount && Boolean(design || current?.followUp);
  const feedbackPending = !finished && isFinalAnswer && current?.answer != null;
  const voice = useInterviewVoice(view === "session" && !finished && !feedbackPending ? current?.id : undefined, text => {
    setAnswer(previous => {
      const separator = previous && !/\s$/.test(previous) ? " " : "";
      return (previous + separator + text).slice(0, ANSWER_LIMIT);
    });
  });

  useEffect(() => {
    let active = true;
    api<{ mode: Mode }>("/status").then(result => { if (active) setMode(result.mode); }).catch(() => {});
    const saved = localStorage.getItem(activeKey);
    if (saved) {
      api<Interview>(`/interviews/${saved}`).then(result => {
        if (active) {
          setSession(result);
          setView("session");
        }
      }).catch(() => {});
    }
    return () => { active = false; };
  }, []);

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

  function showSetup(destination: "setup" | "system-design" = "setup") {
    setError("");
    setView(destination);
    localStorage.removeItem(activeKey);
  }

  function showHistory() {
    setView("history");
    localStorage.removeItem(activeKey);
    void run("Loading sessions…", async () => setRecords(await api<History[]>("/interviews")));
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
      if (file.size > 10 * 1024 * 1024) throw new Error("Choose a file smaller than 10 MB.");
      const body = new FormData();
      body.append("file", file);
      const result = await api<{ text: string }>("/resumes/extract", { method: "POST", body });
      setResume(result.text);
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

  function submitAnswer(event: FormEvent) {
    event.preventDefault();
    if (!session || !current || feedbackPending || voice.dictating || !answer.trim()) return;
    voice.stopReading();
    const path = `/interviews/${session.id}`;
    void run(isFinalAnswer ? "Saving your answer and generating feedback…" : "Reviewing your answer…", async () => {
      try {
        showSession(await api<Interview>(`${path}/answers`, {
          method: "POST", body: JSON.stringify({ turnId: current.id, text: answer }),
        }));
      } catch (problem) {
        if (isFinalAnswer) {
          const refreshed = await api<Interview>(path).catch(() => undefined);
          if (refreshed?.feedback) {
            showSession(refreshed);
            return;
          }
          const savedTurn = refreshed?.turns.at(-1);
          if (refreshed && savedTurn?.id === current.id && savedTurn.answer != null) {
            showSession(refreshed);
          }
        }
        throw problem;
      }
    });
  }

  function scoreSession(interview: Interview) {
    void run(interview.feedback ? "Scoring saved answers…" : "Generating feedback…", async () => {
      showSession(await api<Interview>(`/interviews/${interview.id}/score`, { method: "POST" }));
    });
  }

  function deleteSession(record: History) {
    if (!window.confirm(`Delete your practice session for ${record.role}?`)) return;
    void run("Deleting session…", async () => {
      await api(`/interviews/${record.id}`, { method: "DELETE" });
      setRecords(current => current.filter(item => item.id !== record.id));
      if (session?.id === record.id) setSession(undefined);
    });
  }

  const displayedMode = view === "session" ? session?.mode : mode;
  const difficultyTitle = design && designDifficulties.find(option => option.id === design.difficulty)?.title;
  const showWindowsDictation = voice.enabled && !voice.dictating && /Windows/i.test(navigator.userAgent)
    && (!voice.canDictate || Boolean(voice.message));
  return (
    <div className="shell">
      <aside className="sidebar">
        <button className="brand" onClick={() => showSetup()} disabled={!!busy} aria-label="Interview Lab home">
          <span className="brand-mark"><AudioLines size={21} /></span>
          <span>Interview Lab<small>Practice workspace</small></span>
        </button>
        <nav aria-label="Workspace">
          <button className={view !== "history" && !designView ? "nav-item selected" : "nav-item"}
            aria-current={view !== "history" && !designView ? "page" : undefined} disabled={!!busy} onClick={() => showSetup()}>
            <MessageSquare size={18} /><span>Mock interview</span><ChevronRight className="nav-chevron" size={15} />
          </button>
          <button className={designView ? "nav-item selected" : "nav-item"}
            aria-current={designView ? "page" : undefined} disabled={!!busy} onClick={() => showSetup("system-design")}>
            <Network size={18} /><span>System Design</span><ChevronRight className="nav-chevron" size={15} />
          </button>
          <button className={view === "history" ? "nav-item selected" : "nav-item"}
            aria-current={view === "history" ? "page" : undefined} disabled={!!busy} onClick={showHistory}>
            <HistoryIcon size={18} /><span>Session history</span><ChevronRight className="nav-chevron" size={15} />
          </button>
        </nav>
        <div className="side-note"><Lightbulb size={17} /><div><strong>Practice tip</strong><p>Use a real job description for more focused questions.</p></div></div>
      </aside>
      <main>
        <div className="topbar">
          <span>{view === "history" ? "Session history" : designView ? "System Design" : "Mock interview"}</span>
          {(displayedMode === "DEMO" || displayedMode === "OPENAI") && (
            <span className="mode"><i className={displayedMode === "DEMO" ? "demo" : ""} />{modeLabels[displayedMode]}</span>
          )}
        </div>
        <div className="workspace">
          {error && <div className="error" role="alert">{error}</div>}
          {view === "setup" && <>
            <section className="hero">
              <div className="hero-content">
                <span className="hero-icon"><Sparkles size={20} /></span>
                <h1>Set up your interview</h1>
                <p>Practice with questions tailored to your résumé and the role you’re applying for.</p>
              </div>
              <div className="hero-art" aria-hidden="true"><span /><span /><span /><i /><i /><i /></div>
            </section>
            <form onSubmit={start} className="setup-grid">
              <div className="documents">
                <div className="section-heading"><h2>Interview materials</h2><button type="button" className="text-button" onClick={loadSample} disabled={!!busy}><BookOpen size={16} /> Use sample</button></div>
                <section className="card document">
                  <div className="card-title"><span className="icon-tile"><FileText size={19} /></span><div><h3><label htmlFor="resume">Résumé</label></h3><p>Upload a file or paste your experience.</p></div></div>
                  <input type="file" accept=".pdf,.docx,.txt" ref={upload} className="file-input" aria-label="Upload résumé" onChange={event => {
                    const file = event.currentTarget.files?.[0];
                    event.currentTarget.value = "";
                    void extract(file);
                  }} />
                  <button type="button" className={dragging ? "drop-zone dragging" : "drop-zone"} disabled={!!busy}
                    onClick={() => upload.current?.click()} onDragOver={event => { event.preventDefault(); setDragging(true); }}
                    onDragLeave={() => setDragging(false)} onDrop={event => {
                      event.preventDefault(); setDragging(false); void extract(event.dataTransfer.files[0]);
                    }}>
                    <Upload size={17} /><span><strong>{uploadName || "Click to upload"}</strong><small>{uploadName ? "Upload a different file" : "or drag and drop · PDF, DOCX, TXT · up to 10 MB"}</small></span>
                  </button>
                  <textarea id="resume" value={resume} onChange={event => setResume(event.target.value)} maxLength={16000} placeholder="Or paste your résumé here…" rows={3} />
                </section>
                <section className="card document">
                  <div className="card-title"><span className="icon-tile"><BriefcaseBusiness size={19} /></span><div><h3><label htmlFor="job">Job description</label></h3><p>Include the responsibilities and required skills.</p></div></div>
                  <textarea id="job" value={jobDescription} onChange={event => setJobDescription(event.target.value)} maxLength={16000} placeholder="Paste the job description here…" rows={5} />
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
                  <button type="submit" className="primary full" disabled={!!busy}><span>{busy || "Start interview"}</span><ArrowRight size={18} /></button>
                </section>
              </div>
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
                    onChange={() => setDesignDifficulty(option.id)} disabled={!!busy} />
                  <span><strong>{option.title}</strong><small>{option.description}</small></span>
                </label>)}
              </fieldset>
              <button type="submit" className="primary full" disabled={!!busy}><span>{busy || "Start design challenge"}</span><ArrowRight size={18} /></button>
            </form>
          </>}
          {view === "session" && session && current && <>
            <button className="text-button back" onClick={showHistory} disabled={!!busy}><ArrowLeft size={16} /> Session history</button>
            <div className="page-heading">
              <div>
                <h1>{finished ? (design ? "Your system design feedback" : "Your interview feedback") : (design?.title ?? session.role)}</h1>
                {design
                  ? <p>{finished ? `${design.title} · ` : ""}{difficultyTitle ?? design.difficulty} difficulty</p>
                  : <p>{finished ? session.role : feedbackPending ? "All answers submitted." : "Answer one question at a time. Your progress is saved after each turn."}</p>}
              </div>
              {finished && <button className="primary" onClick={() => showSetup(design ? "system-design" : "setup")} disabled={!!busy}>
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
                </div> : <div className="overall-score">
                  <div><h3>Score this {design ? "design challenge" : "interview"}</h3><p>Use your saved answers to add scores to this report.</p></div>
                  <button className="primary" onClick={() => scoreSession(session)} disabled={!!busy}>
                    {busy || "Score saved answers"}
                  </button>
                </div>}
              </section>
              {design && <SystemDesignReference key={session.id} design={design} />}
            </div> : <div className="result-grid">
              {feedbackPending ? <section className="card interview-card">
                <h2>Feedback pending</h2>
                {design && <p className="progress-label">{session.questionCount} of {session.questionCount} stages answered</p>}
                <p>Your answers are saved. Generate feedback to see your scores and practice suggestions.</p>
                <div className="answer-actions">
                  <button type="button" className="primary" disabled={!!busy} onClick={() => scoreSession(session)}>
                    {busy || (error ? "Retry feedback" : "Generate feedback")}<ArrowRight size={18} />
                  </button>
                </div>
              </section> : <section className="card interview-card">
                <div className="progress-label">
                  <span>{design ? "Stage" : "Question"} {current.number} of {session.questionCount}</span>
                  <span>{current.followUp ? "Follow-up" : current.skill}</span>
                </div>
                <progress value={current.number} max={session.questionCount} aria-label={design ? "Design stage progress" : "Interview progress"} />
                <h2>{current.question}</h2>
                <div className="interview-voice">
                  <button type="button" className="voice-toggle" role="switch" aria-checked={voice.enabled}
                    aria-controls="interview-voice-options" disabled={!!busy} onClick={voice.toggle}>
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
                      <button type="button" className="text-button" disabled={!!busy} onClick={() => {
                        voice.stopReading();
                        answerInput.current?.focus();
                      }}>Focus Your answer</button>
                      {" and press "}<kbd>Windows</kbd> + <kbd>H</kbd>{" to dictate with Windows voice typing."}
                    </p>}
                  </div>
                </div>
                <form onSubmit={submitAnswer}>
                  <label className="field-label" htmlFor="answer">Your answer</label>
                  <textarea id="answer" ref={answerInput} value={answer} onChange={event => setAnswer(event.target.value)} placeholder="Explain your approach and give a specific example…" rows={7} maxLength={ANSWER_LIMIT} />
                  <div className="answer-actions"><small>{answer.length} / {ANSWER_LIMIT}</small><button className="primary" disabled={!!busy || voice.dictating || !answer.trim()}>{busy || "Submit answer"}<ArrowRight size={18} /></button></div>
                </form>
              </section>}
              <section className="card report transcript">
                <h2><MessageSquare size={19} /> Previous answers</h2>
                {session.turns.length === 1 && <p className="muted">Your submitted responses will appear here.</p>}
                {session.turns.filter(turn => turn.answer).slice().reverse().map(turn => <details key={turn.id}>
                  <summary>{turn.followUp ? "Follow-up" : `${design ? "Stage" : "Question"} ${turn.number}`} · {turn.skill}</summary><p>{turn.question}</p><p>{turn.answer}</p>
                </details>)}
              </section>
            </div>}
          </>}
          {view === "history" && <>
            <div className="page-heading"><div><h1>Session history</h1><p>Resume an interview or design challenge, or revisit your feedback.</p></div>
              <button className="primary" onClick={() => showSetup()} disabled={!!busy}><Plus size={17} /> New interview</button>
            </div>
            {!records.length ? <div className="card empty"><HistoryIcon size={30} /><h2>{busy || "No interviews yet"}</h2>
              {!busy && <button className="text-button" onClick={() => showSetup()}>Set up an interview <ArrowRight size={16} /></button>}
            </div> : <div className="card history-list">{records.map(record => <div className="history-row" key={record.id}>
              <span className="icon-tile">{record.designDifficulty ? <Network size={18} /> : <BriefcaseBusiness size={18} />}</span>
              <div className="history-title">
                <h2>{record.role}</h2>
                <p><Clock3 size={14} /> {new Date(record.updatedAt).toLocaleDateString()} · {record.completed ? "Completed" : `${record.answered} / ${record.total}${record.designDifficulty ? " stages" : ""} answered`}</p>
                {record.designDifficulty && <p>System Design · {designDifficulties.find(option => option.id === record.designDifficulty)?.title ?? record.designDifficulty}</p>}
              </div>
              <button className="text-button" disabled={!!busy} onClick={() => void run("Opening interview…", async () => showSession(await api<Interview>(`/interviews/${record.id}`)))}>{record.completed ? "View feedback" : "Resume"} <ChevronRight size={16} /></button>
              <button className="icon-button" disabled={!!busy} onClick={() => deleteSession(record)} aria-label={`Delete interview for ${record.role}`}><Trash2 size={17} /></button>
            </div>)}</div>}
          </>}
        </div>
      </main>
    </div>
  );
}
