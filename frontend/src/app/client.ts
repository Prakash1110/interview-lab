export type Focus = "BALANCED" | "TECHNICAL" | "BEHAVIORAL";
export type Mode = "DEMO" | "OPENAI" | "GEMINI";
export type DesignDifficulty = "EASY" | "MEDIUM" | "HARD";
export type DesignScenario = { difficulty: DesignDifficulty; title: string; brief: string };
export type Turn = { id: string; number: number; followUp: boolean; skill: string; question: string; answer: string | null };
export type Feedback = {
  summary: string;
  overallScore?: number | null;
  questions: { number: number; strength: string; improvement: string; score?: number | null }[];
  nextSteps: string[];
};
export type Evaluation = "QUEUED" | "PROCESSING" | "RETRYING" | "FAILED" | "COMPLETED";
export type Interview = {
  id: string;
  role: string;
  mode: Mode;
  questionCount: number;
  turns: Turn[];
  feedback: Feedback | null;
  followUpStatus?: "PROCESSING" | "FAILED" | null;
  evaluation?: Evaluation | null;
  design?: DesignScenario | null;
};
export type History = {
  id: string;
  role: string;
  mode: Mode;
  answered: number;
  total: number;
  completed: boolean;
  evaluation?: Evaluation | null;
  updatedAt: string;
  designDifficulty?: DesignDifficulty | null;
};

export class ApiError extends Error {
  constructor(readonly status: number, message: string) {
    super(message);
    this.name = "ApiError";
  }
}

export async function request<T>(path: string, init?: RequestInit): Promise<T> {
  const headers = new Headers(init?.headers);
  if (init?.body && !(init.body instanceof FormData)) headers.set("Content-Type", "application/json");
  const response = await fetch("/api" + path, { ...init, headers, credentials: "same-origin", cache: "no-store" });
  if (!response.ok) {
    const problem = await response.json().catch(() => null);
    throw new ApiError(response.status, problem?.detail ?? problem?.message ?? "The interview server could not complete the request. Try again.");
  }
  return response.status === 204 ? undefined as T : response.json();
}
