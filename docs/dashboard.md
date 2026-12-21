# What the viewer sees

The most important detail on this screen is the time next to the patient. A heart rate of 71 bpm can look current even when the connection has been down for 15 seconds. Once the feed stops, the dashboard labels it as the last known value and keeps the original sample time.

![Patient 03 with a 15-second gap in the chart](assets/rpm-dashboard.png)

I kept the three cards and the purple chart from the [original design reference](assets/rpm-dashboard-concept.png). The shaded strip marks the part of the run the browser hasn't filled in yet. Drawing a line through it would suggest we knew what happened. On a [phone](assets/rpm-mobile.png), the cards stack above the chart.

## The demo

1. [Start RPM](../README.md#run-the-dashboard) and prepare ten patients for 300 seconds. Copy the run link into a private window and sign in as the viewer.
2. Select Patient 03 in both windows. Wait for **Ready**, then start the run as the operator.
3. Watch the viewer around the two-minute mark. In the [controlled test](../experiments/README.md), I disconnect just that browser after tick 120. The operator keeps seeing new readings.
4. When the viewer reconnects, it has applied 1,200 readings and the database has 1,350. The chart is missing 15 points for the selected patient. The progress bar counts the backlog for everyone.
5. Open **Recent readings** to check the individual samples. Patient 03's first missing reading is sequence 1,203. It should appear once after recovery.

If you try this by hand, the gap may be a little longer. The [study](../reports/study.md#outage-timeline) shows how the timing varied.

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

## Checking a value

The chart keeps up to 120 recent samples for each patient. I use elapsed time on the axis because it's easier to compare two runs that started at different times. The table gives the scheduled UTC time and exact values. A missing sample stays blank. Zero would mean something different.

The status text describes the connection and data freshness. RPM doesn't interpret symptoms or issue clinical alerts.
