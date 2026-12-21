# What happened when I disconnected one viewer?

The easiest comparison in these tables is **B1 vs B2**. They watched the same ten patients at the same time. B1 stayed connected. B2 went offline for about 15 seconds. Both ended up with 3,000 readings each time, but B2 needed replay for 160 readings in the first two trials and 150 in the third.

A is the baseline. C increases the patient count to 100. D has ten viewers, and E drops the final live message. The [experiment notes](../docs/experiment.md) explain the setup. I recorded the [test environment and limitations](verification.md) separately.

All 45 observer checks passed. For C and D I checked data integrity and clock consistency without setting a speed target. Each row below gives the median across three runs, with the lowest and highest results in parentheses.

## Median and range across repetitions

| Observer | On time / plan (%) | Received / SQL (%) | Applied / plan (%) | Live p95 (ms) | Recovery (ms) |
| --- | --- | --- | --- | --- | --- |
| A1 | 100 (100–100) | 100 (100–100) | 100 (100–100) | 21 (20–22) | N/A |
| B1 | 100 (100–100) | 100 (100–100) | 100 (100–100) | 24 (22–25) | N/A |
| B2 | 94.67 (94.67–95) | 100 (100–100) | 100 (100–100) | 24 (23–25) | 29 (15–33) |
| C1 | 100 (100–100) | 100 (100–100) | 100 (100–100) | 31 (29–32) | N/A |
| D1 | 100 (100–100) | 100 (100–100) | 100 (100–100) | 32 (32–34) | N/A |
| D2 | 100 (100–100) | 100 (100–100) | 100 (100–100) | 33 (32–33) | N/A |
| D3 | 100 (100–100) | 100 (100–100) | 100 (100–100) | 34 (29–36) | N/A |
| D4 | 100 (100–100) | 100 (100–100) | 100 (100–100) | 31 (29–33) | N/A |
| D5 | 100 (100–100) | 100 (100–100) | 100 (100–100) | 33 (32–34) | N/A |
| D6 | 100 (100–100) | 100 (100–100) | 100 (100–100) | 34 (32–35) | N/A |
| D7 | 100 (100–100) | 100 (100–100) | 100 (100–100) | 31 (29–31) | N/A |
| D8 | 100 (100–100) | 100 (100–100) | 100 (100–100) | 29 (29–35) | N/A |
| D9 | 100 (100–100) | 100 (100–100) | 100 (100–100) | 34 (33–36) | N/A |
| D10 | 100 (100–100) | 100 (100–100) | 100 (100–100) | 34 (32–34) | N/A |
| E1 | 99.97 (99.97–99.97) | 100 (100–100) | 100 (100–100) | 30 (30–32) | N/A |

## Counts and latency by observer

I used the first valid live arrival for each reading. The last three numeric columns show latency in milliseconds. A p95 of 20 means 95% of those arrivals took 20 ms or less. “Copies” counts extra arrivals, while “Repeats” counts readings the dashboard applied more than once.

