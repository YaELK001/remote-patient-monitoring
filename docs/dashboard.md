[RPM](../README.md) / 01

# Reading the dashboard

A learner should be able to break one connection, watch a second browser keep receiving readings, then explain exactly what the first browser missed.

![Patient 03 during real browser recovery](assets/rpm-dashboard.png)

*Browser capture based on the [supplied concept](assets/rpm-dashboard-concept.png). See the [mobile capture](assets/rpm-mobile.png). The shaded interval represents missing observations. The line ends at the last known sample.*

## Visual design

- **Header.** Use the pink pulse mark with **RPM** and **Remote Patient Monitoring**. Show the simulated patient count in the same header.
- **Patient and vitals.** Place the selected patient and last-known timestamp beside three rounded cards for heart rate, oxygen saturation and temperature. Use lavender for heart rate and temperature, and soft pink for oxygen saturation. Pair each icon with a text label and a visible unit.
- **Trend.** Use a wide purple chart panel with a pink line, readable axes and a hatched outage interval. Label the duration inside the gap when space permits.
- **Recovery.** Place the written connection status, number of readings awaiting replay and applied count below the chart. The pink progress bar tracks the share applied across the run during catch-up.
- **Small screens.** Let the header wrap and the vital cards reflow above the chart. Keep the sample time, connection status and replay counts readable as the layout narrows.

## The demo

1. **Prepare a run.** Sign in as an operator, select the ten-patient preset and open the same run in a second browser as a viewer. Both screens identify all data as simulated.
2. **Start together.** Wait for both screens to say **Ready**. Start the five-minute run. Select Patient 03. The browser receives a single reading per patient each second with heart rate in beats per minute, oxygen saturation in percent and temperature in degrees Celsius.
3. **Interrupt one browser.** After tick 120, disconnect the viewer for 15 ticks. Leave the operator connected. The viewer keeps the last values and their sample time visible. It stops drawing the trend.
4. **Reconnect.** In the illustrated case, the server has stored 1,350 readings. The viewer has applied 1,200. The shaded interval covers 15 missing points for Patient 03. The footer counts 150 missing readings across all ten patients.
5. **Observe recovery.** Replayed points fill their original positions. Newer live messages wait behind gaps. Use the [study runner](../experiments/README.md) to distinguish on-time delivery from recovery. The dashboard shows application progress.

Use the [controlled experiment](experiment.md) for precise timings. Manually toggling a connection can miss a different number of ticks.

## Who can do what

| Person | Goal | Visible controls |
| --- | --- | --- |
| Viewer | Follow an existing run from a link | Patient selector, latest values, recent trend, sample time, run progress and connection status |
| Operator | Generate a reproducible workload | Viewer controls plus prepare, start and cancel |
| Developer | Evaluate delivery | A local test harness reconciles observations against the database after a trial |

Both dashboard roles can see the entire synthetic run. Patient selection filters the view locally. There are no patient accounts, device uploads, free-text notes or real identities.

## Connection states

The browser's connection state is independent of the simulator's lifecycle. A run can finish while a viewer is offline.

| State | When it appears | What the viewer sees |
| --- | --- | --- |
| Connecting | Opening a run or retrying | No current-data claim while the browser establishes the feed |
| Ready | Subscribed to a prepared run | Waiting for the operator, with empty values |
| Live | Running, caught up to the latest known position and receiving fresh data | New values, sample times and the selected trend |
| Stale | The latest sample's scheduled time is at least three seconds old during a running simulation, or the first sample is three seconds overdue | Last known values, their sample time and a text warning even if the socket is still open |
| Disconnected | Socket closed or health check failed | Last known sample time and reconnect status |
| Catching up | Stored readings are ahead of the browser | Progress across all patients and blank gaps in the trend |
| Finished, cancelled or interrupted | The server reports a terminal state and replay is complete | Final counts and the terminal state, with any shortfall shown |

Disconnected and catching up take priority over stale. If authentication expires, clear the view and request sign-in. If recovery fails, retain an explicit incomplete state. A heartbeat or an old replayed sample must never make stale data look fresh.

## Presentation rules

- Keep the simulation label and connection text visible on narrow screens. Support keyboard navigation and a tabular alternative to the trend.
- Retain up to 120 recent samples per patient in the view. Display elapsed time from the scheduled tick, with the original UTC timestamp available for inspection.
- Use text and shape alongside color. Announce state changes to assistive technology without reading every incoming value aloud. Never connect points across a gap or substitute zero for a missing reading.
- Show transport problems only. This project makes no medical judgments and defines no clinical thresholds.

Next · [System architecture](architecture.md)
