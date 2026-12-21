# RPM — Remote Patient Monitoring

I'm studying Medical Informatics, and I built this project to answer a question I had about live patient dashboards. If the connection drops for 15 seconds and the chart looks complete afterwards, how much did the person watching it actually miss?

I used simulated patients so I could repeat the same experiment and disconnect one browser while another kept receiving data. Each patient gets one reading per second with heart rate, oxygen saturation and temperature. There are no real patient records here, and the values aren't meant for clinical use.

![Patient 03 during recovery. The chart has a 15-second gap and the browser has applied 1,200 of 1,350 readings.](docs/assets/rpm-dashboard.png)

In this screenshot the gap is **15 samples for Patient 03**. The counter says **150** because it includes all ten patients.

## What I found

I expected a 15-second disconnect to cost exactly 150 live readings. In three runs the browser missed **160, 160 and 150**. Reconnecting can take long enough to miss the next batch too.

The browser filled in every gap from PostgreSQL. Looking only at the finished chart, I would have reported 100% recovery and missed the more interesting result. Across the five-minute runs with an outage, only **94.67–95%** of readings reached that browser live within one second. In the baseline runs, all of them did.

I ran the server, database and browsers on one Mac. The [experiment](docs/experiment.md), [results](reports/study.md) and [test notes](reports/verification.md) explain what I measured and where those numbers stop being useful.

## Run the dashboard

You'll need Java 21 and Docker Compose. The commands below work in Bash or Zsh from the project folder. I used [native PostgreSQL 18](docs/roadmap.md#database-options) for my tests. If you use that option, skip the Docker command.

Choose three different passwords. The prompts hide what you type. Keep the database password for the next time you start the same Docker volume.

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

Open [RPM](http://127.0.0.1:8080/) and sign in as `operator` with the operator password you just chose. Prepare the default run (10 patients, 300 seconds, seed 42).

Copy the run link into a private browser window, sign in as `viewer` and select Patient 03 in both windows. Once both show **Ready**, start the run from the operator window. Try reloading the viewer halfway through. The other window keeps updating while the viewer retrieves the earlier readings.

Both windows should finish with 3,000 readings. Save the link if you want to open the run again. RPM keeps finished runs for seven days.

Press Ctrl+C to stop the server. If you used Docker, `docker compose down` stops PostgreSQL and keeps the data.

### If the page won't open

Keep the terminal running and use `127.0.0.1` in the address. The WebSocket checks the exact origin. If port 8080 is busy, run `export RPM_PORT=18080` before starting Spring Boot and open [port 18080](http://127.0.0.1:18080/). A restart signs everyone out and marks a running simulation as interrupted.

## How it works

The Java simulator creates a batch of readings every second. Spring Boot saves the batch in one PostgreSQL transaction, then sends the readings over WebSocket. When the browser spots a gap, it fetches the missing range over HTTP. The dashboard uses plain JavaScript and SVG.

The easiest way to follow the code is to [trace six readings](docs/roadmap.md#1-record-a-repeatable-run). For more detail, see the [architecture diagrams](docs/architecture.md), [database schema](docs/data-model.md), [replay example](docs/protocol.md#recovery-sequence), [dashboard states](docs/dashboard.md) and [access rules](docs/security.md).

## Tests

`./mvnw test` runs the Java unit tests. Use `./mvnw verify` for the PostgreSQL tests too. By default they start a separate database through Testcontainers, so Docker needs to be running. There's also a [native test setup](docs/roadmap.md#database-options).

With Node 24, run `node --test src/test/js/*.test.mjs` for the browser logic and measurement tests. The [Playwright instructions](experiments/README.md) cover the two-window demo and the full study.
