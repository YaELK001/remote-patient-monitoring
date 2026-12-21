package dev.rpm.readings;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import dev.rpm.simulation.RunPlan;
import dev.rpm.simulation.VitalGenerator;
import dev.rpm.simulation.VitalReading;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RunRecorderIT {
    private static final String SCHEMA = "rpm_it_" + UUID.randomUUID().toString().replace("-", "");
    private static final RunPlan PLAN = new RunPlan(2, 3, 42);
    private static final Instant START = Instant.parse("2026-01-15T12:00:00Z");

    private static PostgreSQLContainer container;
    private static String jdbcUrl;
    private static String username;
    private static String password;

    @Autowired
    private RunRecorder recorder;

    @Autowired
    private JdbcClient sql;

    @Autowired
    private Retention retention;

    @Value("${local.server.port}")
    private int port;

    private final VitalGenerator generator = new VitalGenerator();

    @DynamicPropertySource
    static void databaseSettings(DynamicPropertyRegistry registry) {
        registry.add("RPM_CLEANUP_DB_USER", () -> "");
        registry.add("RPM_CLEANUP_DB_PASSWORD", () -> "");
        registry.add("spring.flyway.url", () -> jdbcUrl);
        registry.add("spring.flyway.user", () -> username);
        registry.add("spring.flyway.password", () -> password);
        registry.add("RPM_OPERATOR_PASSWORD", () -> "test-operator");
        registry.add("RPM_VIEWER_PASSWORD", () -> "test-viewer");
        jdbcUrl = System.getenv("RPM_TEST_DB_URL");
        if (jdbcUrl == null || jdbcUrl.isBlank()) {
            container = new PostgreSQLContainer("postgres:18.7");
            container.start();
            jdbcUrl = container.getJdbcUrl();
            username = container.getUsername();
            password = container.getPassword();
        } else {
            username = System.getenv().getOrDefault("RPM_TEST_DB_USER", "rpm");
            password = System.getenv().getOrDefault("RPM_TEST_DB_PASSWORD", "");
        }

        registry.add("spring.datasource.url", () -> jdbcUrl);
        registry.add("spring.datasource.username", () -> username);
        registry.add("spring.datasource.password", () -> password);
        registry.add("spring.datasource.hikari.schema", () -> SCHEMA);
        registry.add("spring.flyway.default-schema", () -> SCHEMA);
    }

    @AfterEach
    void closeAnyOpenRun() {
        sql.sql("UPDATE simulation_run SET state = 'CANCELLED', ended_at = created_at WHERE state = 'PREPARED'").update();
        recorder.interruptAbandonedRuns();
    }

    @AfterAll
    static void closeDatabase() throws SQLException {
        if (container != null) {
            container.stop();
        } else if (jdbcUrl != null) {
            try (var connection = DriverManager.getConnection(jdbcUrl, username, password);
                    var statement = connection.createStatement()) {
                statement.execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
            }
        }
    }

    @Test
    void commitsSixOrderedRowsAndReproducesSignalsInAnotherRun() {
        UUID first = completeRun();
        UUID second = completeRun();
        List<VitalReading> rows = recorder.readings(first);

        assertThat(rows).extracting(VitalReading::sequence).containsExactly(1, 2, 3, 4, 5, 6);
        assertThat(rows.stream().filter(row -> row.patientNo() == 2))
                .extracting(VitalReading::sequence).containsExactly(2, 4, 6);
        assertThat(recorder.readings(second)).containsExactlyElementsOf(rows);
        assertThat(state(first)).isEqualTo("COMPLETED");
        assertThat(cursor(first)).isEqualTo(6);
    }

    @Test
    void aConstraintViolationRollsBackTheWholeTick() {
        UUID run = recorder.start(PLAN, START);
        recorder.recordTick(run, 1, tick(1));
        List<VitalReading> next = tick(2);
        VitalReading second = next.get(1);
        VitalReading invalid = new VitalReading(second.sequence(), second.patientNo(), second.tick(),
                second.generatedAt(), second.heartRateBpm(), 101, second.temperatureC());

        assertThatThrownBy(() -> recorder.recordTick(run, 2, List.of(next.getFirst(), invalid)))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThat(recorder.readings(run)).containsExactlyElementsOf(tick(1));
        assertThat(cursor(run)).isEqualTo(2);
        recorder.interrupt(run);
        assertThat(state(run)).isEqualTo("INTERRUPTED");
    }

    @Test
    void retryingTheFinalTickKeepsOriginalRowsAndTimestamps() {
        UUID run = completeRun();
        List<VitalReading> retry = generator.generateTick(PLAN, 3, START.plusSeconds(10));
        assertThat(recorder.recordTick(run, 3, retry)).isFalse();
        assertThat(recorder.readings(run).subList(4, 6)).containsExactlyElementsOf(tick(3));
        assertThat(state(run)).isEqualTo("COMPLETED");

        VitalReading first = retry.getFirst();
        VitalReading conflicting = new VitalReading(first.sequence(), first.patientNo(), first.tick(),
                first.generatedAt(), first.heartRateBpm() + 1, first.oxygenSaturationPct(), first.temperatureC());
        assertThatThrownBy(() -> recorder.recordTick(run, 3, List.of(conflicting, retry.getLast())))
                .isInstanceOf(IllegalStateException.class);
        assertThat(cursor(run)).isEqualTo(6);
    }

    @Test
    void rejectsASecondOpenRunAndASkippedTick() {
        UUID run = recorder.start(PLAN, START);
        assertThatThrownBy(() -> recorder.start(PLAN, START)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> recorder.recordTick(run, 2, tick(2))).isInstanceOf(IllegalStateException.class);
        assertThat(recorder.readings(run)).isEmpty();
        assertThat(cursor(run)).isZero();
    }

    @Test
    void rejectsEndBetweenCreationAndStart() {
        UUID run = recorder.start(PLAN, START);
        assertDateViolation(run, """
                UPDATE simulation_run SET state = 'INTERRUPTED',
                    started_at = created_at + INTERVAL '2 seconds',
                    ended_at = created_at + INTERVAL '1 second'
                WHERE run_id = ?
                """, "simulation_run_end_after_start");
    }

    @Test
    void rejectsRunningBeforeCreation() {
        UUID run = recorder.start(PLAN, START);
        assertDateViolation(run, """
                UPDATE simulation_run SET started_at = created_at - INTERVAL '1 second'
                WHERE run_id = ?
                """, "simulation_run_start_after_creation");
    }

    @Test
    void rejectsCancellationBeforeCreationWithoutAStart() {
        assertDateViolation(UUID.randomUUID(), """
                INSERT INTO simulation_run
                    (run_id, state, seed, generator_version, patient_count, planned_ticks,
                     period_ms, created_at, ended_at)
                VALUES (?, 'CANCELLED', 42, 'v1', 2, 3, 1000, now(), now() - INTERVAL '1 second')
                """, "simulation_run_end_after_creation");
    }

    @Test
    void acceptsOrderedDatesFromPreparationThroughInterruption() {
        UUID run = prepareRun();
        assertThat(state(run)).isEqualTo("PREPARED");
        sql.sql("""
                UPDATE simulation_run SET state = 'RUNNING', started_at = created_at + INTERVAL '1 second'
                WHERE run_id = ?
                """).param(run).update();
        assertThat(state(run)).isEqualTo("RUNNING");
        sql.sql("""
                UPDATE simulation_run SET state = 'INTERRUPTED', ended_at = started_at + INTERVAL '1 second'
                WHERE run_id = ?
                """).param(run).update();
        assertThat(state(run)).isEqualTo("INTERRUPTED");
    }

    @Test
    void acceptsEqualCreationStartAndEndTimes() {
        UUID run = recorder.start(PLAN, START);
        sql.sql("UPDATE simulation_run SET state = 'INTERRUPTED', ended_at = created_at WHERE run_id = ?")
                .param(run).update();
        assertThat(state(run)).isEqualTo("INTERRUPTED");
    }

    @Test
    void acceptsCancellationOfAPreparedRunWithoutAStart() {
        UUID run = prepareRun();
        sql.sql("UPDATE simulation_run SET state = 'CANCELLED', ended_at = created_at WHERE run_id = ?")
                .param(run).update();
        assertThat(state(run)).isEqualTo("CANCELLED");
        assertThat(sql.sql("SELECT started_at IS NULL FROM simulation_run WHERE run_id = ?")
                .param(run).query(Boolean.class).single()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"seed = 43", "generator_version = 'v2'", "patient_count = 3",
            "planned_ticks = 4", "period_ms = 2000"})
    void rejectsChangesToEachPreparedPlanField(String assignment) {
        UUID run = prepareRun();
        try {
            assertPlanViolation(run, assignment);
        } finally {
            sql.sql("DELETE FROM simulation_run WHERE run_id = ?").param(run).update();
        }
    }

    @Test
    void rejectsAnEntireStartThatAlsoChangesTheSeed() {
        UUID run = prepareRun();
        try {
            assertPlanViolation(run, "state = 'RUNNING', started_at = created_at, seed = 43");
            assertThat(state(run)).isEqualTo("PREPARED");
            assertThat(sql.sql("SELECT seed FROM simulation_run WHERE run_id = ?")
                    .param(run).query(Integer.class).single()).isEqualTo(PLAN.seed());
        } finally {
            sql.sql("DELETE FROM simulation_run WHERE run_id = ?").param(run).update();
        }
    }

    @Test
    void allowsAssigningUnchangedPlanValues() {
        UUID run = recorder.start(PLAN, START);
        assertThat(sql.sql("""
                UPDATE simulation_run SET seed = seed, generator_version = generator_version,
                    patient_count = patient_count, planned_ticks = planned_ticks, period_ms = period_ms
                WHERE run_id = ?
                """).param(run).update()).isOne();
    }

    @Test
    void protectsThePlanDuringAndAfterRecording() {
        UUID run = recorder.start(PLAN, START);
        assertPlanViolation(run, "seed = 43");
        recorder.interrupt(run);
        assertThat(state(run)).isEqualTo("INTERRUPTED");
        assertPlanViolation(run, "seed = 43");
    }

    private void assertPlanViolation(UUID run, String assignment) {
        String update = "UPDATE simulation_run SET " + assignment + " WHERE run_id = ?";
        assertThatThrownBy(() -> sql.sql(update).param(run).update())
                .isInstanceOf(DataIntegrityViolationException.class)
                .rootCause().isInstanceOfSatisfying(SQLException.class, error -> {
                    assertThat(error.getSQLState()).isEqualTo("23514");
                    assertThat(error.getMessage()).contains("simulation_run_plan_immutable");
                });
    }

    private UUID prepareRun() {
        UUID run = UUID.randomUUID();
        sql.sql("""
                INSERT INTO simulation_run
                    (run_id, state, seed, generator_version, patient_count, planned_ticks, period_ms, created_at)
                VALUES (?, 'PREPARED', ?, ?, ?, ?, ?, ?)
                """).params(run, PLAN.seed(), VitalGenerator.VERSION, PLAN.patientCount(), PLAN.plannedTicks(),
                        RunPlan.PERIOD_MS, START.atOffset(java.time.ZoneOffset.UTC)).update();
        return run;
    }

    private void assertDateViolation(UUID run, String update, String constraint) {
        assertThatThrownBy(() -> sql.sql(update).param(run).update())
                .isInstanceOf(DataIntegrityViolationException.class)
                .rootCause().isInstanceOfSatisfying(SQLException.class, error -> {
                    assertThat(error.getSQLState()).isEqualTo("23514");
                    assertThat(error.getMessage()).contains(constraint);
                });
    }

    @Test
    void retryingAnEarlierTickLeavesTheRunningCursorAndTimestampsIntact() {
        UUID run = recorder.start(PLAN, START);
        recorder.recordTick(run, 1, tick(1));
        recorder.recordTick(run, 2, tick(2));
        var before = recorder.readings(run);
        assertThat(recorder.recordTick(run, 1, generator.generateTick(PLAN, 1, START.plusSeconds(5)))).isFalse();
        assertThat(recorder.readings(run)).containsExactlyElementsOf(before);
        assertThat(cursor(run)).isEqualTo(4);
        assertThat(state(run)).isEqualTo("RUNNING");
        assertThat(recorder.recordTick(run, 3, tick(3))).isTrue();
        assertThat(state(run)).isEqualTo("COMPLETED");
    }

    @Test
    void rejectsIncompleteOrDuplicateRostersWithoutAdvancing() {
        UUID run = recorder.start(PLAN, START);
        var first = tick(1).getFirst();
        assertThatThrownBy(() -> recorder.recordTick(run, 1, List.of(first)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> recorder.recordTick(run, 1, List.of(first, first)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(cursor(run)).isZero();
        assertThat(recorder.readings(run)).isEmpty();
    }

    @Test
    void preparingAndCancellingBeforeStartPreservesTheRosterAndNullStartTime() {
        var prepared = recorder.prepare(PLAN);
        assertThat(prepared.state()).isEqualTo("PREPARED");
        assertThat(prepared.startedAt()).isNull();
        assertThat(recorder.open()).isEqualTo(prepared);
        assertThat(sql.sql("SELECT patient_no FROM simulated_patient WHERE run_id = ? ORDER BY patient_no")
                .param(prepared.runId()).query(Integer.class).list()).containsExactly(1, 2);
        recorder.interruptAbandonedRuns();
        assertThat(recorder.open()).isEqualTo(prepared);
        var cancelled = recorder.cancel(prepared.runId());
        assertThat(cancelled.state()).isEqualTo("CANCELLED");
        assertThat(cancelled.startedAt()).isNull();
        assertThatThrownBy(() -> recorder.begin(prepared.runId())).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void cancellationStopsNewCommitsAndRestartPreservesEarlierReadings() {
        var first = recorder.prepare(PLAN).runId();
        recorder.begin(first);
        recorder.recordTick(first, 1, tick(1));
        recorder.cancel(first);
        assertThatThrownBy(() -> recorder.recordTick(first, 2, tick(2))).isInstanceOf(IllegalStateException.class);
        var second = recorder.start(PLAN, START);
        recorder.recordTick(second, 1, tick(1));
        recorder.interruptAbandonedRuns();
        assertThat(state(first)).isEqualTo("CANCELLED");
        assertThat(state(second)).isEqualTo("INTERRUPTED");
        assertThat(recorder.readings(first)).containsExactlyElementsOf(tick(1));
        assertThat(recorder.readings(second)).containsExactlyElementsOf(tick(1));
    }

    @Test
    void aPageKeepsItsOriginalBoundAsOtherTicksCommit() {
        var id = recorder.start(PLAN, START);
        recorder.recordTick(id, 1, tick(1));
        assertThat(recorder.page(id, 0, 2, 1)).containsExactly(tick(1).getFirst());
        recorder.recordTick(id, 2, tick(2));
        assertThat(recorder.page(id, 1, 2, 100)).containsExactly(tick(1).getLast());
        assertThat(recorder.page(id, 2, 2, 100)).isEmpty();
    }

    @Test
    void expiryCascadesOnlyForOldTerminalRuns() throws Exception {
        var expired = completeRun();
        var recent = completeRun();
        var open = recorder.prepare(PLAN).runId();
        sql.sql("""
                UPDATE simulation_run SET created_at = now() - INTERVAL '9 days',
                    started_at = now() - INTERVAL '9 days', ended_at = now() - INTERVAL '8 days'
                WHERE run_id = ?
                """).param(expired).update();
        sql.sql("UPDATE simulation_run SET created_at = now() - INTERVAL '9 days' WHERE run_id = ?")
                .param(open).update();
        retention.removeExpiredRuns();
        assertThat(recorder.readings(expired)).isEmpty();
        assertThat(sql.sql("SELECT count(*) FROM simulated_patient WHERE run_id = ?")
                .param(expired).query(Integer.class).single()).isZero();
        assertThat(recorder.readings(recent)).hasSize(6);
        assertThat(state(open)).isEqualTo("PREPARED");
        try (var viewer = new BrowserSession(port)) {
            viewer.login("viewer");
            assertThat(viewer.get("/api/v1/runs/" + expired).statusCode()).isEqualTo(404);
        }
    }

    @Test
    void rejectsAnonymousRequestsInvalidCsrfAndViewerMutations() throws Exception {
        try (var viewer = new BrowserSession(port); var operator = new BrowserSession(port)) {
            assertThat(viewer.get("/api/v1/runs/open").statusCode()).isEqualTo(401);
            viewer.login("viewer");
            operator.login("operator");
            assertThat(viewer.post("/api/v1/runs", BrowserSession.PLAN).statusCode()).isEqualTo(403);
            assertThat(operator.postWithoutToken("/api/v1/runs", BrowserSession.PLAN).statusCode()).isEqualTo(403);
            assertThat(viewer.get("/actuator/metrics").statusCode()).isEqualTo(403);
            for (String invalid : List.of("{}", "{\"patientCount\":0,\"plannedTicks\":1,\"seed\":0}",
                    "{\"patientCount\":1,\"plannedTicks\":1,\"seed\":0,\"extra\":2}",
                    "{\"patientCount\":1,\"plannedTicks\":1,\"seed\":1.5}", " ".repeat(4096) + BrowserSession.PLAN)) {
                assertThat(operator.post("/api/v1/runs", invalid).statusCode()).isEqualTo(400);
            }
        }
    }

    @Test
    void racingRequestsCanOnlyPrepareAndStartOnce() throws Exception {
        try (var operator = new BrowserSession(port)) {
            operator.login("operator");
            operator.race("/api/v1/runs", BrowserSession.PLAN, 201);
            var open = operator.get("/api/v1/runs/open");
            assertThat(open.statusCode()).isEqualTo(200);
            String id = BrowserSession.json(open).get("runId").asString();
            operator.race("/api/v1/runs/" + id + "/start", "", 200);
            assertThat(operator.post("/api/v1/runs/" + id + "/cancel", "").statusCode()).isEqualTo(200);
            assertThat(state(UUID.fromString(id))).isEqualTo("CANCELLED");
        }
    }

    @Test
    void verifiesTheHttpAndWebSocketContractWithRealSessions() throws Exception {
        try (var operator = new BrowserSession(port); var viewer = new BrowserSession(port)) {
            operator.login("operator");
            viewer.login("viewer");
            var created = operator.post("/api/v1/runs", BrowserSession.PLAN);
            assertThat(created.statusCode()).isEqualTo(201);
            String path = created.headers().firstValue("location").orElseThrow();
            String id = BrowserSession.json(created).get("runId").asString();
            assertThat(path).isEqualTo("/api/v1/runs/" + id);
            assertThat(viewer.post(path + "/start", "").statusCode()).isEqualTo(403);
            assertThat(viewer.post(path + "/cancel", "").statusCode()).isEqualTo(403);
            viewer.rejectForeignOrigin(id);
            var socket = viewer.connect(id);
            assertThat(viewer.next("ready").get("state").asString()).isEqualTo("PREPARED");
            assertThat(operator.post(path + "/start", "").statusCode()).isEqualTo(200);
            var live = viewer.readUntilComplete();
            assertThat(live).hasSize(6);
            String history = path + "/readings";
            for (String range : List.of("", "?after=0", "?after=2&through=1", "?after=0&through=7",
                    "?after=0&through=6&limit=501", "?after=-1&through=3")) {
                assertThat(viewer.get(history + range).statusCode()).isEqualTo(400);
            }
            var first = BrowserSession.json(viewer.get(history + "?after=0&through=6&limit=2"));
            assertThat(first.get("nextAfter").asInt()).isEqualTo(2);
            assertThat(first.get("through").asInt()).isEqualTo(6);
            assertThat(first.get("hasMore").asBoolean()).isTrue();
            var all = BrowserSession.json(viewer.get(history + "?after=0&through=6"));
            assertThat(all.get("items").size()).isEqualTo(6);
            for (int i = 0; i < 6; i++) {
                assertThat(live.get(i).get("seq").asInt()).isEqualTo(i + 1);
                assertThat(live.get(i)).isEqualTo(all.get("items").get(i));
            }
            viewer.logout();
            viewer.awaitClose(socket);
            assertThat(viewer.get(path).statusCode()).isEqualTo(401);
        }
    }

    private UUID completeRun() {
        UUID run = recorder.start(PLAN, START);
        for (int tick = 1; tick <= PLAN.plannedTicks(); tick++) {
            assertThat(recorder.recordTick(run, tick, tick(tick))).isTrue();
        }
        return run;
    }

    private List<VitalReading> tick(int tick) {
        return generator.generateTick(PLAN, tick, START.plusSeconds(tick - 1));
    }

    private String state(UUID run) {
        return sql.sql("SELECT state FROM simulation_run WHERE run_id = ?").param(run).query(String.class).single();
    }

    private int cursor(UUID run) {
        return sql.sql("SELECT last_seq FROM simulation_run WHERE run_id = ?").param(run).query(Integer.class).single();
    }
}
