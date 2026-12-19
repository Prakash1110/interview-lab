"use client";

import { ArrowRight, ChartNoAxesCombined, CircleCheckBig, Network, Plus, Target } from "lucide-react";
import { useEffect, useState } from "react";
import { accountRequest, type Viewer } from "./auth";
import type { DesignDifficulty, Focus } from "./client";

type Category = Focus | "SYSTEM_DESIGN";
type Result = { completed: number; scored: number; average: number | null };
type Point = { id: string; category: Category; role: string; updatedAt: string; score: number };
type DashboardData = Result & {
  performance: (Result & { category: Category })[];
  difficulties: (Result & { difficulty: DesignDifficulty })[];
  trend: Point[];
};
const labels = {
  TECHNICAL: "Technical", BEHAVIORAL: "Behavioral", BALANCED: "Balanced", SYSTEM_DESIGN: "System design",
  EASY: "Easy", MEDIUM: "Medium", HARD: "Hard",
};
const shortDate = new Intl.DateTimeFormat(undefined, { month: "short", day: "numeric" });
const fullDate = new Intl.DateTimeFormat(undefined, { month: "short", day: "numeric", year: "numeric" });
const formatted = (score: number | null) => score == null ? "—" : score.toFixed(1);

type Props = {
  viewer: Viewer;
  busy: boolean;
  onNew: () => void;
  onDesign: () => void;
  onOpen: (id: string) => void;
};

export function Dashboard({ viewer, busy, onNew, onDesign, onOpen }: Props) {
  const [source, setSource] = useState("ALL");
  const [data, setData] = useState<DashboardData>();
  const [error, setError] = useState(false);
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    const request = new AbortController();
    const path = source === "ALL" ? "/dashboard" : "/dashboard?source=" + source;
    accountRequest<DashboardData>(viewer, path, { signal: request.signal })
      .then(result => { if (!request.signal.aborted) setData(result); })
      .catch(() => { if (!request.signal.aborted) setError(true); });
    return () => request.abort();
  }, [viewer, source, attempt]);

  return <>
    <div className="progress-heading">
      <h1>Your progress</h1>
      <label className="progress-source">
        Score source
        <select value={source} onChange={event => {
          setData(undefined);
          setError(false);
          setSource(event.target.value);
        }}>
          <option value="ALL">All sessions</option>
          <option value="AI">AI only</option>
          <option value="DEMO">Demo only</option>
        </select>
      </label>
      <button type="button" className="primary" onClick={onNew} disabled={busy}><Plus size={17} /> New interview</button>
    </div>
    {error ? <div role="alert" className="error">
      Couldn’t load your performance. <button type="button" className="text-button"
        onClick={() => { setError(false); setAttempt(attempt + 1); }}>Try again</button>
    </div> : data ? <>
      {source === "DEMO" && <p className="notice progress-note">Demo scores use simple practice rules, such as word counts and keywords.</p>}
      <Overview data={data} />
      <div className="progress-panels">
        <Trend points={data.trend} busy={busy} onOpen={onOpen} />
        <Performance data={data} busy={busy} onDesign={onDesign} onNew={onNew} />
      </div>
    </> : <p className="muted progress-loading" role="status">Loading your progress…</p>}
  </>;
}

function Overview({ data }: { data: DashboardData }) {
  const design = data.performance.find(row => row.category === "SYSTEM_DESIGN")!;
  return <dl className="progress-overview">
    <div>
      <dt><CircleCheckBig size={18} />Completed interviews</dt>
      <dd>{data.completed}</dd>
      <dd>{data.completed - design.completed} mock · {design.completed} system design</dd>
    </div>
    <div>
      <dt><Target size={18} />Average score</dt>
      <dd>{formatted(data.average)} <small>/ 10</small></dd>
      <dd>{data.scored} of {data.completed} scored</dd>
    </div>
    <div>
      <dt><Network size={18} />System design average</dt>
      <dd>{formatted(design.average)} <small>/ 10</small></dd>
      <dd>{design.scored} of {design.completed} scored</dd>
    </div>
  </dl>;
}