| Trial | Observer | Plan | SQL | Live | On time | Replay only | Received | Applied | Copies | Repeats | Mismatches | p50 | p95 | p99 | Result |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 1 | A1 | 3000 | 3000 | 3000 | 3000 | 0 | 3000 | 3000 | 0 | 0 | 0 | 13 | 20 | 22 | Pass |
| 1 | B1 | 3000 | 3000 | 3000 | 3000 | 0 | 3000 | 3000 | 0 | 0 | 0 | 13 | 22 | 37 | Pass |
| 1 | B2 | 3000 | 3000 | 2840 | 2840 | 160 | 3000 | 3000 | 0 | 0 | 0 | 13 | 23 | 37 | Pass |
| 1 | C1 | 30000 | 30000 | 30000 | 30000 | 0 | 30000 | 30000 | 0 | 0 | 0 | 22 | 29 | 34 | Pass |
| 1 | D1 | 3000 | 3000 | 3000 | 3000 | 0 | 3000 | 3000 | 0 | 0 | 0 | 25 | 34 | 37 | Pass |
| 1 | D2 | 3000 | 3000 | 3000 | 3000 | 0 | 3000 | 3000 | 0 | 0 | 0 | 23 | 33 | 35 | Pass |
| 1 | D3 | 3000 | 3000 | 3000 | 3000 | 0 | 3000 | 3000 | 0 | 0 | 0 | 25 | 34 | 37 | Pass |
| 1 | D4 | 3000 | 3000 | 3000 | 3000 | 0 | 3000 | 3000 | 0 | 0 | 0 | 17 | 29 | 33 | Pass |
| 1 | D5 | 3000 | 3000 | 3000 | 3000 | 0 | 3000 | 3000 | 0 | 0 | 0 | 24 | 33 | 36 | Pass |
| 1 | D6 | 3000 | 3000 | 3000 | 3000 | 0 | 3000 | 3000 | 0 | 0 | 0 | 22 | 32 | 34 | Pass |
| 1 | D7 | 3000 | 3000 | 3000 | 3000 | 0 | 3000 | 3000 | 0 | 0 | 0 | 17 | 29 | 33 | Pass |
| 1 | D8 | 3000 | 3000 | 3000 | 3000 | 0 | 3000 | 3000 | 0 | 0 | 0 | 18 | 29 | 34 | Pass |
| 1 | D9 | 3000 | 3000 | 3000 | 3000 | 0 | 3000 | 3000 | 0 | 0 | 0 | 23 | 33 | 37 | Pass |
| 1 | D10 | 3000 | 3000 | 3000 | 3000 | 0 | 3000 | 3000 | 0 | 0 | 0 | 20 | 32 | 34 | Pass |
| 1 | E1 | 3000 | 3000 | 2999 | 2999 | 1 | 3000 | 3000 | 0 | 0 | 0 | 23 | 30 | 32 | Pass |
| 2 | A1 | 3000 | 3000 | 3000 | 3000 | 0 | 3000 | 3000 | 0 | 0 | 0 | 15 | 22 | 24 | Pass |
| 2 | B1 | 3000 | 3000 | 3000 | 3000 | 0 | 3000 | 3000 | 0 | 0 | 0 | 16 | 25 | 28 | Pass |
| 2 | B2 | 3000 | 3000 | 2840 | 2840 | 160 | 3000 | 3000 | 0 | 0 | 0 | 16 | 25 | 28 | Pass |
| 2 | C1 | 30000 | 30000 | 30000 | 30000 | 0 | 30000 | 30000 | 0 | 0 | 0 | 26 | 31 | 32 | Pass |
| 2 | D1 | 3000 | 3000 | 3000 | 3000 | 0 | 3000 | 3000 | 0 | 0 | 0 | 21 | 32 | 34 | Pass |
| 2 | D2 | 3000 | 3000 | 3000 | 3000 | 0 | 3000 | 3000 | 0 | 0 | 0 | 23 | 32 | 35 | Pass |
| 2 | D3 | 3000 | 3000 | 3000 | 3000 | 0 | 3000 | 3000 | 0 | 0 | 0 | 28 | 36 | 37 | Pass |
| 2 | D4 | 3000 | 3000 | 3000 | 3000 | 0 | 3000 | 3000 | 0 | 0 | 0 | 25 | 33 | 35 | Pass |
| 2 | D5 | 3000 | 3000 | 3000 | 3000 | 0 | 3000 | 3000 | 0 | 0 | 0 | 27 | 34 | 36 | Pass |
| 2 | D6 | 3000 | 3000 | 3000 | 3000 | 0 | 3000 | 3000 | 0 | 0 | 0 | 26 | 34 | 36 | Pass |
| 2 | D7 | 3000 | 3000 | 3000 | 3000 | 0 | 3000 | 3000 | 0 | 0 | 0 | 21 | 31 | 34 | Pass |
| 2 | D8 | 3000 | 3000 | 3000 | 3000 | 0 | 3000 | 3000 | 0 | 0 | 0 | 27 | 35 | 37 | Pass |
| 2 | D9 | 3000 | 3000 | 3000 | 3000 | 0 | 3000 | 3000 | 0 | 0 | 0 | 29 | 36 | 38 | Pass |
| 2 | D10 | 3000 | 3000 | 3000 | 3000 | 0 | 3000 | 3000 | 0 | 0 | 0 | 26 | 34 | 36 | Pass |
| 2 | E1 | 3000 | 3000 | 2999 | 2999 | 1 | 3000 | 3000 | 0 | 0 | 0 | 22 | 30 | 33 | Pass |
| 3 | A1 | 3000 | 3000 | 3000 | 3000 | 0 | 3000 | 3000 | 0 | 0 | 0 | 16 | 21 | 23 | Pass |
| 3 | B1 | 3000 | 3000 | 3000 | 3000 | 0 | 3000 | 3000 | 0 | 0 | 0 | 19 | 24 | 26 | Pass |
| 3 | B2 | 3000 | 3000 | 2850 | 2850 | 150 | 3000 | 3000 | 0 | 0 | 0 | 19 | 24 | 27 | Pass |
| 3 | C1 | 30000 | 30000 | 30000 | 30000 | 0 | 30000 | 30000 | 0 | 0 | 0 | 27 | 32 | 34 | Pass |
| 3 | D1 | 3000 | 3000 | 3000 | 3000 | 0 | 3000 | 3000 | 0 | 0 | 0 | 23 | 32 | 35 | Pass |
| 3 | D2 | 3000 | 3000 | 3000 | 3000 | 0 | 3000 | 3000 | 0 | 0 | 0 | 25 | 33 | 35 | Pass |
| 3 | D3 | 3000 | 3000 | 3000 | 3000 | 0 | 3000 | 3000 | 0 | 0 | 0 | 19 | 29 | 32 | Pass |
| 3 | D4 | 3000 | 3000 | 3000 | 3000 | 0 | 3000 | 3000 | 0 | 0 | 0 | 22 | 31 | 35 | Pass |
| 3 | D5 | 3000 | 3000 | 3000 | 3000 | 0 | 3000 | 3000 | 0 | 0 | 0 | 24 | 32 | 35 | Pass |
| 3 | D6 | 3000 | 3000 | 3000 | 3000 | 0 | 3000 | 3000 | 0 | 0 | 0 | 26 | 35 | 36 | Pass |
| 3 | D7 | 3000 | 3000 | 3000 | 3000 | 0 | 3000 | 3000 | 0 | 0 | 0 | 21 | 31 | 34 | Pass |
| 3 | D8 | 3000 | 3000 | 3000 | 3000 | 0 | 3000 | 3000 | 0 | 0 | 0 | 20 | 29 | 34 | Pass |
| 3 | D9 | 3000 | 3000 | 3000 | 3000 | 0 | 3000 | 3000 | 0 | 0 | 0 | 25 | 34 | 35 | Pass |
| 3 | D10 | 3000 | 3000 | 3000 | 3000 | 0 | 3000 | 3000 | 0 | 0 | 0 | 26 | 34 | 36 | Pass |
| 3 | E1 | 3000 | 3000 | 2999 | 2999 | 1 | 3000 | 3000 | 0 | 0 | 0 | 27 | 32 | 33 | Pass |

