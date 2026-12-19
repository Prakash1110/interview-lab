"use client";

import { ArrowRight, AudioLines, MessageSquare, Network } from "lucide-react";
import { useState, type FormEvent } from "react";
import { authenticate } from "./auth";
import { ApiError } from "./client";

export function AuthScreen({ loading, notice }: { loading: boolean; notice: string }) {
  const [action, setAction] = useState<"login" | "register">("login");
  const [name, setName] = useState("");
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<Error | null>(null);
  const registering = action === "register";
  const loginFailed = !registering && error instanceof ApiError && error.status === 401;

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (busy) return;
    if (registering && !name.trim()) {
      setError(new Error("Enter a display name."));
      return;
    }
    if ((registering && Array.from(password).length < 8) || new TextEncoder().encode(password).length > 72) {
      setError(new Error("Use a password of at least 8 characters and no more than 72 UTF-8 bytes."));
      return;
    }
    setBusy(true);
    setError(null);
    try {
      await authenticate(action, email.trim(), password, name);
    } catch (problem) {
      setError(problem instanceof Error ? problem : new Error("Unable to sign in. Try again."));
    } finally {
      setBusy(false);
    }
  }

  function switchAction() {
    setAction(registering ? "login" : "register");
    setPassword("");
    setError(null);
  }

  const switchButton = (
    <button className="text-button" type="button" onClick={switchAction} disabled={busy}>
      {registering ? "Sign in" : "Create an account"}
    </button>
  );

  return (
    <main className="auth-page">
      <div className="auth-layout">
        <section className="auth-intro" aria-labelledby="auth-brand">
          <div className="auth-brand"><span className="brand-mark"><AudioLines size={22} aria-hidden="true" /></span> Interview Lab</div>
          <h1 id="auth-brand">Practice for your next interview</h1>
          <p>Pick up where you left off and review feedback from past sessions.</p>
          <ul>
            <li><MessageSquare size={19} aria-hidden="true" /> Mock interviews tailored to your résumé</li>
            <li><Network size={19} aria-hidden="true" /> Guided system design practice</li>
          </ul>
        </section>
        <section className="card auth-form" aria-labelledby="auth-form-title">
          <h2 id="auth-form-title">{loading ? "Checking your session" : registering ? "Create your account" : "Sign in"}</h2>
          {loading ? <p role="status">Opening your practice workspace…</p> : <>
            {registering && <p>You can import guest sessions from this browser after signing up.</p>}
            {loginFailed ? (
              <div className="error" role="alert">
                <div>New here? {switchButton}</div>
                Already registered? Check your email and password.
              </div>
            ) : (
              <>
                <p className="auth-switch">
                  {registering ? "Already have an account?" : "New to Interview Lab?"}{" "}{switchButton}
                </p>
                {(error || notice) && <div className="error" role="alert">{error?.message || notice}</div>}
              </>
            )}
            <form onSubmit={submit}>
              {registering && <>
                <label className="field-label" htmlFor="auth-name">Display name</label>
                <input id="auth-name" autoComplete="name" maxLength={80} required
                  disabled={busy} value={name} onChange={event => setName(event.target.value)} />
              </>}
              <label className="field-label" htmlFor="auth-email">Email</label>
              <input id="auth-email" type="email" autoComplete="username" maxLength={254} required
                disabled={busy} value={email} onChange={event => setEmail(event.target.value)} />
              <label className="field-label" htmlFor="auth-password">Password</label>
              <input id="auth-password" type="password" autoComplete={registering ? "new-password" : "current-password"}
                aria-describedby={registering ? "auth-password-hint" : undefined} required minLength={registering ? 8 : undefined}
                disabled={busy} value={password} onChange={event => setPassword(event.target.value)} />
              {registering && <small id="auth-password-hint">Use at least 8 characters.</small>}
              <button type="submit" className="primary full" disabled={busy}>
                {busy ? (registering ? "Creating account…" : "Signing in…") : (registering ? "Create account" : "Sign in")}
                <ArrowRight size={17} aria-hidden="true" />
              </button>
            </form>
          </>}
        </section>
      </div>
    </main>
  );
}
