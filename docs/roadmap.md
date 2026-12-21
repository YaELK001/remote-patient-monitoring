[RPM](../README.md) / 07

# From design to a working portfolio project

The recording, HTTP, streaming and dashboard features are implemented. The checks below describe the learning sequence. See the [verification report](../reports/verification.md) for measured evidence and outstanding checks.

## Current repository layout

```text
rpm/
├── README.md
├── docs/
│   ├── assets/                 Dashboard concept
│   ├── architecture.md         System boundaries and decisions
│   ├── dashboard.md            User journey and display states
│   ├── data-model.md           PostgreSQL schema
│   ├── experiment.md           Measurement protocol
│   ├── protocol.md             HTTP and WebSocket contract
│   ├── roadmap.md              This plan
│   └── security.md             Access and threat model
├── pom.xml                     Single Maven module
├── mvnw, mvnw.cmd, .mvn/       Reproducible build tooling
├── compose.yaml                Local PostgreSQL service
├── src/
│   ├── main/
│   │   ├── java/.../rpm/
│   │   │   ├── RpmApplication.java
│   │   │   ├── api/            HTTP and reading formats
│   │   │   ├── simulation/     Run lifecycle, schedule and generator
│   │   │   ├── readings/       Recording, queries and JDBC persistence
│   │   │   ├── streaming/      Subscriptions, ordered sends and status
│   │   │   └── security/       Sessions, roles and origin checks
│   │   └── resources/
│   │       ├── db/migration/   Versioned Flyway migrations
│   │       └── static/         HTML, styles and browser modules
│   └── test/                   Matching unit and integration tests
├── experiments/                Observer harness and trial definitions
├── reports/                    Reviewed summaries and environment notes
└── .github/workflows/          Build and verification on pull requests
```

Group the Java packages by feature. Keep controllers and persistence adapters with the behavior they expose. The generator should run in a plain unit test without starting Spring. Give the dashboard one shared merge routine for HTTP and WebSocket readings.

## 1. Record a repeatable run

**Learning goal** · Prove the data model before adding the network.

- Set up the Maven Wrapper, Java 21, Spring Boot, PostgreSQL and Flyway. Pin versions and document local configuration without secrets. Keep web access closed until the next milestone.
- Create the three tables and a deterministic generator. Inject a controllable clock for tests. Record a full tick in one transaction.
- Run the smallest useful fixture with **two patients and three ticks**. Expect exactly six rows in order. Patient 02 must own sequence numbers 2, 4 and 6.

**Exit test** · A bad second tick leaves only rows 1 and 2. A retry of an already committed tick creates no new rows. Repeating the seed in a fresh run reproduces the signal values. Verify this against PostgreSQL using Testcontainers.

### Walk through the first run

