package dev.rpm.api;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import dev.rpm.simulation.VitalReading;

public record ReadingMessage(String type, UUID runId, int seq, int patientNo, int tick, Instant generatedAt,
        int heartRateBpm, int spo2Pct, BigDecimal temperatureC) {
    public ReadingMessage(UUID runId, VitalReading reading) {
        this("reading", runId, reading.sequence(), reading.patientNo(), reading.tick(),
                reading.generatedAt().truncatedTo(java.time.temporal.ChronoUnit.MILLIS),
                reading.heartRateBpm(), reading.oxygenSaturationPct(), reading.temperatureC());
    }
}
