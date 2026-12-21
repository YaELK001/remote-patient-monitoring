[RPM](../README.md) / 02

# System architecture

**Decision** · Start with a modular monolith. One Java process owns the simulator, the HTTP API, WebSocket connections and static browser files. One PostgreSQL database holds the durable record. A developer can follow a single reading from a scheduled tick to the browser with a debugger and a SQL client.

## Components and trust boundaries

```mermaid
flowchart TB
    Browser["Browser / test observer"]
    subgraph App["Spring Boot on localhost"]
        Gate["Spring Security"]
        API["Run and history API"]
        Scheduler["Simulation scheduler"]
        Recorder["Transactional recorder"]
        Streams["WebSocket sessions"]
        Gate --> API
        Gate --> Streams
        API -->|Start or cancel| Scheduler
        Scheduler -->|One tick| Recorder
        Recorder -->|After commit| Streams
    end
    Store[("PostgreSQL")]
    Browser <-->|HTTP and socket upgrade| Gate
    Streams -->|Live readings| Browser
    Recorder -->|Atomic batch| Store
    API <-->|Run state and replay| Store
```

The browser is an untrusted client. It talks to the server through one origin and has no database credentials. A viewer cannot submit a reading. A separate local evaluator reads the committed rows to check the experiment. See the [security boundaries](security.md).

## Technology choices

| Area | Proposed choice | Reason and cost |
| --- | --- | --- |
| Build | Java 21, Spring Boot 4.2, Maven Wrapper | Records suit immutable readings. One build produces a runnable JAR. Pin exact patches and the wrapper at scaffolding. [Spring Boot requirements](https://docs.spring.io/spring-boot/system-requirements.html) |
| Web | Spring MVC, Spring Security, native Spring WebSocket with JSON | One authenticated application and one feed per run. A small protocol means writing our own recovery logic. [Spring WebSocket API](https://docs.spring.io/spring-framework/reference/web/websocket/server.html) |
| Storage | PostgreSQL 18, Spring JDBC, Flyway | Explicit SQL makes batch inserts, locking and query plans visible. Versioned migrations keep the schema reproducible. [PostgreSQL support policy](https://www.postgresql.org/support/versioning/) |
| Browser | HTML, CSS, JavaScript modules, browser WebSocket and SVG | Serve files from the JAR. Keep the merge logic independent of chart rendering so it can be tested separately. |
| Local development | Docker Compose for PostgreSQL, JVM on the host | Easy to reset a disposable database and step through Java. A local PostgreSQL instance can also serve the application. |
| Tests | JUnit, Spring Boot Test, Testcontainers with PostgreSQL, Playwright | Test PostgreSQL transactions against the real engine and inspect recovery in two browser contexts. Containers add a runtime prerequisite for integration tests. |
| Operations | Micrometer and Spring Boot Actuator, GitHub Actions | Observe timing and queue pressure locally. Run deterministic tests on pull requests. Reserve timed benchmarks for a recorded environment. |

## One tick through the system

A **tick** is one scheduled sampling instant for every patient in a run. At tick 121 of a ten-patient run, Patient 03 gets event number 1,203. The database row, HTTP item and WebSocket message all carry that same identity.

```mermaid
sequenceDiagram
    participant S as Simulator
    participant R as Recorder
    participant D as PostgreSQL
    participant W as Socket sender
    participant B as Browser
    S->>R: Tick 121 with ten readings
    R->>D: Lock run and verify next tick
    R->>D: Insert 1201 to 1210 and advance lastSeq
    alt Commit succeeds
        D-->>R: Committed through 1210
        R->>W: Enqueue ten events per subscriber
        W-->>B: Ten ordered reading messages
        B->>B: Validate, merge and update view
    else Transaction rolls back
        D-->>R: No rows or cursor change
        R-->>S: Stop and flag interrupted run
    end
```

The recorder waits for commit before enqueuing. It never waits for a network send while holding a database lock. A crash between commit and enqueue leaves a durable row without a live message. The [recovery protocol](protocol.md#recovery-sequence) reads that row on the next reconciliation.

## Design decisions

| Decision | Why start here | When to revisit |
| --- | --- | --- |
| In-process, seeded simulator | Each patient and tick can be reproduced. There is no external device ingestion path to secure. | Study a separate producer only after establishing a baseline. That introduces a second network hop and a new failure model. |
| One tick per transaction | A batch either commits for every patient or leaves the prior position intact. One invalid row stops that trial. | Independent device arrivals require per-source identities and separate progress tracking. |
| Whole-run WebSocket stream | A single contiguous sequence makes missing events observable, even when switching patients. | Per-patient permissions require server-side filtering and a cursor appropriate to each authorized stream. |
| Database replay | The same rows serve history, recovery and verification. No broker to operate. | Add a transactional outbox and a shared fan-out mechanism if multiple application instances need the same committed events. |
| One active run, one writer | Removes cross-node scheduling races and keeps an experiment easy to explain. | Partition by run when concurrent simulations become a measured requirement. Assign one owner per run before adding replicas. |

## Performance and growth

With one JSON message per patient per tick, storing readings costs **patients × ticks per second** rows per second. Sending them costs that rate multiplied by connected viewers. These are workload estimates, with control messages and replay excluded.

| Patients | Viewers | New rows/s | Outbound messages/s | Rows in five minutes |
| ---: | ---: | ---: | ---: | ---: |
| 10 | 1 | 10 | 10 | 3,000 |
| 10 | 10 | 10 | 100 | 3,000 |
| 100 | 1 | 100 | 100 | 30,000 |
| 100 | 10 | 100 | 1,000 | 30,000 |

The [sample reading](protocol.md#live-messages) takes 193 bytes when encoded as compact UTF-8 JSON. At 1,000 messages per second, messages of that size would carry about 193 kB/s of application data. Actual values, protocol overhead and encryption affect network usage. Measure bytes on the wire during the load trials.

Start with one JDBC batch per second. Serialize a committed reading once, then enqueue it for each viewer. Use one serialized sender per connection as required by the [Spring WebSocket API](https://docs.spring.io/spring-framework/reference/web/websocket/server.html). Cap queued messages and disconnect a slow viewer without delaying other viewers. Coalesce chart refreshes while still merging each sample.

| Symptom | Inspect first | Next controlled change |
| --- | --- | --- |
| Late ticks | Scheduler lag, transaction duration, pool wait and CPU | Inspect the insert batch and lock duration. Repeat at the same viewer count. |
| Slow replay | Page latency, rows scanned, index use | Inspect the bounded range query with a query plan. Vary one page size at a time. |
| Slow viewers | Send duration, queue depth, overflow closures, heap and browser processing time | Compare one viewer with ten. Keep the input rate fixed. |
| Growing storage | Table and index bytes per completed run | Apply the [retention policy](data-model.md#retention). Consider partitioning only when cleanup or query costs warrant it. |

One JVM holds a PostgreSQL session advisory lock. It checks ownership before each mutation and tick. If it loses the lock, recording stops. Restart the application to recover ownership and mark any abandoned RUNNING plan interrupted. This guard does not support distributed failover.

The first version has two single points of failure, the JVM and the database. Restarting the app can interrupt generation. Replay can restore committed data but cannot reconstruct a reading that never committed. No availability guarantee is claimed.

Next · [Data model](data-model.md)
