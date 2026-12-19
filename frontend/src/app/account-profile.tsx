import { ChevronDown, Mail, Pencil } from "lucide-react";
import { useEffect, useRef, useState, useSyncExternalStore, type FormEvent } from "react";
import { currentName, serverViewer, subscribeAuth, updateName, type Viewer } from "./auth";

function fallbackName(email: string) {
  const parts = email.split("@")[0].split("+")[0].split(/[._-]+/)
    .map(part => part.replace(/\d+$/, "")).filter(part => /^\p{L}[\p{L}\p{M}']*$/u.test(part));
  return parts.slice(0, 2).map(part => part[0].toUpperCase() + part.slice(1)).join(" ") || "My account";
}

export function AccountProfile({ viewer }: { viewer: Viewer }) {
  const savedName = useSyncExternalStore(subscribeAuth, currentName, serverViewer);
  const name = savedName || fallbackName(viewer.email);
  const words = name.split(/\s+/);
  const initials = [words[0], words.length > 1 ? words.at(-1)! : ""]
    .map(word => Array.from(word)[0]).join("").toUpperCase();
  const [open, setOpen] = useState(false);
  const [draft, setDraft] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const root = useRef<HTMLDivElement>(null);
  const trigger = useRef<HTMLButtonElement>(null);

  useEffect(() => {
    if (!open) return;
    function outside(event: Event) {
      if (event.target instanceof Node && !root.current?.contains(event.target)) setOpen(false);
    }
    function escape(event: KeyboardEvent) {
      if (event.key !== "Escape") return;
      setOpen(false);
      trigger.current?.focus();
    }
    document.addEventListener("pointerdown", outside);
    document.addEventListener("focusin", outside);
    document.addEventListener("keydown", escape);
    return () => {
      document.removeEventListener("pointerdown", outside);
      document.removeEventListener("focusin", outside);
      document.removeEventListener("keydown", escape);
    };
  }, [open]);

  async function save(event: FormEvent) {
    event.preventDefault();
    if (busy || !draft?.trim()) return;
    setBusy(true);
    setError("");
    try {
      await updateName(viewer, draft);
      if (root.current?.contains(document.activeElement)) trigger.current?.focus();
      setOpen(false);
    } catch (problem) {
      setError(problem instanceof Error ? problem.message : "Could not save your name. Try again.");
    } finally {
      setBusy(false);
    }
  }

  return <div className="account-profile" ref={root}>
    <button type="button" className="profile-trigger" ref={trigger} aria-expanded={open}
      aria-controls={open ? "account-details" : undefined} onClick={() => {
        if (!busy) { setDraft(null); setError(""); }
        setOpen(!open);
      }}>
      <span className="profile-initials" aria-hidden="true">{initials}</span>
      <span className="profile-name">{name}</span>
      <ChevronDown size={15} aria-hidden="true" />
    </button>
    {open && <section id="account-details" className="card profile-panel" aria-label="Account details">
      <strong>{name}</strong>
      <div className="profile-email"><Mail size={15} aria-hidden="true" />{viewer.email}</div>
      {draft === null ? <button type="button" className="text-button" onClick={() => setDraft(savedName ?? "")}>
        <Pencil size={14} aria-hidden="true" /> Edit name
      </button> : <form onSubmit={save}>
        <label className="field-label" htmlFor="profile-name">Display name</label>
        <input id="profile-name" required autoFocus autoComplete="name" maxLength={80} value={draft} disabled={busy}
          onChange={event => setDraft(event.target.value)} />
        {error && <p role="alert" className="error">{error}</p>}
        <div className="profile-actions">
          <button type="button" className="text-button" disabled={busy} onClick={() => {
            setDraft(null);
            setError("");
            trigger.current?.focus();
          }}>Cancel</button>
          <button type="submit" className="primary" disabled={busy || !draft.trim()}>
            {busy ? "Saving…" : "Save name"}
          </button>
        </div>
      </form>}
    </section>}
  </div>;
}
