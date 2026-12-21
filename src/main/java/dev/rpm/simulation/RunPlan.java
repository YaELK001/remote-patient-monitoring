package dev.rpm.simulation;

public record RunPlan(int patientCount, int plannedTicks, int seed) {
    public static final int PERIOD_MS = 1_000;

    public RunPlan {
        if (patientCount < 1 || patientCount > 100) {
            throw new IllegalArgumentException("Patient count must be between 1 and 100");
        }
        if (plannedTicks < 1 || plannedTicks > 300) {
            throw new IllegalArgumentException("Planned ticks must be between 1 and 300");
        }
        if (seed < 0) {
            throw new IllegalArgumentException("Seed must be nonnegative");
        }
    }

    public int expectedReadings() {
        return patientCount * plannedTicks;
    }
}
