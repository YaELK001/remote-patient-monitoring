# Reproducing the browser tests

I'd start with `smoke.cjs`. It takes a few seconds and answers a useful question. If the viewer misses the middle two readings of a six-reading run, does it still end up with all six in order?

Start the [dashboard](../README.md#run-the-dashboard) with a dedicated database and no open run. In a second terminal, set the same `RPM_OPERATOR_PASSWORD`, `RPM_VIEWER_PASSWORD` and `RPM_DB_PASSWORD`. These instructions use Node 24, npm and JDK 21. Run the commands from the repository root.

## Set up the browser and SQL driver

```bash
export RPM_BASE_URL=http://127.0.0.1:8080
export RPM_DB_URL=jdbc:postgresql://127.0.0.1:5432/rpm
export RPM_DB_USER=rpm
npm --prefix experiments install --ignore-scripts
./experiments/node_modules/.bin/playwright install chromium
./mvnw dependency:copy-dependencies -DincludeArtifactIds=postgresql
```

## Short checks

```bash
node --test src/test/js/*.test.mjs
node experiments/smoke.cjs
node experiments/faults.cjs
```

## Five-minute recovery test

```bash
node experiments/recovery.cjs
java -cp 'target/dependency/*' experiments/QueryPlans.java
```

## Measuring delivery

The pilot is a quick check. The full study takes about 85 minutes, so keep the computer awake.

```bash
node experiments/study.cjs --pilot
node experiments/study.cjs >target/study.jsonl
node experiments/report.cjs target/study.jsonl >target/study.md
```

## Options and common problems

Set `RPM_CHROME` to an existing Chrome executable to use that browser instead. Set `RPM_JDBC_JAR` to the PostgreSQL driver path if it is outside target/dependency. For a separate evaluator account set RPM_DB_USER and RPM_DB_PASSWORD in the observer shell to a role with SELECT on reading. Snapshot.java requests a read-only connection. The app process has its own environment.

- **Smoke** suppresses two live messages and delays their HTTP replay until the simulation finishes. It checks ordered application, role visibility, mobile width, reload and sign-out.
- **Faults** tests stale data, a silent socket, logout during replay, finishing offline, reload during replay and cancellation before start.
- **QueryPlans** inspects indexed replay and recent patient history on the largest completed simulation.
- **Recovery** keeps an operator connected and gates the viewer WebSocket and HTTP pages in Playwright. It takes about five minutes. It asserts the intermediate positions 1,200, 1,300 and 1,351 before comparing both browsers with SQL. It relies on reconnecting within a one-second window and can fail on a busy machine. A failed run can remain open. Cancel that lab run before retrying. Capture files go under target/captures. The duplicate-page case also runs independently in the replay fixtures.
- **Restart** manually stop the app during an active run after its first tick, restart it against the same database, then execute `node experiments/reopen.cjs RUN_UUID` with that run ID. It signs in again and checks the interrupted prefix against SQL.
- **Pilot** tries A through E once each, 10 ticks, three seconds to drain and a disconnect from second 2 to 5. Treat it as a harness check.
- **Study** warms up for 30 ticks and rotates the [five cases](../docs/experiment.md) three times. The operator uses HTTP only. Each observer has a separate browser context. Recovery time starts just before asking Playwright to restore connectivity. No fault endpoint is exposed.

## Reading the output

The runner writes local event logs under `target/trials`. Keep them private. Standard output contains JSON summaries. A failed trial sets a nonzero exit code. Setup errors appear on stderr. Browser events after cutoff are excluded. The runner verifies a completed position before cutoff and compares it with SQL afterward. If the position is still changing, it flags the trial unverified. In that case the SQL count is a later observation and cannot be attributed to the cutoff. The report uses counts so a zero denominator can be displayed as N/A.

For C and D, sampled heap and queue maxima can miss short spikes. Transaction duration averages use the difference in Actuator totals between samples. Byte counts estimate reserialized live JSON payloads and exclude control frames, headers and network overhead. Check clock flags before interpreting percentiles. Browser callback timestamps measure receipt before drawing. The runner compares clock intervals within each observer, without independent JVM clock calibration.
