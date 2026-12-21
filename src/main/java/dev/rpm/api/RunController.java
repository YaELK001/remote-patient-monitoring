package dev.rpm.api;

import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;

import dev.rpm.readings.RunRecorder;
import dev.rpm.readings.SimulationRun;
import dev.rpm.simulation.RunPlan;
import dev.rpm.simulation.SimulationEngine;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

@RestController
@RequestMapping("/api/v1/runs")
@Profile("!demo")
public class RunController {
    private final RunRecorder recorder;
    private final SimulationEngine engine;
    private final ObjectMapper json;

    RunController(RunRecorder recorder, SimulationEngine engine, ObjectMapper json) {
        this.recorder = recorder;
        this.engine = engine;
        this.json = json;
    }

    @PostMapping(consumes = "application/json")
    ResponseEntity<SimulationRun> prepare(HttpServletRequest request) throws IOException {
        byte[] body = request.getInputStream().readNBytes(4097);
        if (body.length > 4096) {
            throw new IllegalArgumentException("Body exceeds limit");
        }
        CreateRun input = json.readValue(body, CreateRun.class);
        if (input == null || input.patientCount() == null || input.plannedTicks() == null || input.seed() == null) {
            throw new IllegalArgumentException("Missing run fields");
        }
        SimulationRun run = engine.prepare(new RunPlan(input.patientCount(), input.plannedTicks(), input.seed()));
        return ResponseEntity.created(URI.create("/api/v1/runs/" + run.runId())).body(run);
    }

    @PostMapping("/{runId}/start")
    SimulationRun start(@PathVariable UUID runId) {
        return engine.start(runId);
    }

    @PostMapping("/{runId}/cancel")
    SimulationRun cancel(@PathVariable UUID runId) {
        return engine.cancel(runId);
    }

    @GetMapping("/open")
    SimulationRun open() {
        return recorder.open();
    }

    @GetMapping("/{runId}")
    SimulationRun get(@PathVariable UUID runId) {
        return recorder.get(runId);
    }

    @GetMapping("/{runId}/readings")
    Page page(@PathVariable UUID runId, @RequestParam int after, @RequestParam int through,
            @RequestParam(defaultValue = "100") int limit) {
        var items = recorder.page(runId, after, through, limit).stream()
                .map(item -> new ReadingMessage(runId, item)).toList();
        int next = items.isEmpty() ? after : items.getLast().seq();
        return new Page(items, through, next, next < through);
    }

    @ExceptionHandler({IllegalArgumentException.class, JacksonException.class,
            ServletRequestBindingException.class, MethodArgumentTypeMismatchException.class})
    ResponseEntity<Problem> invalid() {
        return ResponseEntity.badRequest().body(new Problem("INVALID_INPUT", "Check the run parameters and bounds."));
    }

    @ExceptionHandler(NoSuchElementException.class)
    ResponseEntity<Problem> missing() {
        return ResponseEntity.status(404).body(new Problem("NOT_FOUND", "Run unavailable."));
    }

    @ExceptionHandler({IllegalStateException.class, DuplicateKeyException.class})
    ResponseEntity<Problem> conflict() {
        return ResponseEntity.status(409).body(new Problem("CONFLICT", "The run state prevents this action."));
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    ResponseEntity<Problem> unavailable() {
        return ResponseEntity.status(503).body(new Problem("UNAVAILABLE", "Storage temporarily unavailable."));
    }

    record CreateRun(Integer patientCount, Integer plannedTicks, Integer seed) {}
    record Page(List<ReadingMessage> items, int through, int nextAfter, boolean hasMore) {}
    record Problem(String code, String message) {}
}
