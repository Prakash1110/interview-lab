"use client";

import { ArrowUpRight, BookmarkPlus, BriefcaseBusiness, FileText, Pencil, Plus, Trash2, Upload, X } from "lucide-react";
import { useEffect, useRef, useState, type FormEvent } from "react";
import { accountRequest, type Viewer } from "./auth";

type Kind = "RESUME" | "JOB_DESCRIPTION";
type Summary = { id: string; name: string; kind: Kind; updatedAt: string };
type Saved = Summary & { content: string };
type Draft = { id?: string; kind: Kind; name: string; content: string };
type Library = ReturnType<typeof useLibrary>;
const names = { RESUME: "résumé", JOB_DESCRIPTION: "job description" };
const date = new Intl.DateTimeFormat(undefined, { month: "short", day: "numeric", year: "numeric" });

export async function extractDocument(viewer: Viewer, file: File) {
  if (file.size > 10 * 1024 * 1024) throw new Error("Choose a file smaller than 10 MB.");
  const body = new FormData();
  body.append("file", file);
  const { text } = await accountRequest<{ text: string }>(viewer, "/resumes/extract", { method: "POST", body });
  return text;
}

export function useLibrary(viewer: Viewer, active: boolean, onUse: (item: Saved) => void) {
  const [items, setItems] = useState<Summary[]>();
  const [draft, setDraft] = useState<Draft>();
  const [error, setError] = useState("");
  const [message, setMessage] = useState("");
  const [pending, setPending] = useState(false);
  const [revision, setRevision] = useState(0);

  useEffect(() => {
    if (!active) return;
    const request = new AbortController();
    accountRequest<Summary[]>(viewer, "/documents", { signal: request.signal })
      .then(list => { if (!request.signal.aborted) setItems(list); })
      .catch(() => { if (!request.signal.aborted) setError("Couldn’t load saved documents."); });
    return () => request.abort();
  }, [viewer, active, revision]);

  function clear() {
    setError("");
    setMessage("");
  }

  async function open(id: string, edit: boolean) {
    if (pending || !id) return;
    clear();
    setPending(true);
    try {
      const item = await accountRequest<Saved>(viewer, "/documents/" + id);
      if (edit) setDraft(item);
      else onUse(item);
    } catch (problem) {
      setError(problem instanceof Error ? problem.message : "Couldn’t open that document.");
    } finally {
      setPending(false);
    }
  }

  async function change(value: Draft, remove = false) {
    const path = "/documents" + (value.id ? "/" + value.id : "");
    const { name, kind, content } = value;
    if (remove) {
      await accountRequest<void>(viewer, path, { method: "DELETE" });
      setMessage("Document deleted.");
    } else {
      await accountRequest<Saved>(viewer, path, {
        method: value.id ? "PUT" : "POST", body: JSON.stringify({ name, kind, content }),
      });
      setMessage("Saved “" + name.trim() + "”.");
    }
    setDraft(undefined);
    setRevision(current => current + 1);
  }

  return {
    items, pending, open, clear, error,
    create(kind: Kind, content = "", name = "") {
      clear();
      setDraft({ kind, content, name: name.slice(0, 100) });
    },
    notice: error ? <div className="error" role="alert">{error}{" "}
      <button className="text-button" type="button" onClick={() => { clear(); setRevision(current => current + 1); }}>Reload documents</button>
    </div> : message ? <p className="notice library-message" role="status">{message}</p> : null,
    editor: draft && <DocumentEditor initial={draft} viewer={viewer} onClose={() => setDraft(undefined)} onChange={change} />,
  };
}

export function SavedDocuments({ library, disabled }: { library: Library; disabled: boolean }) {
  return <section className="library" aria-labelledby="saved-title">
    <h2 id="saved-title">Saved documents</h2>
    {library.notice}
    <div className="library-columns">
      {(["RESUME", "JOB_DESCRIPTION"] as const).map(kind => {
        const Icon = kind === "RESUME" ? FileText : BriefcaseBusiness;
        const list = library.items?.filter(item => item.kind === kind);
        return <section key={kind} className="card library-group">
          <div className="library-heading">
            <Icon size={18} />
            <h3>{kind === "RESUME" ? "Résumés" : "Job descriptions"}</h3>
            <button type="button" className="text-button" onClick={() => library.create(kind)}
              aria-label={"Add " + names[kind]} disabled={disabled}><Plus size={16} /> Add</button>
          </div>
          {list === undefined ? <p className="muted">{library.error ? "Documents unavailable." : "Loading documents…"}</p>
            : !list.length ? <p className="muted">{kind === "RESUME" ? "Save a résumé to reuse it across applications." : "Keep the roles you’re practicing for here."}</p>
            : <ul>{list.map(item => <li key={item.id}>
              <div><strong title={item.name}>{item.name}</strong><small>{date.format(new Date(item.updatedAt))}</small></div>
              <button type="button" className="icon-button" aria-label={"Edit " + item.name} title="Edit or delete"
                disabled={disabled} onClick={() => void library.open(item.id, true)}><Pencil size={15} /></button>
              <button type="button" className="text-button" aria-label={"Use " + item.name} disabled={disabled}
                onClick={() => void library.open(item.id, false)}>Use <ArrowUpRight size={14} /></button>
            </li>)}</ul>}
        </section>;
      })}
    </div>
  </section>;
}

