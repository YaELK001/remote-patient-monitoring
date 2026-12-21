# How I built RPM

I started with two patients and three seconds of data. Six rows fit on a screen, so I could check the order by hand before adding a browser or trying to measure delays.

## 1. Record a repeatable run

Start PostgreSQL using the [setup instructions](../README.md#run-the-dashboard). Leave the web server stopped and run the terminal demo instead.

```bash
./mvnw spring-boot:run -Dspring-boot.run.profiles=demo
```

The [generator](../src/main/java/dev/rpm/simulation/VitalGenerator.java) uses a seed so I can repeat the values. The [recorder](../src/main/java/dev/rpm/readings/RunRecorder.java) writes the two patients together. With Docker, I can check the result directly.

```bash
docker compose exec postgres psql --username=rpm --dbname=rpm
```

```sql
SELECT seq, tick, patient_no, heart_rate_bpm, spo2_pct, temperature_c
FROM reading
WHERE run_id = (SELECT run_id FROM simulation_run ORDER BY started_at DESC NULLS LAST LIMIT 1)
ORDER BY seq;
```

Patient 02 should have rows 2, 4 and 6. One of the [integration tests](../src/test/java/dev/rpm/readings/RunRecorderIT.java) gives that patient an invalid oxygen value on the second tick. I expect just rows 1 and 2 to remain. If row 3 survives, the database saved half a tick. Retrying a successful tick should leave the original values and timestamps alone.

The demo starts in RUNNING. Its defaults are `--rpm.demo.patient-count=2`, `--rpm.demo.planned-ticks=3` and `--rpm.demo.seed=42`.

### Database options

- For the demo with native PostgreSQL, create a local database and configure `RPM_DB_URL`, `RPM_DB_USER` and `RPM_DB_PASSWORD`. Flyway uses the same account, so it needs permission to create tables.
- To run the integration suite against native PostgreSQL, set `RPM_TEST_DB_URL`, `RPM_TEST_DB_USER` and `RPM_TEST_DB_PASSWORD` before running `./mvnw verify`. The test role needs permission to create a schema. The suite creates and drops its own randomly named schema.
- Run `docker compose down` when you finish to stop the demo database and retain its volume.

## 2. Give both browsers time to join

The terminal demo starts immediately. That made it a poor fit for a timing experiment. I added a PREPARED state so the operator can share a link and wait until both browsers are ready. The [viewer account](security.md) can follow the same run without changing it.

## 3. Send readings after commit

A browser could otherwise show a reading that disappears when the transaction fails. I kept one queue per connection so a slow viewer doesn't hold up the writer. The [sequence diagram](architecture.md#one-tick-through-the-system) shows where the transaction ends.

## 4. Recover a gap

The tricky case was getting reading 1,351 before readings 1,201 through 1,350. I wrote down the [order of events](protocol.md#recovery-sequence) and tested it separately from the chart. The browser has to remember the last consecutive number it applied.

## 5. Measure what reached the browser

I compared each browser's log with SQL. That let me separate a missed live message from a missing database row. The [study results](../reports/study.md) include all three repetitions of each case.

## What I'd try next

I'd run the viewer on a second machine and measure how far apart the two clocks are. On one laptop I can use a common clock. Across two machines a clock difference could easily look like a network delay.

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
