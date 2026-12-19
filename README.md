# Interview Lab

![Java](https://img.shields.io/badge/Java_17-ED8B00?style=for-the-badge&logo=openjdk&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring_Boot-6DB33F?style=for-the-badge&logo=springboot&logoColor=white)
![React](https://img.shields.io/badge/React-20232A?style=for-the-badge&logo=react&logoColor=61DAFB)
![Next.js](https://img.shields.io/badge/Next.js-000000?style=for-the-badge&logo=nextdotjs&logoColor=white)
![PostgreSQL](https://img.shields.io/badge/PostgreSQL-316192?style=for-the-badge&logo=postgresql&logoColor=white)
![Gemini AI](https://img.shields.io/badge/Gemini_AI-4285F4?style=for-the-badge&logo=google&logoColor=white)
![OpenAI](https://img.shields.io/badge/OpenAI-166B58?style=for-the-badge)
![JWT](https://img.shields.io/badge/JWT-000000?style=for-the-badge&logo=jsonwebtokens&logoColor=white)

Interview Lab is an AI-powered interview practice platform built with Java, Spring Boot, Next.js, React, and PostgreSQL. Upload a résumé, paste a job description, and practice technical or behavioral questions tailored to the role. Each main question gets one follow-up based on your answer. The final report scores each pair out of 10 and suggests what to practice next.

I built Interview Lab to practice the questions that come after I describe a project. If I say I built an inventory API, how would I stop two shoppers from reserving the last item? How would I test it under load? The system design section takes a problem like this through 13 stages, from clarifying requirements to defending the design.

## Highlights

- Built a Spring Boot REST API for résumé matching, mock interviews, system design practice, and feedback.
- Protected each user's documents, interviews, and scores with Spring Security, JWT access tokens, and BCrypt password hashing.
- Saved each main answer before requesting its follow-up so a failed provider call can be retried without retyping the answer.
- Moved scoring into a database-backed queue with up to 10 parallel workers. Users can close the tab and return to the report later.
- Integrated Gemini and OpenAI through separate adapters. Both share response validation and have independent rate limits and circuit breakers.
- Used indexed SQL queries to calculate dashboard averages and trends without loading every interview transcript.

## Architecture

```text
Next.js + React frontend
        |
        | REST / JSON + JWT
        v
Spring Boot API ------> Spring Data JPA + JDBC ------> PostgreSQL or H2
        |                                                    |
        | Matching, questions and follow-ups                 | Scoring jobs
        v                                                    v
Provider registry <----------------------------------- Feedback workers
        |
        +----> Gemini API / OpenAI API / Local Demo
```

## Project Metrics

- **3 interview modes** — Technical, Behavioral, and Balanced
- **3, 5, or 7 main questions** — 6, 10, or 14 answers including follow-ups
- **13 design stages** across Easy, Medium, and Hard challenges
- **2 scoring scales** — résumé match out of 100 and interview feedback out of 10
- **1,000 interviews scored** and **3,000 follow-ups saved** in a local [simulated load test](#testing)

## Features

- Create an account, sign in, edit your display name, and access your own session history.
- Upload a PDF, DOCX, or TXT résumé up to 10 MB, or paste the text directly.
- Compare a résumé with a job description and review matching evidence, missing skills, and suggested edits.
- Save multiple résumés and job descriptions, or reuse the inputs from a previous interview.
- Listen to questions and dictate answers in supported browsers. On Windows, focus **Your answer** and press **Win + H** if browser dictation is unavailable.
- Resume unfinished interviews, retry failed follow-ups, and rescore saved answers.
- Compare technical, behavioral, and system design results across the last 10 or 30 scores. Filter AI and Demo sessions separately.
- Review a published architecture diagram and walkthrough after a design challenge. If there’s no exact match, the app shows a related design.

## Screenshots

These screenshots follow a sample account in Demo mode.

### Login

![Sign in to Interview Lab or create an account](screenshots/login.png)

### Dashboard

![Completed interviews, average score, recent trends, and saved documents](screenshots/dashboard.png)

### Résumé Match

![Backend Engineer résumé match with Java flagged as a gap](screenshots/resume-match.png)

The sample résumé mentions Spring Boot, REST APIs, and PostgreSQL. It leaves out Java, so the local matcher finds three of four terms and gives it **75/100**.

### Mock Interview

![Technical question about implementing and testing a Spring Boot feature](screenshots/mock-interview.png)

### Follow-Up Question

![Follow-up asking which edge case to test first, with voice controls](screenshots/follow-up.png)

### Interview Feedback

![Feedback for three questions with an overall score of 8 out of 10](screenshots/feedback.png)

The three question pairs earned **10, 6, and 8**. Their average is **8/10**. This score reflects the answers in this session. The résumé match measures how closely the submitted text fits the job description.

### System Design

![Stage five of a parcel tracking challenge, defining the APIs](screenshots/system-design.png)

## System Architecture

```mermaid
flowchart LR
    User[Candidate] -->|Browser| UI[Next.js + React]
    UI -->|REST / JSON + JWT| API
    subgraph Spring["Spring Boot"]
        API[Spring Security + REST controllers] --> Service[Interview and matching services]
        Service -->|Match cache| Cache[Caffeine]
        Service -->|Questions and matching| Providers[Provider registry]
        Worker[Feedback workers] -->|Scoring| Providers
        Providers --> Demo[Local Demo]
        Providers --> Client[Model client + Resilience4j]
    end
    Service -->|JPA and JDBC| DB[(PostgreSQL or H2)]
    DB -->|Due jobs| Worker
    Worker -->|Saved reports| DB
    Client -->|Gemini adapter| Gemini[Gemini API]
    Client -->|OpenAI adapter| OpenAI[OpenAI API]
```

### Request Flow

1. Next.js forwards `/api` requests to Spring Boot. Spring Security verifies the access token for protected endpoints.
2. `InterviewController` validates the setup, requests a plan, and saves the interview with its first question. The browser receives `201 Created` when the question is ready.
3. `FollowUpService` saves the main answer and claims its turn in one transaction. It calls the provider after the transaction ends and normally returns the follow-up in the same HTTP response.
4. Replaying the same answer returns the current session. Changing an accepted answer returns `409 Conflict`. Only the active attempt can save a follow-up for that turn.
5. `EvaluationJobs` saves the last answer and its scoring job together. The API returns `202 Accepted`.
6. An `EvaluationWorker` claims the job, calls the saved provider, and stores the completed report. The browser checks the evaluation endpoint until the report is ready.
7. `InterviewReports` groups completed sessions by interview type and design difficulty. The dashboard includes zero scores in the average and counts unscored reports only toward completions.

<details>
<summary>Provider selection, retries, and recovery</summary>

- **Strategy.** `ProviderRegistry` selects Gemini, OpenAI, or Demo for new interviews, in that order. Each implements `InterviewProvider`. A saved interview keeps its original provider.
- **Adapter.** `GeminiAdapter` and `OpenAiAdapter` handle the different HTTP formats. `ModelClient` manages timeouts and retries.
- **Provider limits.** `ProviderCapacity` separates live calls from scoring with Resilience4j bulkheads. At the default limit of 60 requests per minute, scoring can use up to 48. Limits apply per provider and backend process. Each outbound attempt consumes capacity.
- **Recovery.** A worker claim expires after 150 seconds. A stale response cannot overwrite a newer result. An interrupted call can still incur a second provider charge. Reopen **Session history** and choose **Retry follow-up** or **Retry feedback** to continue from saved answers.
- **Scoring retries.** Temporary failures normally retry after 5 and 20 seconds. A local capacity refusal reschedules the job without spending a scoring attempt. If a saved provider is missing, restore its key before retrying.

</details>

## Tech Stack

| Layer | Technologies |
| --- | --- |
| Frontend | Next.js 16, React 19, TypeScript, Lucide, browser speech APIs |
| Backend | Java 17, Spring Boot 4, Spring MVC, Bean Validation, Spring scheduling |
| Security | Spring Security, JWT access tokens, BCrypt, rotating refresh tokens |
| Persistence | PostgreSQL 17, H2, Spring Data JPA, Hibernate, Spring JDBC, Flyway |
| AI integration | Gemini API, OpenAI API, Java HTTP client, Resilience4j, Caffeine |
| Document processing | Apache PDFBox, Apache POI |
| Testing | JUnit, Spring Boot Test, H2, PostgreSQL load tests with simulated AI responses |
| Build and local setup | Gradle Wrapper, pnpm, PowerShell, Docker Compose for PostgreSQL |

## Repository Structure

```text
interview-lab/
  frontend/
    src/app/                  Next.js pages, components, API client, and voice controls
  backend/
    src/main/java/            Controllers, security, providers, and feedback workers
    src/main/resources/       Application settings and Flyway SQL migrations
    src/test/java/            Unit and integration tests
  scripts/load-test/          Offline Gemini simulator and PostgreSQL test runner
  screenshots/                Screenshots from a sample account
  compose.yaml                Local PostgreSQL service and persistent volume
  Start-InterviewLab.ps1      Windows launcher for all three processes
  Start-InterviewLab-Gemini.cmd  Windows shortcut for Gemini
```

## Prerequisites

- JDK 17. The backend includes the Gradle Wrapper.
- Node.js 20.9 or newer and pnpm.
- For the Windows launcher, install [PostgreSQL 17](https://www.postgresql.org/download/windows/) and get a [Gemini API key](https://aistudio.google.com/apikey).
- For a local trial with H2 and Demo questions, follow [Manual Installation](#manual-installation). You can skip PostgreSQL, Docker, and provider keys.

## Quick Start With the Windows Launcher

1. Clone the repository and install the frontend dependencies.

   ```powershell
   git clone https://github.com/Prakash1110/interview-lab.git
   cd interview-lab
   pnpm --dir frontend install --frozen-lockfile
   ```

2. Start PostgreSQL, Spring Boot, and Next.js together from the project root.

   ```powershell
   .\Start-InterviewLab-Gemini.cmd
   ```

3. Enter your Gemini key at the masked prompt if asked. Leave the terminal open.
4. Open [Interview Lab](http://127.0.0.1:3000/), create an account, and select **New interview → Use sample → Analyze match**.
5. Choose **Technical**, select **3** main questions, and click **Start interview**. After six answers, check the overall score under **Practice next**.

| Service | Local address |
| --- | --- |
| Next.js frontend | [http://127.0.0.1:3000](http://127.0.0.1:3000/) |
| Spring Boot API | `http://127.0.0.1:8081/api` |
| Provider and scoring configuration | [GET /api/status](http://127.0.0.1:8081/api/status) |
| PostgreSQL | `127.0.0.1:5434` |

Press **Ctrl+C** in the launcher terminal to stop the app. The [launcher](Start-InterviewLab.ps1) writes logs to `.interview-lab/logs/`.

<details>
<summary>Windows ports and Java versions</summary>

- If Gradle finds Java 8, point `JAVA_HOME` at your JDK 17 folder and check `.\gradlew.bat --version` from `backend`.
- If PostgreSQL is outside the standard installation path, set `INTERVIEW_POSTGRES_BIN` to its `bin` directory.

If port `5434` is busy, you can use a different free port.

```powershell
powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File .\Start-InterviewLab.ps1 -Gemini -PostgresPort 5435
```

</details>

## Manual Installation

Start with the clone and dependency installation commands above. Use separate terminals for the backend and frontend. Stop the Windows launcher first if it is running.

### 1. Database

Spring Boot defaults to a file-based H2 database under `backend/data/`. For Demo with H2, continue to step 2.

To use PostgreSQL with Docker, run these commands from the project root in the backend terminal. [Docker Compose](compose.yaml) starts PostgreSQL only. The password below is the development default for a fresh local volume.

```powershell
$env:INTERVIEW_DB_PASSWORD = 'interview-local'
docker compose up -d --wait postgres
$env:INTERVIEW_DB_URL = 'jdbc:postgresql://127.0.0.1:5434/interview_lab'
$env:INTERVIEW_DB_USER = 'interview'
```

Stop this database with `docker compose down` from the root. The named volume preserves the data.

> H2, the Windows launcher, and Docker Compose use separate databases. If your history looks empty, check which database is running before creating another account.

### 2. Spring Boot API

Leave both provider keys unset for local Demo questions, or configure a key in the backend environment before starting Spring Boot.

```powershell
cd backend
.\gradlew.bat bootRun
```

On macOS or Linux, run `sh ./gradlew bootRun` from `backend/`.

### 3. Frontend

In the second terminal, start Next.js from the project root.

```powershell
pnpm --dir frontend dev
```

Open [Interview Lab](http://127.0.0.1:3000/). To try a design interview without uploading documents, select **System Design → Medium → Start design challenge**.

## Environment Variables

Set these in the environment of the relevant process before startup. Keep provider keys, database credentials, and JWT signing material out of Git and the browser.

### Spring Boot API

| Variable | Purpose | Default |
| --- | --- | --- |
| `INTERVIEW_PORT` | Spring Boot HTTP port | `8081` |
| `INTERVIEW_DB_URL` | JDBC connection URL | `jdbc:h2:file:./data/interview` |
| `INTERVIEW_DB_USER`, `INTERVIEW_DB_PASSWORD` | Database credentials | `sa` and an empty password for H2 |
| `INTERVIEW_JWT_SIGNING_KEY` | Base64-encoded 32-byte signing key | Generated at standalone startup |
| `INTERVIEW_AI_REQUESTS_PER_MINUTE` | AI request allowance per account | `20` |
| `INTERVIEW_EVALUATION_WORKERS` | Parallel feedback workers per process, from 1 to 10 | `10` |

### AI Providers

| Variable | Purpose | Default |
| --- | --- | --- |
| `GEMINI_API_KEY`, `OPENAI_API_KEY` | Enable remote providers | Unset, uses Demo |
| `GEMINI_MODEL` | Gemini model | `gemini-3.1-flash-lite` |
| `OPENAI_MODEL` | OpenAI model | `gpt-4.1-mini` |
| `GEMINI_REQUESTS_PER_MINUTE`, `OPENAI_REQUESTS_PER_MINUTE` | Request budget per provider | `60` each |
| `GEMINI_INTERACTIVE_CONCURRENCY`, `OPENAI_INTERACTIVE_CONCURRENCY` | Simultaneous live calls | `8` each |
| `GEMINI_FEEDBACK_CONCURRENCY`, `OPENAI_FEEDBACK_CONCURRENCY` | Simultaneous scoring calls | `10` each |

If both keys are set, new sessions use Gemini. Check `GET /api/status` to see the configured provider. The status endpoint reports configuration without making a model call.

### Frontend

```env
INTERVIEW_BACKEND_URL=http://127.0.0.1:8081
```

Next.js uses this URL for its `/api` proxy. Set it in the frontend terminal if the backend runs elsewhere.

## API Compatibility

The Next.js frontend proxies `/api` requests to Spring Boot. `GET /api/status` is public. Registration, login, refresh and logout require `X-Interview-Lab: 1`. All other routes require `Authorization: Bearer <accessToken>` and operate on the signed-in account.

| Method | Path | Purpose |
| --- | --- | --- |
| GET | `/api/status` | Read provider, cache, and scoring settings |
| POST | `/api/auth/register`, `/api/auth/login`, `/api/auth/refresh`, `/api/auth/logout` | Create an account, sign in, refresh access or sign out |
| PUT | `/api/auth/profile` | Update the display name |
| GET, POST | `/api/auth/legacy` | Preview or import guest sessions using `X-Workspace-Key` |
| GET | `/api/dashboard` | Read completion counts, averages and trends. Optional query values are `source=ALL`, `source=AI` and `source=DEMO` |
| GET, POST | `/api/documents` | List or save a résumé or job description |
| GET, PUT, DELETE | `/api/documents/{id}` | Read, edit or delete a saved document |
| POST | `/api/resumes/extract` | Extract text from the multipart field `file` |
| POST | `/api/match` | Compare a résumé with the target role and job description |
| POST | `/api/interviews`, `/api/system-design` | Create a mock or design interview and return the first question with `201 Created` |
| GET | `/api/interviews?page=0` | List session history |
| GET, DELETE | `/api/interviews/{id}` | Open or delete a session |
| GET | `/api/interviews/{id}/materials` | Reuse a previous mock interview’s inputs |
| POST | `/api/interviews/{id}/answers` | Submit `turnId` and `text`. Pending work returns `202 Accepted` |
| POST | `/api/interviews/{id}/follow-up` | Retry a failed follow-up using only the original `turnId` |
| GET | `/api/interviews/{id}/evaluation` | Check scoring progress |
| POST | `/api/interviews/{id}/score` | Score saved answers or retry a failed assessment |

### Authentication and Privacy

Spring Security checks a 15-minute JWT held in browser memory. A rotating HttpOnly refresh cookie keeps the session active for up to seven days. Signing out revokes the browser session.

Review extracted text before submitting it. A remote provider can receive résumé content, the job description, and relevant answers. Demo runs locally. Browser dictation may send audio to the browser's speech service. Editing a saved document leaves the copy in an existing interview intact.

<details>
<summary>Request limits and local storage</summary>

- Starting a session, generating a follow-up, requesting a fresh match, or manually requesting scoring uses the account budget. Status checks, automatic scoring retries, and cached matches do not use additional requests from that budget.
- Caffeine stores match reports for up to 15 minutes per process. Cache entries are scoped to the account, provider, model, role, and documents. Restarting clears the cache and request counters.
- A rate limit can return `429`. Busy provider slots or an open circuit can return `503`. Respect the `Retry-After` header before trying again.
- The Windows launcher protects the signing key with your Windows account and stores it in `.interview-lab/jwt-signing-key.dpapi`. Keep this directory private.

</details>

## Migration and Existing Interviews

1. Stop the previous backend and back up the database you use for practice.
2. Start the updated application against the same database. [Flyway](backend/src/main/resources/db/migration/) applies pending migrations on startup.
3. Migration `V8` builds summaries of older sessions in batches of 64. Migration `V9` adds indexes for history and score queries.
4. Sign in and reopen a completed session. Older reports without a numeric score support **Score saved answers**.

For guest sessions, use the original browser profile, site address, and database. Under **Import guest interview history**, verify the account and session count before importing. The browser keeps separate workspace keys for `localhost` and `127.0.0.1`.

## Testing

Run the backend tests and build the executable JAR from the repository root.

```powershell
cd backend
.\gradlew.bat test bootJar
cd ..
```

Run the frontend type check and production build.

```powershell
pnpm --dir frontend check
pnpm --dir frontend build
```

The backend tests cover account isolation, document storage, SQL analytics, duplicate answers, provider limits, and background scoring. `ScheduledScoringIntegrationTest` submits a complete interview and verifies that replaying the last answer preserves the saved score.

### Offline Load Testing

The runner in `scripts/load-test/` uses a temporary PostgreSQL cluster and an in-memory Gemini simulator. It needs no provider credentials. After building the JAR, run the capacity check from the project root on Windows.

```powershell
powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File .\scripts\load-test\Run.ps1 -CheckProviderLimits
```

In two local runs, 1,000 simulated users each completed three main questions and three follow-ups. The simulator waited 1.5 seconds for the plan, 1 second per follow-up, and 2 seconds for feedback. Both runs saved 3,000 follow-ups and recorded one completed scoring attempt per interview.

| Feedback workers | Median wait for feedback | 95th percentile wait | Unexpected HTTP or network errors |
| --- | ---: | ---: | ---: |
| 1 | 17 min 27 s | 33 min 13 s | 0 |
| 10 | 1 min 41 s | 3 min 11 s | 0 |

Wait time starts when the API accepts the final answer and ends when the client first sees the score. It includes queueing and one-second polling. Times are rounded to the nearest second. The two runs used different local builds with identical simulated delays. Real provider latency, quotas, and browser rendering are outside the measurement.

## Deployment Strategy

The included launcher targets local development. For a hosted deployment, run Next.js and Spring Boot as separate processes, connect Spring Boot to persistent PostgreSQL, and route browser requests through the Next.js proxy.

Both development servers bind to loopback by default. Configure service addresses for the target environment, use HTTPS, supply secrets through the host, and back up PostgreSQL before migrations. Account counters and provider limits are local to each backend process, so additional instances need coordinated quotas.

## Future Enhancements

- Prepare new interviews and follow-ups in the background with visible progress and cancellation.
- Show how individual skills change across repeated interviews for the same role.
- Export an interview transcript and feedback as a PDF.
- Track feedback queue depth, provider latency, and retry counts with Spring Boot Actuator and Micrometer.

## Repository Metadata

**Description** — AI-powered mock interviews, résumé matching, and system design practice with Java, Spring Boot, Next.js, PostgreSQL, Gemini, and OpenAI.

**Suggested topics** — `java`, `spring-boot`, `spring-security`, `postgresql`, `hibernate`, `nextjs`, `react`, `typescript`, `gemini`, `openai`, `resilience4j`, `mock-interview`, `system-design`

## Project Status

Interview Lab supports local practice with Demo, Gemini, or OpenAI. Question generation runs during the request. Final scoring runs in the background, and completed reports stay available in **Session history**.

The interview flow takes inspiration from [Web Dev Simplified's AI-powered job prep project](https://github.com/WebDevSimplified/ai-powered-job-prep). The [system design references](frontend/src/app/system-design-references.ts) link to the original diagram publishers and licenses.