function Trend({ points, busy, onOpen }: { points: Point[] } & Pick<Props, "onOpen" | "busy">) {
  const [limit, setLimit] = useState(10);
  const [selected, setSelected] = useState<string>();
  const shown = points.slice(-limit);
  const active = shown.find(point => point.id === selected) ?? shown.at(-1);
  const x = (index: number) => shown.length === 1 ? 50 : 100 * index / (shown.length - 1);
  const path = shown.map((p, i) => x(i) + "," + (100 - p.score * 10)).join(" ");
  return <section className="card trend-panel" aria-labelledby="trend-title">
    <div className="progress-panel-title">
      <h2 id="trend-title">Score trend</h2>
      {points.length > 10 && <select aria-label="Scored interviews to show" value={limit}
        onChange={event => { setLimit(Number(event.target.value)); setSelected(undefined); }}>
        <option value={10}>Last 10</option>
        <option value={30}>Last 30</option>
      </select>}
    </div>
    {!active ? <div className="trend-empty">
      <ChartNoAxesCombined size={32} aria-hidden="true" />
      <strong>No scores yet</strong>
      <p>Complete an interview or score a saved session to see your progress.</p>
    </div> : <>
      <div className="trend-chart" role="group" aria-label="Scores out of 10, oldest to newest. Select a point for details.">
        {[10, 8, 6, 4, 2, 0].map(value => <div aria-hidden="true" key={value} className="trend-grid"
          style={{ top: 100 - value * 10 + "%" }}><span>{value}</span></div>)}
        {shown.length > 1 && <svg viewBox="0 0 100 100" preserveAspectRatio="none" aria-hidden="true">
          <defs><linearGradient id="score-shade" x1="0" y1="0" x2="0" y2="1">
            <stop offset="0%" stopColor="#459771" stopOpacity=".22" />
            <stop offset="100%" stopColor="#459771" stopOpacity="0" />
          </linearGradient></defs>
          <polygon points={"0,100 " + path + " 100,100"} fill="url(#score-shade)" />
          <polyline points={path} vectorEffect="non-scaling-stroke" stroke="#307656" fill="none" strokeWidth="2.5" strokeLinejoin="round" />
        </svg>}
        {shown.map((point, i) => <button type="button" key={point.id}
          className="trend-point" style={{ left: x(i) + "%", top: 100 - point.score * 10 + "%" }}
          aria-pressed={active.id === point.id}
          aria-label={point.role + ", " + fullDate.format(new Date(point.updatedAt)) + ", " + point.score + " out of 10"}
          onPointerEnter={event => { if (event.pointerType === "mouse") setSelected(point.id); }}
          onFocus={() => setSelected(point.id)} onClick={() => setSelected(point.id)} />)}
        <div className="trend-dates" aria-hidden="true">
          <span>{shortDate.format(new Date(shown[0].updatedAt))}</span>
          {shown.length > 1 && <span>{shortDate.format(new Date(shown[shown.length - 1].updatedAt))}</span>}
        </div>
      </div>
      <button type="button" className="trend-feedback" disabled={busy} onClick={() => onOpen(active.id)}
        aria-label={"View feedback for " + active.role}>
        <span><strong>{active.role}</strong><small>{labels[active.category]} · {fullDate.format(new Date(active.updatedAt))}</small></span>
        <b>{formatted(active.score)} / 10</b><ArrowRight size={16} />
      </button>
    </>}
  </section>;
}

function Performance({ data, onDesign, onNew, busy }: { data: DashboardData } & Pick<Props, "onDesign" | "onNew" | "busy">) {
  const [design, setDesign] = useState(false);
  const rows = design ? data.difficulties.map(row => ({ ...row, label: labels[row.difficulty] }))
    : data.performance.filter(row => row.category !== "SYSTEM_DESIGN").map(row => ({ ...row, label: labels[row.category] }));
  return <section className="card performance-panel" aria-labelledby="performance-title">
    <div className="progress-panel-title"><h2 id="performance-title">Performance</h2></div>
    <div className="performance-switch" role="group" aria-label="Compare performance">
      <button type="button" aria-pressed={!design} onClick={() => setDesign(false)}>Mock interviews</button>
      <button type="button" aria-pressed={design} onClick={() => setDesign(true)}>System design</button>
    </div>
    <div className="performance-bars">
      {rows.map(row => <div key={row.label}>
        <div className="performance-label">
          <strong>{row.label}</strong><small>{row.scored} scored</small>
          <b>{formatted(row.average)} <small>/ 10</small></b>
        </div>
        <div className="performance-track" aria-hidden="true"><div style={{ width: (row.average ?? 0) * 10 + "%" }} /></div>
      </div>)}
    </div>
    <button type="button" className="text-button" disabled={busy} onClick={design ? onDesign : onNew}>
      {design ? "Practice system design" : "Practice a mock interview"} <ArrowRight size={15} />
    </button>
  </section>;
}
