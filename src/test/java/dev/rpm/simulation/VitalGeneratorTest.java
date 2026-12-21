package dev.rpm.simulation;

import java.time.Instant;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class VitalGeneratorTest {
    private final VitalGenerator generator = new VitalGenerator();
    private final Instant firstTick = Instant.parse("2026-01-15T12:00:00Z");

    @Test
    void generatesTwoOrderedReadingsPerTick() {
        RunPlan plan = new RunPlan(2, 3, 42);
        assertThat(generator.generateTick(plan, 1, firstTick))
                .extracting(VitalReading::sequence).containsExactly(1, 2);
        assertThat(generator.generateTick(plan, 2, firstTick.plusSeconds(1)))
                .extracting(VitalReading::sequence).containsExactly(3, 4);
        assertThat(generator.generateTick(plan, 3, firstTick.plusSeconds(2)))
                .extracting(VitalReading::sequence).containsExactly(5, 6);
    }

    @Test
    void aSampleCanBeRegeneratedIndependentlyOfTimeAndCallOrder() {
        RunPlan plan = new RunPlan(2, 3, 42);
        var first = generator.generateTick(plan, 2, firstTick.plusSeconds(1));
        generator.generateTick(plan, 3, firstTick.plusSeconds(2));
        var retry = generator.generateTick(plan, 2, firstTick.plusSeconds(10));
        assertThat(first.get(0).matchesSample(retry.get(0))).isTrue();
        assertThat(first.get(1).matchesSample(retry.get(1))).isTrue();
    }

    @Test
    void rejectsInputsOutsideTheRunLimits() {
        assertThatThrownBy(() -> new RunPlan(0, 3, 42)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RunPlan(2, 301, 42)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RunPlan(2, 3, -1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> generator.generateTick(new RunPlan(2, 3, 42), 4, firstTick))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