1. Follow the [quick start](../README.md#run-the-first-milestone). Flyway creates the tables and the demo prints a run ID and the committed row count.
2. Read [the generator](../src/main/java/dev/rpm/simulation/VitalGenerator.java). For two patients, `(tick − 1) × 2 + patient_no` gives Patient 02 the sequence number 4 at tick 2.
3. Read [the recorder](../src/main/java/dev/rpm/readings/RunRecorder.java). Find where it locks the run, inserts the batch and updates `last_seq` in the same transaction. Compare the output with the rows in PostgreSQL.

```bash
docker compose exec postgres psql --username=rpm --dbname=rpm
```

```sql
SELECT seq, tick, patient_no, heart_rate_bpm, spo2_pct, temperature_c
FROM reading
WHERE run_id = (SELECT run_id FROM simulation_run ORDER BY started_at DESC LIMIT 1)
ORDER BY seq;
```

4. Read [the integration tests](../src/test/java/dev/rpm/readings/RunRecorderIT.java). One test gives the second patient an invalid oxygen saturation on tick 2. Both readings from tick 2 are rolled back and `last_seq` stays at 2.

| Check | Expected outcome |
| --- | --- |
| Recording completeness | 6 of 6 planned readings committed |
| Repeatability | Same seed and run plan reproduce all six signal tuples |
| Failed second tick | 2 committed readings remain from the first tick |
| Retry of the final tick | 6 committed readings remain, with the original timestamps |

The demo starts directly in RUNNING. Use `--rpm.demo.patient-count=2`, `--rpm.demo.planned-ticks=3` and `--rpm.demo.seed=42` as application arguments to change the presets. The one-second sampling interval stays fixed. Recording completeness is the metric for this milestone. Live latency and recovery measurements begin once the browser path exists.

### Database options

- For the demo with native PostgreSQL, create a local database and configure `RPM_DB_URL`, `RPM_DB_USER` and `RPM_DB_PASSWORD`. The datasource role also runs Flyway in this local milestone, so give it permission to create tables there.
- To run the integration suite against native PostgreSQL, set `RPM_TEST_DB_URL`, `RPM_TEST_DB_USER` and `RPM_TEST_DB_PASSWORD` before running `./mvnw verify`. The test role needs permission to create a schema. The suite creates and drops its own randomly named schema.
- Run `docker compose down` when you finish to stop the demo database and retain its volume.

## 2. Open the dashboard securely

**Learning goal** · Connect a browser to a small authenticated API.

- Add login, viewer and operator permissions, CSRF protection, run controls and bounded history pages.
- Display the simulated roster, selected patient's latest values and sample timestamps from stored data. Provide an accessible table alongside the chart.

**Exit test** · A viewer can open a run and page through its readings but cannot start or cancel it. A second simultaneous start creates no extra writer. Invalid ranges, missing sessions and forged state changes are rejected.

## 3. Deliver the live feed

**Learning goal** · Understand the difference between committing data and delivering it.

- Add the WebSocket handshake, one serialized sender per connection, bounded queues and a status message. Emit readings only after commit.
- Connect two browser sessions. Confirm ready, live, stale and terminal states. Measure scheduler delay, transaction time, active sockets and send queue depth.

**Exit test** · Both sessions see the same IDs. A rolled-back tick emits no data. A slow viewer does not stop the fast viewer. Deny a foreign origin and close active sockets on logout or session expiry.

## 4. Recover from interruptions

**Learning goal** · Handle overlapping history and live messages without hiding a gap.

- Implement the [cursor and replay algorithm](protocol.md#recovery-sequence). Make delayed and incomplete data visible.
- Exercise a disconnect with concurrent live messages, a duplicate page, a missing final push, a browser refresh and a server restart after commit.

**Exit test** · Replay 1,201–1,350 while 1,351 arrives live. The chart contains sequence 1,203 once. A missing final push is recovered from the stored position. After a server restart, sign in again and verify that the browser can recover every committed reading from the interrupted trial.

## 5. Run the study and publish the findings

**Learning goal** · Turn an engineering claim into a reproducible experiment.

- Run the [experiment matrix](experiment.md#workload). Capture individual observations before deduplication. Reconcile against SQL and publish a reviewed summary of all trials, including failures.
- Contrast the baseline and disconnected timelines. Explain the largest measured bottleneck, propose one change and repeat the same workload to test it.

**Exit test** · Another developer can follow the README from a clean checkout, reproduce the demo and explain why live delivery and eventual coverage differ.

## GitHub presentation

- Keep the documentation as a focused first commit. Follow with one reviewable change per milestone. Add a build workflow with milestone 1 and keep timing-sensitive experiments out of shared CI.
- As features land, update the README with verified prerequisites, exact startup and test commands, safe local account setup and troubleshooting. Replace the concept illustration with an actual capture once the real dashboard exists.
- Check links and diagrams, exclude private configuration and raw traces, and publish benchmark claims only alongside the matching revision and environment. Add badges only for working checks.
- Confirm the repository owner, visibility and licensing choice before publishing. The site name is **RPM · Remote Patient Monitoring**. A concise GitHub description would be “A Java and Spring Boot lab for measuring live delivery and recovery of simulated patient vital signs.”

## Design review

The choices that most affect the first implementation are the scope of the simulation, the whole-run subscription and the research endpoint. The current plan assumes one active run, a one-second sampling period and a browser receipt deadline of one second. Changing any of these should also update the [data model](data-model.md), [protocol](protocol.md) and [experiment](experiment.md).

Return to the [project overview](../README.md).
