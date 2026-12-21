# How reliably do readings reach a browser?

My research question was *Wie zuverlässig lassen sich Vitaldaten in Echtzeit übertragen?* I needed a definition of “real time” that I could actually test. I chose one second because that's when the next sample is due. It's a project target, not a medical threshold.

A reading can arrive late and still end up in the right place on the chart. So I counted how many readings arrived live within one second and how many the browser eventually recovered. The [results](../reports/study.md) show both.

I started the clock when a tick was due and stopped it when the browser received the message. That includes scheduler delay, generation and the database transaction. It leaves out chart rendering and anything a real sensor or internet connection would add.

## Workload

Each patient produces one reading containing three values per second for 300 seconds. Tick 1 is due at the start and tick 300 at second 299. Each trial gets a new run ID. Every observer subscribes to the whole run before it starts.

| Case | Patients | Browsers | Planned per browser | Intervention |
| --- | ---: | ---: | ---: | --- |
| A · Baseline | 10 | 1 | 3,000 | No interruption |
| B · Recovery | 10 | 2 | 3,000 | Disconnect one observer from second 120 to 135. Keep the other connected as a control. |
| C · More patients | 100 | 1 | 30,000 | Increase generation tenfold with the same viewer count as A. |
| D · More viewers | 10 | 10 | 3,000 | Hold generation constant and increase fan-out. |
| E · Missing final push | 10 | 1 | 3,000 | Suppress only the last live reading after commit. Keep status updates and HTTP available. |

## How I ran the tests

I used [Playwright](../experiments/README.md) to sign each viewer into a separate browser session. The operator started the run over HTTP, so there was no extra operator socket in the measurements.

After a 30-tick warmup I ran each case three times, rotating the order. I kept seed 42 and the same generator version throughout. Every viewer had to be ready before the first tick.

In B, I closed one viewer's socket and took that browser offline. Its normal retries continued. In E, Playwright dropped just the final live reading. I left the status messages alone so I could see whether the browser would notice the gap by itself.

I logged arrivals before removing duplicates and logged each reading again when the dashboard applied it. At 330 seconds I stopped counting, giving replay another 30 seconds. I checked for completion before that deadline and compared the count with a read-only SQL snapshot afterwards. If the count is still changing, the runner marks the cutoff unverified.

All processes shared a host clock. I compared browser elapsed time against a monotonic timer and excluded timing claims for clock errors. The [test notes](../reports/verification.md) describe the machine and the limitations.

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
- **C and D** · Exploratory. Compare individual observers with A. I tracked the slowest viewer, message counts, estimated JSON bytes, sampled heap and queue depth, and transaction times.
- **E** · Sequence 3,000 appears only through replay and is applied exactly once. The view reaches the final committed position before the cutoff.
- **All cases** · Any incorrect value, cross-run event, unauthorized delivery or repeated application fails the integrity check. An interrupted or cancelled trial cannot pass by shrinking its plan.

## What I would change in a larger study

Three runs per case were enough to see the outage cross a tick boundary. They tell me very little about rare failures. I'd repeat the experiment on separate machines with measured clock differences and a real network between them. The current [results](../reports/study.md) include all observers, including the slowest one.
