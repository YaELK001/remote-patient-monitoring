[RPM](../README.md) / 05

# Security design

The first release is a **local simulation lab**. Its assets are session credentials, the integrity of the generated stream, experiment results and the availability of the host. A browser tab, an authenticated viewer and a slow client can each cause different problems.

Only generated data belongs here. The design provides no import route, clinical workflows, patient-level authorization or medical compliance claims. A real deployment would require a separate risk assessment and design.

## Trust boundaries

| Boundary | Proposed rule | Test to demonstrate it |
| --- | --- | --- |
| Browser to application | Bind the development server to loopback. Serve scripts, styles and data from one configured origin. Use HTTPS and WSS with a locally trusted certificate for the secure profile. | Requests from an unlisted origin cannot open a socket, even with a valid cookie. |
| Browser to simulator | Only the operator can prepare, start or cancel. Only the internal simulator can create samples. | A viewer's start request returns 403. No public endpoint accepts a reading. |
| Application to database | PostgreSQL listens on a private interface or loopback. The app can read, create runs, update run progress and insert data. Use separate credentials for schema migration, cleanup and read-only evaluation. | The normal application account cannot change the schema, rewrite stored readings or delete a run. |
| Local metrics to GitHub | Keep raw trial files local. Publish reviewed aggregates, environment metadata and synthetic examples only. | Inspect the generated report, tracked files and logs for credentials, cookies and identifying machine paths. |

## Access matrix

| Capability | Anonymous | Viewer | Operator |
| --- | :---: | :---: | :---: |
| Sign-in page and required assets | Yes | Yes | Yes |
| Dashboard, open run, run detail and replay | No | Yes | Yes |
| WebSocket upgrade for a retained run | No | Yes | Yes |
| Prepare, start and cancel | No | No | Yes |
| Write a reading, access SQL or change a role through the dashboard | No | No | No |

Both roles can read all retained synthetic runs. A run UUID selects data and grants no permissions. The evaluator opens a read-only JDBC connection. The quick start shares one database owner with migrations and cleanup. To separate credentials use Spring Flyway settings, RPM_CLEANUP_DB_USER and RPM_CLEANUP_DB_PASSWORD, and run the evaluator shell with read-only database credentials. Role creation and TLS provisioning are deployment tasks. Default transport is loopback HTTP and WS.

## Session and socket lifecycle

1. **Sign in.** Use Spring Security form login with two local accounts configured outside Git. Store adaptive password hashes, rotate session identifiers at login and throttle repeated failures. Refuse to start with missing credentials. Keep sessions in memory for v1. A restart requires a fresh login before recovering a retained run. [Spring password storage](https://docs.spring.io/spring-security/reference/features/authentication/password-storage.html)
2. **Protect the session.** Use host-only, HttpOnly, SameSite=Strict cookies and Secure on HTTPS. Keep CSRF protection for login, logout and every state-changing API request. Obtain a fresh CSRF token after authentication. Send it in a request header for JSON operations. [OWASP session guidance](https://cheatsheetseries.owasp.org/cheatsheets/Session_Management_Cheat_Sheet.html) · [Spring CSRF protection](https://docs.spring.io/spring-security/reference/servlet/exploits/csrf.html)
3. **Authorize the upgrade.** Check the authenticated HTTP principal, permitted role and run before accepting the socket. Match the exact scheme, hostname and port in the configured Origin allowlist. Reject missing or untrusted origins. Never put tokens in URLs. [Spring WebSocket authentication](https://docs.spring.io/spring-security/reference/servlet/integrations/websocket.html)
4. **Control the open connection.** This is a raw, server-to-client WebSocket. Reject client application messages. Allow protocol control frames. Associate sockets with sessions, invalidate them on logout and check expiry before sending more data. Test that an expired viewer cannot continue receiving a feed or replay. [OWASP WebSocket guidance](https://cheatsheetseries.owasp.org/cheatsheets/WebSocket_Security_Cheat_Sheet.html)
5. **Close cleanly.** Clear visible samples and in-memory caches on logout or session invalidation. Do not persist stream data or credentials in browser storage. Use no-store responses for authenticated data. A reconnect always passes through the same checks.

## Abuse and failure tests

These are starting limits for a small lab. Adjust them only after recording the workload that required a change.

| Risk | Control and expected behavior |
| --- | --- |
| Unbounded work | Cap one open run at 100 patients and 300 ticks, JSON request bodies at 4 KiB, replay pages at 500 rows, sockets at two per session and 20 total. Reject attempts above the caps. |
| Reconnect loops | Limit upgrades per session to 30 per minute and return 429 on excess attempts. Use jittered backoff and separate authenticated sessions for load trials. |
| Slow reader | Enforce the [queue limits](protocol.md#recovery-sequence) and a bounded send timeout. Isolate that connection. Healthy observers must still advance. |
| Malformed data | Validate UUIDs, numeric ranges and lifecycle transitions on the server. Use bound SQL parameters. Render values as text. Reject unknown input fields and never echo raw payloads in error pages. |
| Information exposure | Keep management endpoints on loopback with restricted access. Allow only the required health and metric endpoints. Keep environment and heap dumps inaccessible. [Actuator guidance](https://docs.spring.io/spring-boot/reference/actuator/endpoints.html) |
| Secret leakage | Keep credentials, private keys, local overrides and database volumes outside Git. Log counts, timings, state changes and rejection categories. Exclude session IDs, tokens, full payloads and connection strings. |

Before any network exposure, re-evaluate identity, permissions, TLS termination, storage protection, incident response and data retention. The local demo is the only deployment in scope.

Next · [Reliability experiment](experiment.md)
