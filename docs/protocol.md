# How the browser catches up

I use HTTP to start a simulation and ask for readings that already exist. The WebSocket sends new readings as the server saves them. Sometimes the same reading arrives both ways. The browser needs to recognize the copy without throwing away a different reading that happens to have the same heart rate.

The examples below follow Patient 03 through a disconnect. The important fields are `runId` and `seq`. Together they identify one reading across both connections.

## Run lifecycle

```mermaid
stateDiagram-v2
    [*] --> PREPARED
    PREPARED --> RUNNING : Start
    PREPARED --> CANCELLED : Cancel
    RUNNING --> COMPLETED : Last batch commits
    RUNNING --> CANCELLED : Cancel
    RUNNING --> INTERRUPTED : Writer failure or restart
    COMPLETED --> [*]
    CANCELLED --> [*]
    INTERRUPTED --> [*]
```

Preparation freezes the plan and creates the roster. A viewer can connect before the first tick. Starting sets the start time and launches the scheduler. A terminal run is immutable. Opening it retrieves all readings that committed, even if the run ended early.

## HTTP resources

All paths below start with `/api/v1`. Both roles may read. Only an operator may change state. Obtain a form token at `GET /csrf`, submit the form to `/login` outside the API prefix, then read the current role and new header token at `GET /session`. Every POST requires the session's CSRF token. Use JSON for request and response bodies and UTC timestamps. Reading timestamps are truncated to milliseconds.

| Method and path | Success | Behavior |
| --- | --- | --- |
| `POST /runs` | 201 and Location | Accept `patientCount`, `plannedTicks` and `seed`. Return a PREPARED run. |
| `POST /runs/{runId}/start` | 200 | Start a PREPARED run and return the updated resource. |
| `POST /runs/{runId}/cancel` | 200 | End a PREPARED or RUNNING run at a transaction boundary. |
| `GET /runs/open` | 200 | Discover the one open run after a page reload or an uncertain create response. Return 404 if none is open. |
| `GET /runs/{runId}` | 200 | Return the plan, timestamps, state and latest committed position. |
| `GET /runs/{runId}/readings?after=1200&through=1350&limit=100` | 200 | Read a bounded range in ascending sequence order. |

Example run during the outage, just after tick 135 commits

```json
{
  "runId": "8ea1acba-c630-4a22-a5a2-fdc9892c0a23",
  "state": "RUNNING",
  "patientCount": 10,
  "plannedTicks": 300,
  "periodMs": 1000,
  "seed": 42,
  "generatorVersion": "v1",
  "lastSeq": 1350,
  "createdAt": "2026-01-15T11:59:30.000Z",
  "startedAt": "2026-01-15T12:00:00.000Z",
  "endedAt": null
}
```

### Page rules

Supply both `after` (exclusive) and `through` (inclusive). Require `0 ≤ after ≤ through ≤ lastSeq`. The default limit is 100 and the maximum is 500. Return `items`, the unchanged `through`, `nextAfter` and `hasMore`. Each item has the reading shape below. Set `nextAfter` to the last sequence returned or to `after` for an empty range. Continue while `nextAfter < through`. An empty page before the bound is a consistency failure.

### Errors

Use HTTP 400 for malformed input or invalid ranges, 401 for a missing session, 403 for denied access or failed CSRF validation, 404 for an unknown or expired run, 409 for a lifecycle conflict, 429 for rate limits and 503 for temporarily unavailable storage. Return a stable error code and a short safe description. After an ambiguous POST result, check the resource before trying again. A repeated start cannot launch a second scheduler.

## Live messages

Open `/ws/v1/runs/{runId}` with the same authenticated session and approved origin. The server registers the connection, queues any concurrent events, reads the committed position, then sends **ready** as the first message before draining the queue. This closes the gap between subscribing and taking the recovery snapshot. An event may appear in both places.

```json
{
  "type": "ready",
  "runId": "8ea1acba-c630-4a22-a5a2-fdc9892c0a23",
  "state": "RUNNING",
  "lastSeq": 1350
}
```

One **reading** represents one patient at one tick. This example is the first missing sample for Patient 03. The viewer can retrieve the same object by HTTP.

```json
{
  "type": "reading",
  "runId": "8ea1acba-c630-4a22-a5a2-fdc9892c0a23",
  "seq": 1203,
  "patientNo": 3,
  "tick": 121,
  "generatedAt": "2026-01-15T12:02:00.004Z",
  "heartRateBpm": 77,
  "spo2Pct": 98,
  "temperatureC": 36.7
}
```

A **status** message carries the same fields as **ready** with `type` set to `status`. Send it after state changes and every five seconds, reading the committed position from storage. This lets a client detect a missing final push even if there is no later reading. Clients send no application messages.

### Final batch ordering

Route tick publication and status checks through the same serial dispatcher for the run. Enqueue live readings ahead of any status covering that batch, including periodic checks. If publication fails, record the failure, release the dispatcher and let the next check advertise the stored position. A terminal status triggers final reconciliation before the browser closes normally.

## Recovery sequence

Here the viewer's cursor **C** is 1,200. Its fixed recovery bound **H** is 1,350. A live reading with sequence 1,351 arrives while HTTP recovery is in progress.

```mermaid
sequenceDiagram
    participant B as Browser
    participant W as WebSocket
    participant A as History API
    B->>W: Reconnect with session
    W->>W: Register, buffer and read committed position
    W-->>B: ready with H = 1350
    B->>A: after 1200, through 1350, limit 100
    W-->>B: Live 1351
    B->>B: Hold 1351, keep C at 1200
    A-->>B: 1201 to 1300
    B->>A: after 1300, through 1350, limit 100
    A-->>B: 1301 to 1350
    B->>B: Apply through 1350, then apply 1351
```

1. Keep **C**, the largest sequence for which every reading from 1 through C has been applied. Start at zero for a fresh page. Restore a cursor only alongside the matching view state. Never reuse it across runs. Fetch run details on entry and refresh them when the state changes so the chart has the correct start time.
2. Subscribe before requesting history. Use the first **ready** position as H. Request pages in `(C, H]` with a separate page cursor. Keep H fixed even when live data arrives.
3. Validate run ID, sequence, patient and tick. Merge by `(runId, seq)`. Hold future events in order. Apply only the next contiguous event, discard copies already applied and flag conflicting payloads for investigation.
4. On a gap or a status ahead of C, repeat recovery from C through the latest confirmed position. Allow only one recovery loop per viewer. A stale response from a previous connection must never overwrite a new run.
5. After a disconnect, preserve C, ignore obsolete callbacks and reconnect with exponential delays starting at 0.5 seconds. Apply jitter and cap the total delay between attempts at four seconds. An online event can trigger an earlier retry. With no messages for 12 seconds, treat the connection as lost. On session expiry, stop reconnecting and require sign-in.

### Bounded memory

Limit each server send queue to 500 messages and each browser's pending map to 2,000 readings. On overflow, close the affected stream, keep C, discard unprocessed messages and reconcile on reconnect. After repeated overflow, show an incomplete view and offer manual retry. A slow viewer must never stall the recorder.

### The bug this test catches

If the browser moves its cursor to 1,351 as soon as that reading arrives, it can silently skip 150 readings. In the [recovery test](../experiments/recovery.cjs) I check that the cursor stays at 1,200 while 1,351 waits. Patient 03's reading 1,203 must appear exactly once after replay.
