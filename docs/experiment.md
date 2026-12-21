[RPM](../README.md) / 06

# How reliably do readings reach a browser?

**Study protocol** · [Runner](../experiments/README.md) · [Evidence](../reports/verification.md). The primary outcome is the share of scheduled readings that a browser receives over WebSocket within one second. A second outcome measures how much of the stored history the browser can recover.

The measured path starts at a scheduled tick and ends at the instrumented browser. It includes scheduler delay, generation, SQL commit, delivery and client processing up to validation. It excludes physical sensors, internet routing, human response and the time until a screen repaint.

## Workload

Each patient produces one reading containing three values per second for 300 seconds. Tick 1 is due at the start and tick 300 at second 299. Use seed 42, a fixed generator revision and a new run ID per trial. Every observer subscribes to the whole run before it starts.

| Case | Patients | Browsers | Planned per browser | Intervention |
| --- | ---: | ---: | ---: | --- |
| A · Baseline | 10 | 1 | 3,000 | No interruption |
| B · Recovery | 10 | 2 | 3,000 | Disconnect one observer from second 120 to 135. Keep the other connected as a control. |
| C · More patients | 100 | 1 | 30,000 | Increase generation tenfold with the same viewer count as A. |
| D · More viewers | 10 | 10 | 3,000 | Hold generation constant and increase fan-out. |
| E · Missing final push | 10 | 1 | 3,000 | Suppress only the last live reading after commit. Keep status updates and HTTP available. |

Use independent browser sessions. The operator can start via HTTP without adding a measured socket. In B, block the affected browser's HTTP and WebSocket traffic and close its existing connection. Let normal retries fail during the outage. Restore connectivity without forcing a reconnect. Record actual fault times and missed IDs. E filters the final message in Playwright and must have no publicly reachable fault switch.

## Measurement procedure

1. Record the Git revision, generator version, seed, application settings, JDK, database and browser versions, OS, CPU, memory, container limits and network topology. Run the server and browsers on the same host.
2. Warm up with a separate 30-tick run. Prepare a fresh plan for each measured trial. Rotate case order across **three repetitions per case**. Retain failures and report each observer separately.
3. Before starting, construct expected patient and tick pairs from the plan independently of the recorder. Wait for every **ready** message. If setup fails, record a setup failure and diagnose it before starting a replacement trial.
4. Record every validated observation before deduplication, including run, observer, patient, tick, sequence, channel, receipt time and payload comparison data. Separately record when each ID is applied to the view model. Exclude ready and status messages from reading counts.
5. Stop counting observations at **T + 330 seconds**, including 30 seconds for late replay. Keep the cutoff fixed even if the simulator stops early. Record the committed prefix at the cutoff through an independent read-only SQL snapshot. Report commits after the cutoff separately.
6. Join the plan, stored rows, raw receptions and applied IDs. Verify the values, sequence formula and run membership. A successful server send alone provides no evidence of receipt.

**Clock discipline** · Use the common host wall clock for the scheduled instant and browser reception time. Check wall-clock elapsed time against monotonic elapsed time in each process. Flag negative delays or clock jumps and exclude affected timing claims while retaining the trial's count data. Record monotonic recovery duration within the affected observer. A cross-machine study needs independently measured clock uncertainty.

## Metrics

For each trial, let **P** be planned IDs and **D** be valid, committed IDs in P at the cutoff. For each observer, **W** is the subset of D seen over WebSocket, **R** the subset seen through replay and **A** the subset applied to the view model. Count a reception only after matching the stored identity and payload. Report unexpected IDs, payload mismatches and invalid messages separately.

| Metric | Calculation | Interpretation |
| --- | --- | --- |
| Recording completeness | count(D) / count(P) | Did the simulator and recorder keep up? |
| On-time live delivery | count of IDs in W whose first valid live receipt was 0–1,000 ms after schedule, divided by count(P) | Includes missed ticks and outages in the denominator |
| Live coverage | count(W) / count(D) | Which stored readings ever arrived over WebSocket? |
| Eventual coverage | count(W ∪ R) / count(D) | Did the browser receive the retained data by the cutoff? |
| Recovered only | count(R ∖ W) | How many readings required replay? |
| Applied completeness | count(A) / count(P) | Can the actual view account for the original plan? |
| Duplicates | Valid raw receipts minus count(W ∪ R). Count repeat applications separately. | Replay overlap can be harmless, duplicate chart entries are a defect. |
| Reordering | First receipts below the highest sequence already observed, split by channel | Separates late replay from live ordering defects |
| Live latency | First valid live receipt time minus scheduled time for each ID in W | Report sample count and nearest-rank p50, p95 and p99 alongside coverage. |
| Recovery duration | Time from restoration of connectivity until the applied cursor reaches the first post-reconnect ready position | Includes reconnect delay. If the bound is never reached, report failure at cutoff. |

Show zero-denominator ratios as **N/A**. Also report raw counts. A trial with an incomplete database can have perfect replay coverage. For this reason, always show recording and applied completeness beside eventual coverage.

### Illustrative calculation

Assume the database commits all 3,000 planned rows. One viewer misses exactly 150 live events and retrieves those 150 only through HTTP. The other 2,850 arrive on time. That viewer would have **95% on-time live delivery** and **100% eventual coverage**. Reporting only the latter would hide the outage.

## What would count as success?

These are engineering targets for the first local experiment, with no clinical meaning.

- **A** · All 3,000 readings committed and applied, at least 99% on time, p95 live latency at most 500 ms and no duplicate applications.
- **B** · The control meets A. The interrupted browser catches up within five seconds of connectivity returning, with full eventual coverage. Report its on-time share even if recovery succeeds.
- **C and D** · Exploratory. Compare individual observers with A. Report the slowest observer, messages and network bytes per second, heap, peak queue depth and database timing. Identify the first limit encountered.
- **E** · Sequence 3,000 appears only through replay and is applied exactly once. The view reaches the final committed position before the cutoff.
- **All cases** · Any incorrect value, cross-run event, unauthorized delivery or repeated application fails the integrity check. An interrupted or cancelled trial cannot pass by shrinking its plan.

## Publishing the evidence

For each observer, publish case, trial, environment reference, planned, committed, live, on-time, replay-only, received, applied, duplicate and mismatch counts, latency percentiles, recovery duration and outcome. Keep raw diagnostic traces local. Summarize the median and range across repetitions and include a timeline for at least one failure or induced outage.

Three repetitions can reveal regressions and suggest bottlenecks. They cannot establish production availability. Shared CPU, database caching, browser timer throttling and the load generator itself can influence the results. Do not extrapolate to remote hardware or real patient monitoring.

Next · [Build plan](roadmap.md)
