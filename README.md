# Interview Lab

![Java 17](https://img.shields.io/badge/Java_17-B64B19?style=for-the-badge&logo=openjdk&logoColor=white)
![Spring Boot 4](https://img.shields.io/badge/Spring_Boot_4-397620?style=for-the-badge&logo=springboot&logoColor=white)
![Next.js 16](https://img.shields.io/badge/Next.js_16-151515?style=for-the-badge&logo=nextdotjs&logoColor=white)
![PostgreSQL](https://img.shields.io/badge/PostgreSQL-315F88?style=for-the-badge&logo=postgresql&logoColor=white)
![Apache Kafka](https://img.shields.io/badge/Apache_Kafka-333D47?style=for-the-badge&logo=apachekafka&logoColor=white)
![Redis](https://img.shields.io/badge/Redis-A32922?style=for-the-badge&logo=redis&logoColor=white)

Interview Lab turns a résumé and a job description into a mock interview. It asks one follow-up per question, scores your answers, and keeps a history of what to practice next. There’s also a separate 13-stage system design interview.

I built it to practice the questions that come after I describe a project. If I say I built an inventory API in Spring Boot, can I explain what happens when two customers try to reserve the last item? How would I test it?

[Quick start](#quick-start) · [Screenshots](#screenshots) · [Architecture](#architecture) · [Configuration](#configuration) · [REST API](#rest-api) · [Testing](#testing)

![Interview Lab dashboard showing ten completed practice sessions, a score trend and saved documents for a sample account](screenshots/dashboard.png)

## Features

| Practice area | What you can do |
| --- | --- |
| Résumé match | Upload a PDF, DOCX or TXT file up to 10 MB, or paste your résumé. Compare it with a job description to see a match estimate out of 100, supporting evidence, gaps and suggested edits. |
| Mock interviews | Choose Technical, Behavioral or Balanced. Pick 3, 5 or 7 main questions. Each gets one follow-up, so a three-question interview takes six answers. |
| System design | Pick Easy, Medium or Hard. Work through one scenario from requirements and capacity estimates to APIs, data modeling, scaling, failure recovery and security. Review a published architecture diagram and walkthrough. If there’s no exact match, the app shows a related design. |
| Voice controls | Listen to a question or dictate an answer in a supported browser. If dictation fails on Windows, focus **Your answer** and press **Win + H**. |
| Feedback | Review what worked and what to improve. Each main question and its follow-up share one score out of 10. Design sessions score each stage separately. **Practice next** shows the overall average. |
| Dashboard and history | Compare results by focus or design difficulty, explore the last 10 or 30 scores, and reopen unfinished sessions. Save named résumés and job descriptions or reuse the materials from a previous interview. |

## Screenshots

These screens use a sample account in Demo mode. Select an image to open it at full size.

| Sign in | Résumé match |
| :---: | :---: |
| [![Sign in or create an account](screenshots/login.png)](screenshots/login.png) | [![Sample résumé match with Java identified as a gap](screenshots/resume-match.png)](screenshots/resume-match.png) |
| **Technical question** | **Follow-up with voice controls** |
| [![First question about implementing and testing a Spring Boot feature](screenshots/mock-interview.png)](screenshots/mock-interview.png) | [![Follow-up asking which edge case to test first](screenshots/follow-up.png)](screenshots/follow-up.png) |
| **Interview feedback** | **System design** |
| [![Three scored questions and an overall score of eight out of ten](screenshots/feedback.png)](screenshots/feedback.png) | [![Defining APIs at stage five of the parcel tracking design challenge](screenshots/system-design.png)](screenshots/system-design.png) |

In this example, the résumé matched **3 of 4 terms (75/100)**. It mentioned Spring Boot, REST APIs and PostgreSQL but left out Java. The interview answers earned **8/10**, the average of 10, 6 and 8. These are practice estimates. Neither score predicts a hiring decision.

## Architecture

I kept the interview logic and the scoring worker in one Spring Boot application. After you submit a main answer, the API returns the follow-up in the same request. Final feedback runs in the background, so you can close the tab once the app accepts your last answer.

```mermaid
flowchart TD
    UI["Next.js and React"] -->|"/api requests"| API
    subgraph Spring["Spring Boot"]
        API["Spring Security and REST controllers"] --> App["Interview and matching services"]
        Dispatch["Outbox dispatcher"] -->|Local delivery| Worker["Scoring worker"]
    end
    App -->|Sessions, answers and jobs| DB[("PostgreSQL or H2")]
    App -->|Match reports and request limits| Cache["Redis or local Caffeine cache"]
    App -->|Questions and résumé analysis| AI["Gemini, OpenAI or Demo"]
    DB -->|Pending events| Dispatch
    Dispatch -->|Optional| Kafka["Apache Kafka"]
    Kafka -->|Event IDs| Worker
    Worker -->|Assessment| AI
    Worker -->|Saved feedback| DB
```

### How feedback survives a provider failure

1. On the final answer, Spring commits the answer, a scoring job and an outbox event in one transaction. The API returns `202 Accepted`.
2. The [dispatcher](backend/src/main/java/com/example/interview/EvaluationDispatcher.java) delivers the event locally or publishes it to Kafka. Kafka messages carry interview and event IDs only. The answers stay in the database.
3. The [worker](backend/src/main/java/com/example/interview/EvaluationWorker.java) claims the job and calls the provider outside the database transaction. It saves the report and completion state together.
4. The browser polls `GET /api/interviews/{id}/evaluation`. You can also return through **Session history**. If scoring fails, fix the cause and choose **Retry feedback** or **Retry scoring** to use the saved answers.

<details>
<summary>Retries, duplicate events and broker outages</summary>

The [job store](backend/src/main/java/com/example/interview/EvaluationJobs.java) prevents a duplicate delivery from claiming an active or completed job. A worker’s claim expires after 150 seconds. A stale worker cannot overwrite a newer result. A crash between a provider response and a database commit can still cause a second provider call.

Temporary failures retry after 5 and 20 seconds. Invalid provider settings skip those retries. In Kafka mode, unpublished events wait in the outbox during a broker outage. Normal events go to `interview-lab.evaluations.v1` and failed jobs send their IDs to `interview-lab.evaluations.dlt.v1`.

</details>

## Tech stack

| Layer | Technologies |
| --- | --- |
| Frontend | Next.js 16, React 19, TypeScript, Lucide, browser speech APIs |
| Backend | Java 17, Spring Boot 4, Spring MVC, Bean Validation, Gradle |
| Authentication | Spring Security, JWT, BCrypt, rotating refresh tokens |
| Persistence | PostgreSQL 17 or file-based H2, Spring Data JPA, Hibernate, Flyway |
| Background work and caching | Spring Kafka, Redis, Caffeine, Resilience4j |
| Interview content | Gemini, OpenAI, local Demo rules, Apache PDFBox and Apache POI |
| Testing | JUnit, Spring Boot Test, Java HTTP client, optional Kafka and Redis integration tests |

<details>
<summary>Repository structure</summary>

```text
interview-lab/
├── backend/
│   ├── src/main/java/com/example/interview/   REST API, security and scoring
│   ├── src/main/resources/db/migration/        Flyway schema changes
│   └── src/test/java/com/example/interview/   Unit and integration tests
├── frontend/src/app/                         Pages, components and API client
├── screenshots/                              Demo screenshots
├── compose.yaml                              PostgreSQL, Kafka and Redis
├── Start-InterviewLab.ps1                    Windows launcher
└── Start-InterviewLab-Gemini.cmd             Gemini shortcut
```

</details>

## Quick start

Install **JDK 17**, **Node.js 20.9+** and **pnpm**. The backend includes the Gradle wrapper. For a fresh checkout, run the following commands. If you already have the project, run just the install command from its root.

```powershell
git clone https://github.com/Prakash1110/interview-lab.git
cd interview-lab
pnpm --dir frontend install --frozen-lockfile
```

### Try Demo mode without an API key

Open two terminals at the project root. Leave the provider, database, Redis and Kafka variables unset. The backend uses local practice rules and saves sessions to H2 under `backend/data/`.

**Terminal 1** starts Spring Boot.

```powershell
cd backend
.\gradlew.bat bootRun
```

On macOS or Linux, use `cd backend && sh ./gradlew bootRun` instead.

**Terminal 2** starts Next.js.

```powershell
pnpm --dir frontend dev
```

1. Open [Interview Lab](http://127.0.0.1:3000/) and create an account with a display name, email and password.
2. Select **New interview → Use sample → Analyze match** to try the Backend Engineer example.
3. Choose **Technical** and **3** main questions, then select **Start interview**. Submit all six answers and check the overall score under **Practice next**.
4. Open **Session history** to revisit the report. For a design problem, choose **System Design → Medium → Start design challenge**.

### Start with PostgreSQL and Gemini on Windows

Install [PostgreSQL 17](https://www.postgresql.org/download/windows/) and get a [Gemini API key](https://aistudio.google.com/apikey). Stop any standalone instances using ports `3000`, `8081` or `5434`. From the project root, run the [Windows shortcut](Start-InterviewLab-Gemini.cmd).

```powershell
.\Start-InterviewLab-Gemini.cmd
```

Enter the key at the masked prompt if asked. The [launcher](Start-InterviewLab.ps1) starts a local PostgreSQL instance, Spring Boot and Next.js. Open [Interview Lab](http://127.0.0.1:3000/) when it reports that the app is ready. Keep the window open and press **Ctrl+C** to stop. Startup logs are in `.interview-lab/logs/`.

<details>
<summary>Windows ports, Java versions and optional services</summary>

- If Gradle finds Java 8, point `JAVA_HOME` at your JDK 17 folder and check `.\gradlew.bat --version` from `backend`.
- If PostgreSQL is outside the standard installation path, set `INTERVIEW_POSTGRES_BIN` to its `bin` directory.
- The launcher looks for Kafka 4.1 under `KAFKA_HOME` or `C:\kafka`. It uses ports `9092` and `9093` and keeps broker data in `.interview-lab/kafka/`. Override the ports with `-KafkaPort` and `-KafkaControllerPort`.
- For portable Redis, place `redis-server.exe` and its companion DLLs in `.interview-lab/redis/`. I used the x64 MSYS2 [Windows community build](https://github.com/redis-windows/redis-windows/releases/tag/8.12.2). The launcher creates a temporary password and disables persistence. Use `-RedisPort` to change port `6379`.
- To use an existing broker or Redis instance, set its connection variable before starting the launcher. Without those services, the app uses a database worker and local caches.

If port `5434` is busy, you can use a different free port. This example also disables Kafka and Redis for the run, even if you configured external instances.

```powershell
powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File .\Start-InterviewLab.ps1 -Gemini -PostgresPort 5435 -NoKafka -NoRedis
```

</details>

### Run the data services with Docker Compose

[Compose](compose.yaml) starts PostgreSQL by default. The optional profiles add Kafka and Redis. Spring Boot and Next.js run in their own terminals. Stop the Windows launcher before using the same ports.

Run this in the backend terminal **from the project root**. The password below is the local development default for a new Compose volume.

```powershell
$env:INTERVIEW_DB_PASSWORD = 'interview-local'
docker compose --profile kafka --profile redis up -d --wait
$env:INTERVIEW_DB_URL = 'jdbc:postgresql://127.0.0.1:5434/interview_lab'
$env:INTERVIEW_DB_USER = 'interview'
$env:INTERVIEW_KAFKA_BOOTSTRAP_SERVERS = '127.0.0.1:9092'
$env:INTERVIEW_REDIS_URL = 'redis://127.0.0.1:6379'
cd backend
.\gradlew.bat bootRun
```

Start the frontend with `pnpm --dir frontend dev` from the project root in a second terminal. For PostgreSQL alone, use `docker compose up -d --wait postgres` and leave the Kafka and Redis variables unset.

> H2, the Windows launcher’s PostgreSQL instance and the Compose volume each have their own accounts and interview history. If your sessions appear to be missing, check which database you started.

## Configuration

Set environment variables in the terminal that starts the relevant process. Keep keys on the backend. Restart the process after changing a setting.

| Variable | Purpose and default |
| --- | --- |
| `GEMINI_API_KEY`, `GEMINI_MODEL` | Select Gemini. The default model is `gemini-3.1-flash-lite`. |
| `OPENAI_API_KEY`, `OPENAI_MODEL` | Select OpenAI when the Gemini key is unset. The default model is `gpt-4.1-mini`. |
| `INTERVIEW_DB_URL`, `INTERVIEW_DB_USER`, `INTERVIEW_DB_PASSWORD` | JDBC connection. A standalone backend defaults to `jdbc:h2:file:./data/interview`. |
| `INTERVIEW_KAFKA_BOOTSTRAP_SERVERS` | Kafka broker addresses. Leave unset for database delivery on a standalone backend. |
| `INTERVIEW_REDIS_URL` | Redis connection for shared request limits and match reports. Without Redis, each backend uses local caches. |
| `INTERVIEW_AI_REQUESTS_PER_MINUTE` | Per-account request budget, default `20`. |
| `INTERVIEW_JWT_SIGNING_KEY` | Base64 encoding of 32 random bytes. A standalone backend generates a fresh key on startup if omitted. |
| `INTERVIEW_PORT` | Spring Boot port, default `8081`. |
| `INTERVIEW_BACKEND_URL` | Next.js proxy destination, default `http://127.0.0.1:8081`. Set this in the frontend terminal. |

When both keys are set, new interviews use Gemini. When neither key is set, they use Demo. Existing interviews keep their original provider. To check the running configuration, open [API status](http://127.0.0.1:8081/api/status) or run this in PowerShell.

```powershell
Invoke-RestMethod http://127.0.0.1:8081/api/status
```

A default Demo run reports `mode=DEMO`, `aiStorage=LOCAL` and `evaluationTransport=DATABASE`. A Gemini run with both optional services reports `GEMINI`, `REDIS` and `KAFKA`. These fields describe configuration. To verify delivery, finish an interview and reopen the scored report in **Session history**.

<details>
<summary>Request limits, caching and provider failures</summary>

Starting an interview, generating a follow-up, requesting a fresh match or manually requesting scoring consumes the account’s request budget. Submitting the final answer, automatic scoring retries, status checks and cache hits consume no extra allowance. If you reach the limit, the server returns `429` and a `Retry-After` header.

Match reports expire after 15 minutes. A SHA-256 digest of the account, provider, model, role and both documents identifies the report. The cached report can contain résumé details. When Redis is configured, a Lua script updates shared counters and expiration atomically. If Redis goes down, operations that require a quota check return `503`. Saved sessions and scoring jobs remain in the database.

Each provider has a separate Resilience4j circuit breaker. After at least five calls, a 60% failure rate in a window of ten calls opens the circuit for 20 seconds. One probe checks recovery. Interactive calls can retry a temporary `502` or `503` once after 250 ms. Quota errors, timeouts and invalid credentials skip this immediate retry.

</details>

## REST API

The Next.js frontend proxies `/api` requests to Spring Boot. `GET /api/status` is public. Registration, login, refresh and logout require `X-Interview-Lab: 1`. All other routes require `Authorization: Bearer <accessToken>` and operate on the signed-in account.

| Method | Path | Purpose |
| --- | --- | --- |
| GET | `/api/status` | Show the configured provider, cache and scoring transport |
| POST | `/api/auth/register`, `/api/auth/login`, `/api/auth/refresh`, `/api/auth/logout` | Create an account, sign in, refresh access or sign out |
| PUT | `/api/auth/profile` | Update the display name |
| GET, POST | `/api/auth/legacy` | Preview or import guest sessions using `X-Workspace-Key` |
| GET | `/api/dashboard` | Read completion counts, averages and score trends |
| GET, POST | `/api/documents` | List or save a résumé or job description |
| GET, PUT, DELETE | `/api/documents/{id}` | Read, edit or delete a saved document |
| POST | `/api/resumes/extract` | Extract text from the multipart field `file` |
| POST | `/api/match` | Compare a résumé with the target role and job description |
| POST | `/api/interviews`, `/api/system-design` | Start a mock interview or a design challenge |
| GET | `/api/interviews?page=0` | List session history |
| GET, DELETE | `/api/interviews/{id}` | Open or delete a session |
| GET | `/api/interviews/{id}/materials` | Reuse a previous mock interview’s inputs |
| POST | `/api/interviews/{id}/answers` | Submit `turnId` and `text`. The final turn returns `202 Accepted` |
| GET | `/api/interviews/{id}/evaluation` | Check scoring progress |
| POST | `/api/interviews/{id}/score` | Score saved answers or retry a failed assessment |

## Accounts and data

Spring Security checks a 15-minute JWT held in browser memory. BCrypt hashes passwords. An HttpOnly cookie rotates on each refresh and expires at the end of a fixed seven-day session. Signing out revokes that browser session. Click your name on the dashboard to view your email or choose **Edit name**.

**Before starting a match or interview**, review the extracted text and remove details you prefer to keep private. Gemini and OpenAI receive the inputs needed for the selected task, including résumé text, the job description and relevant answers. Demo mode runs the interview locally. Browser dictation may send audio to the browser’s speech service. See [Gemini API data terms](https://ai.google.dev/gemini-api/docs/terms).

<details>
<summary>Saved documents, older reports and guest history</summary>

- Explicitly saved documents contain up to 16,000 characters each. Editing or deleting a library entry leaves the original interview’s copy intact.
- The dashboard counts an interview as complete when it has feedback. The average includes only numeric scores, including zero. For older reports, select **Score saved answers**. The chart uses the last update time, so rescoring can move a session forward.
- To import guest interviews, use the original database, browser profile and address. The browser keeps different workspace keys for `localhost` and `127.0.0.1`. Sign in and verify the account and count under **Import guest interview history** before choosing **Import sessions**. **Decide later** keeps the option in **Session history**. Keep the original site data until the import finishes.
- [Flyway migrations](backend/src/main/resources/db/migration/) add accounts, saved documents, evaluation jobs and display names to the original interviews schema. Older accounts use an email-based label until you set a name.

</details>

<details>
<summary>Sign-in limits and local signing keys</summary>

Each email has five sign-in attempts and three registration attempts per rolling minute. Each backend also allows 60 sign-ins and 30 registrations per minute overall. Successful attempts count. These limits reset on restart.

The Windows launcher protects the signing key with your Windows account and saves it in `.interview-lab/jwt-signing-key.dpapi`. Keep that file out of Git. A standalone backend with a new signing key can still renew access from a valid session cookie.

</details>

## Testing

Run the backend tests, frontend type check and production builds from the project root.

```powershell
cd backend
.\gradlew.bat test bootJar
cd ..
pnpm --dir frontend check
pnpm --dir frontend build
```

The [backend tests](backend/src/test/java/com/example/interview/) cover account isolation, saved documents, dashboard calculations, match validation and background scoring. The optional service tests use dedicated local instances and need no AI key.

<details>
<summary>Exercise Kafka redelivery and shared Redis limits</summary>

Use a test broker without other Interview Lab consumers and a dedicated Redis instance on loopback. Replace the example ports with yours. Set `INTERVIEW_TEST_REDIS_PASSWORD` separately if needed.

```powershell
cd backend
$env:INTERVIEW_TEST_KAFKA = '127.0.0.1:29092'
$env:INTERVIEW_TEST_REDIS_PORT = '16379'
.\gradlew.bat test --rerun-tasks
```

The Kafka test replays an evaluation event and checks that saved feedback stays unchanged. Redis tests use two clients to check shared counters, expiration and cached reports.

</details>

## Credits

I used [Web Dev Simplified’s AI-powered job prep project](https://github.com/WebDevSimplified/ai-powered-job-prep) as a reference for the interview flow. The [system design references](frontend/src/app/system-design-references.ts) link to the original diagram publishers and licenses.
