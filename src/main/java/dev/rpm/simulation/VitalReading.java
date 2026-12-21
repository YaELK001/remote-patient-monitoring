package dev.rpm.simulation;

import java.math.BigDecimal;
import java.time.Instant;

public record VitalReading(
        int sequence,
        int patientNo,
        int tick,
        Instant generatedAt,
        int heartRateBpm,
        int oxygenSaturationPct,
        BigDecimal temperatureC) {

    public boolean matchesSample(VitalReading other) {
        return sequence == other.sequence
                && patientNo == other.patientNo
                && tick == other.tick
                && heartRateBpm == other.heartRateBpm
                && oxygenSaturationPct == other.oxygenSaturationPct
                && temperatureC.compareTo(other.temperatureC) == 0;
    }
}
