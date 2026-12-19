import { ApiError, request } from "./client";

export type Viewer = { id: string; email: string };
type Profile = Viewer & { name: string | null };
type AuthResponse = Profile & { accessToken: string; expiresIn: number };

const legacyWorkspaceKey = "interview-lab-workspace";
export const legacyActiveKey = "interview-lab-active";
const authEventKey = "interview-lab-auth-event";

// Keep the identity snapshot stable during profile edits. Pending requests check this exact reference.
let viewer: Viewer | null | undefined;
let displayName: string | undefined;
let nameRevision = 0;
let token: string | undefined;
let generation = 0;
let refreshing: Promise<void> | undefined;
const listeners = new Set<() => void>();

export const currentViewer = () => viewer;
export const currentName = () => displayName;
export const serverViewer = () => undefined;

export function subscribeAuth(listener: () => void) {
  listeners.add(listener);
  return () => { listeners.delete(listener); };
}

function reset(next: null | undefined) {
  generation++;
  token = undefined;
  refreshing = undefined;
  viewer = next;
  displayName = undefined;
  listeners.forEach(listener => listener());
}

function accept(result: AuthResponse, revision = nameRevision) {
  token = result.accessToken;
  if (viewer?.id !== result.id) {
    viewer = { id: result.id, email: result.email };
  }
  // A refresh started before a successful edit may still carry the prior name.
  if (revision === nameRevision) displayName = result.name?.trim() || undefined;
  listeners.forEach(listener => listener());
}

export async function updateName(expected: Viewer, name: string) {
  const result = await accountRequest<Profile>(expected, "/auth/profile", {
    method: "PUT", body: JSON.stringify({ name: name.trim() }),
  });
  if (expected !== viewer || result.id !== expected.id || !result.name?.trim()) {
    throw new Error("Could not confirm the updated name. Please try again.");
  }
  nameRevision++;
  displayName = result.name.trim();
  listeners.forEach(listener => listener());
}

function publish(action: "login" | "logout") {
  localStorage.setItem(authEventKey, action + ":" + crypto.randomUUID());
}

export function watchAuthTabs() {
  function changed(event: StorageEvent) {
    if (event.key !== authEventKey || !event.newValue || event.newValue !== localStorage.getItem(authEventKey)) return;
    if (event.newValue.startsWith("logout:")) {
      reset(null);
    } else if (event.newValue.startsWith("login:")) {
      reset(undefined);
      void restoreAuth();
    }
  }
  window.addEventListener("storage", changed);
  return () => window.removeEventListener("storage", changed);
}

function authRequest<T>(path: string, init?: RequestInit) {
  const headers = new Headers(init?.headers);
  headers.set("X-Interview-Lab", "1");
  return request<T>("/auth" + path, { ...init, headers });
}

async function serializeAuth<T>(work: () => Promise<T>): Promise<T> {
  return navigator.locks ? await navigator.locks.request("interview-lab-auth", work) : work();
}

function refresh(expected: Viewer | null | undefined) {
  if (refreshing) return refreshing;
  const started = generation;
  const operation = serializeAuth(async () => {
    if (started !== generation) return;
    try {
      const revision = nameRevision;
      const result = await authRequest<AuthResponse>("/refresh", { method: "POST" });
      if (started !== generation) return;
      if (expected && result.id !== expected.id) {
        reset(null);
        return;
      }
      accept(result, revision);
    } catch (error) {
      if (started !== generation) return;
      if (expected == null || (error instanceof ApiError && error.status === 401)) reset(null);
      throw error;
    }
  });
  refreshing = operation;
  void operation.finally(() => {
    if (refreshing === operation) refreshing = undefined;
  }).catch(() => {});
  return operation;
}

export async function restoreAuth() {
  if (viewer !== undefined) return;
  if (localStorage.getItem(authEventKey)?.startsWith("logout:")) {
    reset(null);
    return;
  }
  await refresh(undefined).catch(() => {});
}

export async function authenticate(action: "login" | "register", email: string, password: string, name?: string) {
  const started = generation;
  await serializeAuth(async () => {
    if (started !== generation) return;
    const result = await authRequest<AuthResponse>("/" + action, {
      method: "POST", body: JSON.stringify({ email, password, name: action === "register" ? name?.trim() : undefined }),
    });
    if (started !== generation) return;
    generation++;
    accept(result);
    publish("login");
  });
}

export async function signOut() {
  reset(null);
  const started = generation;
  publish("logout");
  await serializeAuth(async () => {
    if (started !== generation) return;
    await authRequest<void>("/logout", { method: "POST" });
  });
}

function requireViewer(expected: Viewer) {
  if (viewer !== expected || !token) throw new ApiError(401, "Sign in to continue.");
  return token;
}

export function legacyKey() {
  return localStorage.getItem(legacyWorkspaceKey);
}

export async function accountRequest<T>(expected: Viewer, path: string, init?: RequestInit): Promise<T> {
  const originalToken = requireViewer(expected);
  const run = (accessToken: string) => {
    const headers = new Headers(init?.headers);
    headers.set("Authorization", "Bearer " + accessToken);
    if (path === "/auth/legacy") {
      const workspace = legacyKey();
      if (workspace) headers.set("X-Workspace-Key", workspace);
      return authRequest<T>("/legacy", { ...init, headers });
    }
    return request<T>(path, { ...init, headers });
  };
  let result: T;
  try {
    result = await run(originalToken);
  } catch (error) {
    if (!(error instanceof ApiError) || error.status !== 401) throw error;
    if (requireViewer(expected) === originalToken) await refresh(expected);
    result = await run(requireViewer(expected));
  }
  requireViewer(expected);
  return result;
}