## Outage timeline

Times start at the beginning of each run. The recovery column measures how long B2 took after I requested reconnection to apply everything the server reported in its first ready message.

| Trial | Offline at (ms) | Restore requested at (ms) | Ready prefix applied after restore (ms) | Replay only |
| --- | --- | --- | --- | --- |
| 1 | 120006 | 135003 | 33 | 160 |
| 2 | 120006 | 135004 | 29 | 160 |
| 3 | 120005 | 135002 | 15 | 150 |

## Sampled load

The queue column reads zero throughout. I sampled every two seconds, so a queue could have filled and drained between samples. Heap values are the largest samples I observed. JSON estimates exclude framing, control messages and history. See [measurement limits](../experiments/README.md).

| Trial | Case | Live messages/s | Live JSON bytes/s | Heap MiB | Queue | Mean SQL transaction (ms) | Samples | Sample errors |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 1 | C | 100 | 19420.3 | 62.87 | 0 | 9.31 | 150 | 0 |
| 1 | D | 100 | 19238.3 | 60.07 | 0 | 3.7 | 150 | 0 |
| 2 | C | 100 | 19420.3 | 59.56 | 0 | 9.88 | 150 | 0 |
| 2 | D | 100 | 19238.3 | 60.66 | 0 | 4.83 | 150 | 0 |
| 3 | C | 100 | 19420.3 | 62.15 | 0 | 10.47 | 150 | 0 |
| 3 | D | 100 | 19238.3 | 61.28 | 0 | 3.93 | 150 | 0 |
