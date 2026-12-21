# Who can use RPM?

I wanted to open the dashboard in two windows and disconnect one without accidentally stopping the experiment. That's why the operator and viewer have separate accounts. Both can see all simulated patients. Only the operator can change a run.

The link identifies a run. Anyone opening it still has to sign in. The browser never gets database credentials, and there's no endpoint for uploading measurements.

## Where I ran it

The app listens on loopback. I used HTTP and WebSocket on the same Mac, with the exact origin checked during the WebSocket handshake. The [setup](../README.md#run-the-dashboard) uses one database owner for migrations, recording and cleanup. The study opens a read-only JDBC connection with that account. A separate account with SELECT permission would give the database a way to enforce that restriction too.

Spring Flyway settings can supply separate migration credentials. The cleanup job accepts `RPM_CLEANUP_DB_USER` and `RPM_CLEANUP_DB_PASSWORD` together. I haven't tested separate roles or configured TLS. This setup is for local experiments with generated values. It has no patient-level permissions.

## Access matrix

| Capability | Anonymous | Viewer | Operator |
| --- | :---: | :---: | :---: |
| Sign-in page and required assets | Yes | Yes | Yes |
| Dashboard, open run, run detail and replay | No | Yes | Yes |
| WebSocket upgrade for a retained run | No | Yes | Yes |
| Prepare, start and cancel | No | No | Yes |
| Write a reading, access SQL or change a role through the dashboard | No | No | No |

## What happens when I sign out?

The login form gets a CSRF token before it submits the password. Once signed in, the browser gets a fresh token for actions such as starting a run or logging out. Spring Security checks the role on the server even if someone bypasses the buttons. The two passwords come from environment variables and must be different. The application stores BCrypt hashes in memory and limits repeated login failures.

The session cookie is HttpOnly and SameSite=Strict. A WebSocket connection also needs a valid session, a retained run and an allowed origin. The client can listen but can't submit readings. On logout the server closes sockets for that session. Restarting the server means signing in again.

I tested logout while the browser was waiting for a replay page. The viewer returned to sign-in and the old readings disappeared. The [browser checks](../experiments/README.md) include this case.

I used the Spring guides on [password storage](https://docs.spring.io/spring-security/reference/features/authentication/password-storage.html) and [WebSocket authentication](https://docs.spring.io/spring-security/reference/servlet/integrations/websocket.html), along with OWASP's [CSRF](https://cheatsheetseries.owasp.org/cheatsheets/Cross-Site_Request_Forgery_Prevention_Cheat_Sheet.html) and [WebSocket](https://cheatsheetseries.owasp.org/cheatsheets/WebSocket_Security_Cheat_Sheet.html) notes.

## Abuse and failure tests

I kept the limits small enough to test on a laptop. The table lists what to check if those limits change.

| Risk | Control and expected behavior |
| --- | --- |
| Unbounded work | Cap one open run at 100 patients and 300 ticks, JSON request bodies at 4 KiB, replay pages at 500 rows, sockets at two per session and 20 total. Reject attempts above the caps. |
| Reconnect loops | Limit upgrades per session to 30 per minute and return 429 on excess attempts. Use jittered backoff and separate authenticated sessions for load trials. |
| Slow reader | Enforce the [queue limits](protocol.md#recovery-sequence) and a bounded send timeout. Isolate that connection. Healthy observers must still advance. |
| Malformed data | Validate UUIDs, numeric ranges and lifecycle transitions on the server. Use bound SQL parameters. Render values as text. Reject unknown input fields and never echo raw payloads in error pages. |
| Information exposure | Keep management endpoints on loopback with restricted access. Allow only the required health and metric endpoints. Keep environment and heap dumps inaccessible. [Actuator guidance](https://docs.spring.io/spring-boot/reference/actuator/endpoints.html) |
| Secret leakage | Keep credentials, private keys, local overrides and database volumes outside Git. Log counts, timings, state changes and rejection categories. Exclude session IDs, tokens, full payloads and connection strings. |

Before any network exposure, re-evaluate identity, permissions, TLS termination, storage protection, incident response and data retention. The local demo is the only deployment in scope.