export function DocumentTools({ library, kind, name, content, disabled }: {
  library: Library; kind: Kind; name: string; content: string; disabled: boolean;
}) {
  const items = library.items?.filter(item => item.kind === kind);
  return <div className="document-tools">
    {items && items.length > 0 && <select aria-label={"Use saved " + names[kind]} value="" disabled={disabled}
      onChange={event => void library.open(event.target.value, false)}>
      <option value="">Use saved {names[kind]}</option>
      {items.map(item => <option value={item.id} key={item.id}>{item.name}</option>)}
    </select>}
    <button type="button" className="text-button" onClick={() => library.create(kind, content, name)}
      disabled={disabled || !content.trim()}><BookmarkPlus size={15} /> Save {names[kind]}</button>
  </div>;
}

function DocumentEditor({ initial, viewer, onClose, onChange }: {
  initial: Draft; viewer: Viewer; onClose: () => void; onChange: (doc: Draft, remove?: boolean) => Promise<void>;
}) {
  const dialog = useRef<HTMLDialogElement>(null);
  const upload = useRef<HTMLInputElement>(null);
  const [name, setName] = useState(initial.name);
  const [content, setContent] = useState(initial.content);
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const type = names[initial.kind];

  useEffect(() => {
    const node = dialog.current!;
    node.showModal();
    node.querySelector("input")?.focus();
    return () => node.close();
  }, []);

  async function run(task: () => Promise<void>) {
    if (busy) return;
    setBusy(true);
    setError("");
    try { await task(); }
    catch (problem) { setError(problem instanceof Error ? problem.message : "Please try again."); }
    finally { setBusy(false); }
  }

  function extract(file: File) {
    if (content.trim() && !window.confirm("Replace the text in this editor with the uploaded file?")) return;
    void run(async () => {
      setContent(await extractDocument(viewer, file));
      if (!name.trim()) setName(file.name.replace(/\.[^.]+$/, "").slice(0, 100));
    });
  }

  function save(event: FormEvent) {
    event.preventDefault();
    if (!name.trim()) return setError("Give this document a name.");
    if (content.trim().length < 30 || content.length > 16000) return setError("Use between 30 and 16,000 characters.");
    void run(() => onChange({ ...initial, name, content }));
  }

  return <dialog className="document-editor" ref={dialog} aria-labelledby="editor-title"
    onCancel={event => { event.preventDefault(); if (!busy) onClose(); }}>
    <form onSubmit={save}>
      <div className="library-heading">
        <h2 id="editor-title">{initial.id ? "Edit " : "Save "}{type}</h2>
        <button type="button" className="icon-button" onClick={onClose} disabled={busy} aria-label="Close editor"><X size={19} /></button>
      </div>
      <label className="field-label" htmlFor="document-name">Document name</label>
      <input id="document-name" value={name} maxLength={100} required disabled={busy}
        placeholder={initial.kind === "RESUME" ? "e.g. Java backend résumé" : "e.g. Backend Engineer at Acme"}
        onChange={event => setName(event.target.value)} />
      <div className="library-heading">
        <label className="field-label" htmlFor="document-content">Document text</label>
        <input type="file" ref={upload} hidden accept=".pdf,.docx,.txt" aria-label="Upload document" onChange={event => {
          const file = event.currentTarget.files?.[0];
          event.currentTarget.value = "";
          if (file) extract(file);
        }} />
        <button type="button" className="text-button" disabled={busy} onClick={() => upload.current?.click()}>
          <Upload size={15} /> Upload file
        </button>
      </div>
      <textarea id="document-content" rows={9} required maxLength={16000} disabled={busy} value={content}
        placeholder={"Paste your " + type + " or upload a PDF, DOCX or TXT file."} onChange={event => setContent(event.target.value)} />
      <div className="library-heading editor-hint"><small>Only the text is saved to your library.</small>
        <small>{content.length.toLocaleString()} / 16,000</small></div>
      {error && <div className="error" role="alert">{error}</div>}
      <div className="editor-actions">
        {initial.id && <button type="button" className="text-button remove-document" disabled={busy} onClick={() => {
          if (window.confirm("Delete “" + initial.name + "” from your library? Your interviews will stay unchanged."))
            void run(() => onChange(initial, true));
        }}><Trash2 size={15} /> Delete</button>}
        <button type="button" className="text-button" onClick={onClose} disabled={busy}>Cancel</button>
        <button type="submit" className="primary" disabled={busy}>{busy ? "Working…" : initial.id ? "Save changes" : "Save document"}</button>
      </div>
    </form>
  </dialog>;
}
