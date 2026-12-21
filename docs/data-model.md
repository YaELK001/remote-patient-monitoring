[RPM](../README.md) / 03

# PostgreSQL data model

One database, three application tables. A run owns its patient roster and an ordered series of readings. The same row supports the chart, replay and the final reliability check. The model deliberately has no names, dates of birth, addresses or external identifiers.

## Relationships

```mermaid
erDiagram
    SIMULATION_RUN ||--|{ SIMULATED_PATIENT : defines
    SIMULATED_PATIENT ||--o{ READING : produces
    SIMULATION_RUN {
        uuid run_id PK
        text state
        integer seed
        text generator_version
        smallint patient_count
        integer planned_ticks
        integer period_ms
        integer last_seq
        timestamptz created_at
        timestamptz started_at
        timestamptz ended_at
    }
    SIMULATED_PATIENT {
        uuid run_id PK, FK
        smallint patient_no PK
    }
    READING {
        uuid run_id PK, FK
        integer seq PK
        smallint patient_no FK
        integer tick
        timestamptz generated_at
        smallint heart_rate_bpm
        smallint spo2_pct
        numeric temperature_c
    }
```

In the diagram, fields marked together form composite keys. The tables use lowercase names. The database stores instants as `timestamptz`. The API expresses them in UTC. All fields are required except `started_at` before start and `ended_at` before termination. Cancelling a prepared run leaves `started_at` empty.

### simulation_run

| Fields | Rules |
| --- | --- |
| `run_id`, `state` | Server-generated UUID and a [lifecycle state](protocol.md#run-lifecycle). A partial unique index on a constant for rows in PREPARED or RUNNING enforces one open run. |
| `seed`, `generator_version` | Nonnegative 32-bit seed and a stable generator revision. Record both before generation. |
| `patient_count`, `planned_ticks`, `period_ms` | 1–100 patients, 1–300 ticks, fixed 1,000 ms interval for v1. Freeze these fields after preparation. The maximum is 30,000 readings. |
| `last_seq` | Highest committed sequence number, initially zero. Must be a multiple of the patient count between zero and the planned total. |
| `created_at`, `started_at`, `ended_at` | Preparation time, scheduled time of tick 1 and terminal transition time. A completed run requires the full planned count. |

### simulated_patient

The primary key is `(run_id, patient_no)`. Create the run and its roster of consecutive numbers from 1 through `patient_count` in one transaction. Derive a display label such as **Patient 03** in the browser. The same number in another run has no relationship to this patient.

### reading

| Fields | Meaning and constraints |
| --- | --- |
| `(run_id, seq)` | Primary key, one-based delivery order within the run |
| `(run_id, patient_no)` | Composite foreign key to the roster, preventing a patient from another run being used |
| `(run_id, patient_no, tick)` | Unique sample identity. A retry of the same tick cannot create a second sample. |
| `generated_at` | Actual generation instant. The scheduled instant is derived separately from the plan. |
| `heart_rate_bpm`, `spo2_pct`, `temperature_c` | Positive integer beats/min, integer percentage 0–100 and finite decimal degrees Celsius with one fractional digit, stored as `numeric(4,1)`. These are representation rules only. |

[V2](../src/main/resources/db/migration/V2__enforce_simulation_timestamp_integrity.sql) enforces creation ≤ start ≤ end whenever the times exist. A cancelled plan can have no start time. [V3](../src/main/resources/db/migration/V3__freeze_simulation_plan.sql) rejects changes to the five simulation inputs on update, even before start.

The application checks the cross-table rules under the run lock. SQL constraints cover keys, nullability, state values and local ranges. Each reading contains all three signals because they share one sampling instant. A future sensor with its own cadence would need a separate model.

## Two ways to identify a reading

For **N** patients, assign `seq = (tick − 1) × N + patient_no`. The scheduled instant is `started_at + (tick − 1) × period_ms`. The generator derives the values from its version, seed, patient number and tick so that retries reproduce the signal.

| Tick | Elapsed time | Patient | Sequence | Meaning |
| ---: | ---: | ---: | ---: | --- |
| 120 | 119 s | 10 | 1,200 | Last reading applied before the outage |
| 121 | 120 s | 1 | 1,201 | First missed reading |
| 121 | 120 s | 3 | 1,203 | First missing point in Patient 03's chart |
| 135 | 134 s | 10 | 1,350 | End of the illustrated backlog |
| 136 | 135 s | 1 | 1,351 | A new live event can overlap recovery |

The experiment checks patient and tick against an independently generated plan. The browser uses sequence for ordering. A PostgreSQL sequence can leave holes after a rollback, which would look like lost messages to this browser. The deterministic calculation avoids that ambiguity. [PostgreSQL sequence behavior](https://www.postgresql.org/docs/18/functions-sequence.html)

## Write and recovery rules

1. Generate a complete tick. Acquire a [row lock](https://www.postgresql.org/docs/18/explicit-locking.html#LOCKING-ROWS) on the run. Confirm that every patient number appears exactly once.
2. Resolve a retry or uncertain commit **before** checking state. If the batch already exists, compare its keys and deterministic values, keep its original generation time and return without republishing. This also covers a retry of the final tick. A conflict stops the writer and records an integrity failure.
3. For a new batch, require RUNNING and `last_seq = (tick − 1) × N`. Insert the batch, advance `last_seq` to `tick × N` and mark the final tick COMPLETED in that same transaction. Publish only after a confirmed commit.
4. On rollback or a skipped tick, publish nothing and stop the writer. Mark a still-running trial INTERRUPTED in a separate transaction. Retry that transition when storage returns. On startup the single writer marks any abandoned RUNNING row INTERRUPTED. A new trial gets a new ID.
5. Cancellation takes the same row lock. Once cancellation commits, no further batch may commit. Preserve all terminal states and keep earlier readings available for inspection.

## Reads and indexes

| Access pattern | Index and ordering |
| --- | --- |
| Catch up from a browser cursor | The primary key supports one run with `after < seq ≤ through` ordered by ascending sequence. Page by the last returned sequence. |
| Inspect one patient's recent trend | The unique key on run, patient and tick supports a backward scan within one patient. Reverse for display if needed. |
| Look up a patient | Use the roster primary key. Do not copy patient labels into reading rows. |

The browser normally builds its trend from the whole-run stream. The per-patient index also lets the evaluator inspect a single trace without a second copy of the data. Validate the plans with representative row counts before adding other indexes.

## Retention

For the local lab, keep terminal runs for seven days by default. A maintenance task deletes expired runs in small batches, cascading from run to roster to readings. Never prune an individual reading from a retained run. Expired or unknown run IDs return HTTP 404. Keep sanitized trial summaries separately. Use Flyway for schema changes and test both an empty database and an upgrade from the previous schema.

Next · [HTTP and WebSocket protocol](protocol.md)
