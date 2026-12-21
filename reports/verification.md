# What I tested and what went wrong

The first time I tried to check reading 1,351, the browser was already at 1,360. I had paused the live readings in the test, but a status message told the browser that more data was available. It requested another page and caught up before the assertion ran.

I changed the test to hold those later status messages too. That let me check the intermediate numbers without slowing down the simulator. I kept this test separate from the timing study because the delays were deliberate.

## Test environment

I ran the study before the first Git commit, so I recorded the build hash.

The application JAR used in the full study has SHA-256 `d5b115c20aaf06dc079deb898a742781035b6efe18e64b8ef4a30ea4a38a4afb`. Tests ran on macOS 27.2, Apple M3, 16 GiB, JDK 21.0.6, Spring Boot 4.2.0, native PostgreSQL 18.7, Node 24.24.0, Playwright 1.62.1 and headless Chrome 148.0.7778.215 on the same host over loopback. No container limits were set. The test driver used a read-only JDBC connection with the lab owner credentials.

## Findings from the full local study

[All 45 observer results](study.md) cover three repetitions of five cases, excluding warmup. Each trial ran 300 ticks, followed by a 30-second recovery window. All 15 runs had already completed before the cutoff. I compared each of the 45 logs with a fresh SQL read. The values and their order matched.

- 126,000 planned rows committed. Multiple browsers can receive the same row. Counting each observer separately gives 216,000 readings to apply across the browsers, 215,527 on-time live arrivals and 473 readings received only by replay. All were applied once with no mismatches.
- In the baseline, all readings arrived within one second. The median of the three p95 values was 21 ms.
- For the affected viewer, 94.67–95% arrived on time. Replay restored 160, 160 and 150 readings respectively. The first ready position was applied 33, 29 and 15 ms after connectivity restoration was requested. A reconnect near a tick boundary can miss an additional ten readings. All controls received 100% on time.
- In every E trial, the browser received 2,999 live readings. The terminal position triggered recovery of the missing final ID.
- Both high-load cases delivered 100 live messages per second across all observers. For one observer with 100 patients, median p95 was 31 ms. With ten observers, the worst individual p95 was 36 ms. Larger database batches had higher mean transaction times, 9.31–10.47 ms compared with 3.70–4.83 ms. These loads did not establish a saturation limit. Queue samples every two seconds can miss short spikes.

These results describe a single machine with no external network. They provide no estimate of hospital or internet delivery reliability.

## Reproduce the checks

See the [quick start](../README.md#run-the-dashboard) and [browser lab](../experiments/README.md) for credentials and dependencies. The verification used isolated PostgreSQL clusters and a copy of the repository files excluding generated output. The workspace had no commits to clone. The Maven invocation below uses a dedicated test database. Set RPM_TEST_DB_PASSWORD when required by the local cluster.

```bash
env MAVEN_USER_HOME=/private/tmp/rpm-maven-wrapper RPM_TEST_DB_URL=jdbc:postgresql://127.0.0.1:55439/postgres RPM_TEST_DB_USER=rpm ./mvnw -B --no-transfer-progress -U -Dmaven.repo.local=/private/tmp/rpm-maven-repository verify
node --test src/test/js/*.test.mjs
node experiments/smoke.cjs
node experiments/faults.cjs
node experiments/recovery.cjs
node experiments/study.cjs --pilot
node experiments/study.cjs >target/study.jsonl
node experiments/report.cjs target/study.jsonl >reports/study.md
```

Local servers used ports 18080 and 18081. Browser commands used RPM_BASE_URL, RPM_CHROME and temporary environment files outside the repository. The tests used the installed Playwright package via NODE_PATH. Use the normal npm installation on a new machine.

| Check | Actual observation |
| --- | --- |
| Maven | 14 unit tests and 28 integration tests passed with zero skips. Tests include transaction rollback, retries, permissions, concurrent starts, real sockets, cleanup and Flyway. |
| Database versions | A new schema reached V3. V2 refused a deliberately invalid V1 row and preserved it. Removing only that disposable fixture let the valid V1 row upgrade to V3 with the immutable plan trigger active. |
| Browser logic and metrics | 39 Node tests passed with zero skips, including the supplied replay fixtures. A regression test first reproduced a changing terminal bound and passed after the fix. |
| Two sessions | The smoke check passed with missing live messages, delayed HTTP recovery, mobile layout, reload and logout. |
| Failures | The fault check passed with a stale sample, a 12-second silent connection, session invalidation during replay, completion offline, a reload during replay and cancellation before start. |
| Restart | During the first controlled test the browser advanced to 1,360 before the assertion at 1,351. A status message had triggered another replay. After stopping the app during this run and restarting, a fresh viewer recovered all 2,470 stored readings by link. Each payload matched SQL. |
| Controlled rerun | Holding subsequent statuses as well as messages let the test verify 1,200 → 1,300 → 1,351 and Patient 03's sequence 1,203 once. Both browsers applied all 3,000 rows once in order and matched SQL. The [desktop](../docs/assets/rpm-dashboard.png) and [mobile](../docs/assets/rpm-mobile.png) captures show simulated readings. |
| Query plans | On runs of 3,000 and 30,000 readings, PostgreSQL used reading_pkey for a 100-row replay page and a backward scan of reading_run_id_patient_no_tick_key for the most recent 120 samples. |

## Why the recovery algorithm matters

Suppose you have readings 1 through 1,200. The next live message is 1,351. Writing 1,351 into the recovery cursor would tell the server you already had everything through that number. Instead, [Stream.accept](../src/main/resources/static/stream.mjs) holds 1,351 until the two history pages fill the gap. It can then apply 1,351 immediately. This is why the dashboard can show an old value and a growing stored count at the same time.

Start by reading [RunRecorder.recordTick](../src/main/java/dev/rpm/readings/RunRecorder.java) for the all-or-nothing database transaction. Follow it through [SimulationEngine](../src/main/java/dev/rpm/simulation/SimulationEngine.java) to see why delivery starts after commit. Finally, run the [replay tests](../src/test/js/stream.test.mjs). Compare the arrival order to the application order.

## Pilot comparison

Two short pilot passes ran all five cases, with ten ticks per run and three seconds to drain. All 15 observer checks passed on each pass. During the first B trial the interrupted viewer received 50 of 100 readings on time and recovered 50 by replay. Reconnection waited on a retry timer. It took 1,031 ms to apply the first post-reconnect position after restoration. The control received all 100 on time.

I changed the viewer to retry immediately on a browser online event while keeping backoff for ordinary failures. In the repeat, 60 of 100 arrived on time, 40 required replay and recovery took 30 ms. The control again received 100 on time. Both trials applied every ID once. The second pilot also moved the restoration timestamp to just before the network command and added the cutoff check. The first pilot used a SQL snapshot after cutoff without an earlier terminal check. These are exploratory observations. Timing relative to a tick, jitter, background activity and different timestamp boundaries limit causal conclusions.

## Evidence limits

One issue came up in review. A database query made after the deadline could include a late commit. The revised runner checks for a completed and unchanged prefix on both sides of the cutoff. The controlled recovery check uses a real clock and browser-side gates. It does not force a process crash in the exact interval between commit and publication. A separate unit test simulates publication failure. Lost database connections and uncertain replies were exercised with test doubles. The browser invalidation test signs out the session. A unit test checks idle expiry.

Docker Compose, Testcontainers, GitHub-hosted CI, TLS and separate database roles were not exercised in this environment. I only tested the app over loopback.
