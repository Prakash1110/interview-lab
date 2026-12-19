# Interview Lab load tests

The Windows runner uses the current backend JAR, JDK 17 and the local launcher's PostgreSQL and Node.js binaries. Rebuild the JAR after changing backend code. Run each command from the project root in a fresh PowerShell process. The tests use a separate Spring Boot process with a 512 MiB heap limit and a temporary PostgreSQL cluster on loopback. The runner clears provider credentials, stops both test processes and removes the cluster when finished.

## Check provider limits

Run this command from the project root after rebuilding the backend. It takes about a minute plus startup.

```powershell
powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File .\scripts\load-test\Run.ps1 -CheckProviderLimits
```

[The capacity check](limits.mjs) uses two synthetic accounts with one live slot, one scoring slot and nine requests per minute on the isolated Gemini simulator. It checks that two simultaneous plan requests produce one success and one `503`. It retries the rejected request, completes both interviews and verifies a `429` after the ninth provider call. Both refusals must include `Retry-After`.

The second score completes automatically when the next window opens. The runner verifies six follow-ups and one completed attempt per interview in PostgreSQL. Inspect `backend/build/reports/load-test/provider-limits-*.json` for the observed delays. An optional `-BackendJar` selects a different local build.

## Compare feedback workers with 1,000 users

The throughput scenario uses generous test-only limits so all simulated users can complete their interviews. The isolated process gets five model requests per user per minute, one live slot per user and one scoring slot per worker. These overrides are recorded in `environment.testLimits`. Use `-CheckProviderLimits` to test throttling.

Run these commands separately, from the project root. With the default two-second delay, allow about 35 minutes for one worker and four minutes for ten. Keep the computer awake during the test.

```powershell
powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File .\scripts\load-test\Run.ps1 -SimulateGemini -Users 1000 -Workers 1
powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File .\scripts\load-test\Run.ps1 -SimulateGemini -Users 1000 -Workers 10
```

- `-Users` takes 1–1,000 users and defaults to 100. `-Workers` takes 1–10 feedback workers and defaults to 10. The setting applies only to the isolated backend. The regular server reads `INTERVIEW_EVALUATION_WORKERS`.
- The runner uses `backend/build/libs/interview-lab-0.1.0.jar`. To compare builds, supply a local Interview Lab JAR with `-BackendJar`. Use `-Workers 1` with a build that predates the pool. Running the new build with one worker also uses its new scheduling logic, so timings can differ from the original serial worker.
- The default delays are 1,500 ms to plan an interview, 1,000 ms per follow-up and 2,000 ms for feedback. These are configurable assumptions. For a slower simulation, append `-PlanMs 2000 -FollowUpMs 1500 -FeedbackMs 3000`. Each accepts 1–5,000 ms.
- Keep delays and user counts identical across runs. Separate runs avoid direct contention for CPU and database resources.

### What happens during a simulated run

1. The runner extracts a copy of the JAR into the test folder and compiles [OfflineGemini.java](OfflineGemini.java) there. Spring uses the existing Gemini adapter with an in-memory HTTP client that delays and returns fixed JSON. The client has no network transport. Provider keys are cleared.
2. The fixture creates separate synthetic accounts and sessions. [The client](timed.mjs) verifies each account's dashboard and exercises session rotation. It deletes the temporary session file immediately after reading it. Longer tests refresh access before the 15-minute expiry, including idle accounts before the read test. Authentication checks run on each request. Registration and password verification are excluded.
3. All users start one technical interview together and submit three main answers and three follow-up answers with no typing delays. Concurrent users can wait for HTTP threads. They do not each require a dedicated server thread.
4. The client measures the final HTTP 202 separately from each user's wait until the first observed score. It checks status once per second while waiting. It validates six saved answers, three scored questions and dashboard totals per interview. The runner verifies all model call counts and checks for a single completed scoring attempt per interview in PostgreSQL.
5. Once every interview is scored, all clients perform eight seconds of reads across dashboards, history, details and status. Each account has one completed interview. The runner stops on unexpected responses or failed checks.

### Reading a simulation report

Open `backend/build/reports/load-test/offline-gemini-*.json`. Compare the following fields under `measurements`.

| Field | Meaning |
| --- | --- |
| `peakFeedbackInFlight` | Most simultaneous feedback calls measured by the simulator. A small run may use fewer workers than configured. |
| `peakInFlight` | Peak across all model operations, including plans and follow-ups. |
| `allSubmittedMs` | Elapsed time until all final submissions were acknowledged. |
| `latencyMs.finalSubmission` | HTTP timing for the final answer request only. |
| `latencyMs.scoreWait` | Time after each acknowledgment until the client saw feedback, including queueing, scoring and polling. |
| `observations` | One anonymous result per user with `acceptedMs` and `observedMs` relative to the common launch. Their difference is `waitMs`. |
| `totalMs` | Elapsed time through all transcript and dashboard checks, before the separate read stage. |
| `readStage` | Throughput and latency during the eight-second mixed read test. |

The test exercises the backend and database with fixed model output. It excludes browser rendering, frontend proxy time, external network conditions, provider quotas and real Gemini response times. Longer waits create more status checks, so compare wait times and throughput separately from total request counts.

## 20 users in Demo mode

```powershell
powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File .\scripts\load-test\Run.ps1
```

This is the original baseline. It uses the JAR directly with local Demo rules. Reports are saved to `backend/build/reports/load-test/load-*.json`. Both scenarios record the JAR's SHA-256 hash.

### Workload

1. Register 20 synthetic accounts in groups of four. Keep the default request limits. Complete and score one warm-up interview per user.
2. Have each user submit three more interviews with no pauses. Each interview includes creation and six answers. Time writing those 420 requests separately from waiting for scores. Once all answers have been submitted, check for each score every 250 ms. The observed delay from the final answer includes any wait for the other submissions and the next poll.
3. Warm up reads for three seconds. Run 1, 5, 10 and 20 concurrent clients for eight seconds per stage. Each client issues its next request as soon as the last one finishes. The mix is 40% dashboard, 20% history, 20% interview details and 20% scoring status. Each account has four completed interviews.
4. Submit 20 concurrent copies of the same first answer in one extra interview. Repeat for the last answer. Verify exactly six distinct turns, three scored questions, correct account totals and a single completed scoring attempt for every interview.

## Reading the results

The client measures successful HTTP requests through JSON decoding. p95 is the time within which 95% of the requests finished. Request totals also include setup, warm-up, polling and verification. The runner stops on unexpected responses or broken data checks. It writes the report only after all checks pass.

This measures the Spring Boot API and PostgreSQL on one machine. It excludes the Next.js proxy, browser rendering, public network delays and real model latency. Use repeated runs and larger data sets before making capacity decisions.
