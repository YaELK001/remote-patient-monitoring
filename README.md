# RPM · Remote Patient Monitoring

What happens to the readings on a patient dashboard when the browser loses its connection for 15 seconds?

RPM generates synthetic heart rate, oxygen saturation and temperature once per second for each simulated patient. PostgreSQL stores a whole tick before Spring Boot broadcasts it. The dashboard can retrieve missing readings while newer ones arrive live.

![RPM showing Patient 03 during replay, with 150 unapplied readings and a 15-second gap](docs/assets/rpm-dashboard.png)

*Actual browser capture during a controlled interruption. [Original dashboard concept](docs/assets/rpm-dashboard-concept.png) supplied by the project owner. Local learning project with synthetic data only. No clinical use.*

## Run the dashboard

Use a JDK 21, Bash or Zsh, and Docker Compose with an available port 5432. The Maven Wrapper downloads build dependencies. For native PostgreSQL 18, configure [these variables](docs/roadmap.md#database-options) and skip the Compose command.

```bash
read_secret() {
  printf 'Choose %s (input hidden) ' "$1"
  read -rs secret
  printf '\n'
  export "$1=$secret"
  unset secret
}
read_secret RPM_DB_PASSWORD
read_secret RPM_OPERATOR_PASSWORD
read_secret RPM_VIEWER_PASSWORD
docker compose up -d --wait
./mvnw spring-boot:run
```

Choose distinct passwords. Keep the database password for the existing volume. Use a dedicated local database. The quick start uses one database owner for Flyway, application access and seven-day cleanup. Run only one RPM server on it.

1. Go to [127.0.0.1:8080](http://127.0.0.1:8080/) and sign in as **operator**. Prepare the default plan of 10 patients and 300 seconds with seed 42.
2. Copy the run link into a private window. Sign in there as **viewer**. Choose Patient 03 in both windows and wait for **Ready**.
3. Start the run as operator. Reload the viewer midway to see saved readings return. The operator keeps recording. At completion each window should show 3,000 applied. Keep the link to reopen a retained run.
4. Sign out. Stop the JVM with Ctrl+C and run `docker compose down` to stop PostgreSQL while keeping the volume.

**Troubleshooting** · Use the numeric address above for the WebSocket origin. If port 8080 is busy, export `RPM_PORT=18080` before starting and use that port in the URL. If the run is already open, finish it or cancel it as operator before preparing another. A restart interrupts an active simulation and clears sessions. Sign in again with its link to inspect the saved prefix.

## Run the first milestone

With the web server stopped and database running, use `./mvnw spring-boot:run -Dspring-boot.run.profiles=demo` for the terminal walkthrough.

The demo writes **6 of 6 readings** in three ticks. Patient 02 has sequence numbers **2, 4 and 6**. Each new run has a different ID. Running with the same seed produces the same signal values.

| What to learn | Where to start |
| --- | --- |
| Generate a reading reproducibly | [VitalGenerator.java](src/main/java/dev/rpm/simulation/VitalGenerator.java) |
| Write a complete tick in one transaction | [RunRecorder.java](src/main/java/dev/rpm/readings/RunRecorder.java) |
| Read the rows and check whether retries or failures change the count | [Milestone 1 walkthrough](docs/roadmap.md#1-record-a-repeatable-run) |

Run `./mvnw test` for the generator tests and `./mvnw verify` for the full suite. By default the integration tests start their own PostgreSQL container through Testcontainers. For native PostgreSQL, see the [database options](docs/roadmap.md#database-options).

## Research question

**Wie zuverlässig lassen sich Vitaldaten in Echtzeit übertragen?**

How reliably can vital signs be delivered in real time?

Consider ten simulated patients sending one reading each second. A five-minute run should produce **3,000 readings**. A 15-second outage can leave **150 readings** in the database that the browser missed. Even if replay restores all 150, the interruption still matters.

The [experiment](docs/experiment.md) measures three separate outcomes.

| Question | Evidence |
| --- | --- |
| Did we record everything we planned? | Compare the expected patient and tick pairs with committed rows. |
| Did the browser receive it live and on time? | Count valid WebSocket readings received within one second of their scheduled time. |
| Did the browser eventually catch up? | Compare unique live and replayed readings with committed rows after a fixed recovery window. |

## Local results

Across [15 five-minute trials](reports/study.md), all baseline readings arrived within one second. During a 15-second interruption the affected viewer received **94.67–95%** on time. Replay restored the rest. All 45 browser observations matched the stored runs. See the [environment, methods and limits](reports/verification.md) before interpreting these local results.

## Architecture

One Spring Boot application serves the dashboard, runs the simulator and writes each tick to PostgreSQL before broadcasting it. WebSocket carries the live feed. A paginated HTTP endpoint reads the same stored events during recovery.

**Java 21 · Spring Boot 4 · PostgreSQL 18 · Spring JDBC · WebSocket · HTML, CSS and JavaScript**

## Browser checks and evidence

Run `node --test src/test/js/*.test.mjs` with Node 24. The [browser lab](experiments/README.md) includes a two-session smoke test, controlled replay and a study runner. See [local verification](reports/verification.md) for what was actually tested and the outstanding limits.

## Explore the design

| Document | What it explains |
| --- | --- |
| [01 · Dashboard](docs/dashboard.md) | The user journey, visible failure states and demo walkthrough |
| [02 · Architecture](docs/architecture.md) | Component boundaries, technology decisions and scaling limits |
| [03 · Data model](docs/data-model.md) | Tables, keys, transaction rules and indexes |
| [04 · HTTP and WebSocket](docs/protocol.md) | Message examples, ordering and recovery from a disconnect |
| [05 · Security](docs/security.md) | Trust boundaries, access rules and abuse tests |
| [06 · Reliability experiment](docs/experiment.md) | Workloads, metrics, targets and how to report a failed run |
| [07 · Build plan](docs/roadmap.md) | Repository layout, implementation order and acceptance tests |

Start with the [15-second disconnect](docs/dashboard.md#the-demo) and follow one missing reading through the [recovery sequence](docs/protocol.md#recovery-sequence). For the first implementation milestone, see the [build plan](docs/roadmap.md#1-record-a-repeatable-run).
