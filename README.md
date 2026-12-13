# Interview Lab

I built Interview Lab to practice answering interview questions for a specific role and to get feedback I can use before the next round. It also gives me a place to work through a system design problem from requirements to a final walkthrough.

## What I can practice

- **Mock interviews.** I can upload a PDF, DOCX, or TXT résumé, or paste the text, then add a job description. I pick Technical, Behavioral, or Balanced and choose 3, 5, or 7 main questions. Each main question gets one follow-up.
- **System design.** I choose Easy, Medium, or Hard and work through one scenario in 13 stages. The report includes a published architecture diagram and a walkthrough. When the scenario has no direct match, the app shows a related reference.
- **Answers and feedback.** I can listen to questions and type my answers, or dictate them in a supported browser. The report scores each question or design stage out of 10 and shows the overall average under **Practice next**. I can resume an interview or reread a report from **Session history**.

## How I built it

The `frontend/` is a Next.js app with React and TypeScript. The `backend/` is a Java 17 Spring Boot API that handles interview progression, scoring, and persistence. I use Spring Data JPA and Flyway, with H2 for a quick local run and PostgreSQL when I want to work against a separate database server.

I save the final answer before sending it for scoring. If the model times out, I can reopen the saved session and retry feedback instead of redoing the interview.

## Run it locally

For a fresh checkout, use JDK 17, Node.js 20.9 or later, and pnpm. Install the frontend dependencies once from the project root.

```powershell
pnpm --dir frontend install --frozen-lockfile
```

### Windows shortcut with PostgreSQL and Gemini

Double-click [Start-InterviewLab-Gemini.cmd](Start-InterviewLab-Gemini.cmd). It starts PostgreSQL on `5434`, Spring Boot on `8081`, and Next.js on `3000`. Enter your Gemini key in the masked prompt if it asks, then open [Interview Lab](http://127.0.0.1:3000/) when the launcher says it is ready. Keep the window open while practicing and press Ctrl+C when you’re done.

The shortcut runs [Start-InterviewLab.ps1](Start-InterviewLab.ps1) and writes startup logs to `.interview-lab/logs/`. It needs [native PostgreSQL 17 binaries](https://www.postgresql.org/download/windows/) from the project-local runtime, a standard installation, or a location set with `INTERVIEW_POSTGRES_BIN`. If the app is already running in separate terminals, close those instances first to free the ports.

### Quick Demo run with H2

Leave both AI key variables unset to use the built-in Demo. From the project root, open two PowerShell windows.

**Backend**

```powershell
cd .\backend
.\gradlew.bat bootRun
```

**Frontend**

```powershell
cd .\frontend
pnpm dev
```

Open [Interview Lab](http://127.0.0.1:3000/) and choose **Use sample** with 3 main questions. It’s the quickest way to see the whole flow.

### AI settings

- **Gemini.** Get a key from [Google AI Studio](https://aistudio.google.com/apikey). The shortcut prompts for it, or I can set `GEMINI_API_KEY` in the backend terminal before running Gradle. The default model is `gemini-3.1-flash-lite`. Use `GEMINI_MODEL` to choose another model that supports structured output.
- **OpenAI.** Set `OPENAI_API_KEY` in the backend terminal with `GEMINI_API_KEY` unset. The default model is `gpt-4.1-mini`, which can be overridden with `OPENAI_MODEL`.

With both keys set, new sessions use Gemini. Existing sessions keep the provider they started with. I check the configured provider before starting a new session.

```powershell
(Invoke-RestMethod http://127.0.0.1:8081/api/status).mode
```

### PostgreSQL through Docker

[Compose](compose.yaml) is another way to run just the database. With the native launcher stopped, run this from the project root, then start the frontend separately as shown above.

```powershell
$env:INTERVIEW_DB_PASSWORD = 'interview-local'
docker compose up -d --wait postgres
$env:INTERVIEW_DB_URL = 'jdbc:postgresql://127.0.0.1:5434/interview_lab'
$env:INTERVIEW_DB_USER = 'interview'
cd .\backend
.\gradlew.bat bootRun
```

## Local data

I built this for local practice. Session access is scoped to the browser’s workspace key, so clearing site data also removes that browser’s access to its saved sessions. H2, native PostgreSQL, and Docker PostgreSQL each have their own session history.

When using Gemini or OpenAI, the selected provider receives the résumé and job description for question planning, plus answer text for follow-ups and feedback. I can review and edit the extracted résumé before starting the interview. [Gemini API data terms](https://ai.google.dev/gemini-api/docs/terms)

## Credits

I used [Web Dev Simplified’s AI-powered job prep project](https://github.com/WebDevSimplified/ai-powered-job-prep) as a reference for the interview flow. The system design reports link to the original diagram publishers and their licenses.
