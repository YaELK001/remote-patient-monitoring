package dev.rpm.simulation;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

public class VitalGenerator {
    public static final String VERSION = "v1";

    public List<VitalReading> generateTick(RunPlan plan, int tick, Instant generatedAt) {
        if (tick < 1 || tick > plan.plannedTicks()) {
            throw new IllegalArgumentException("Tick is outside the run plan");
        }

        List<VitalReading> readings = new ArrayList<>(plan.patientCount());
        for (int patientNo = 1; patientNo <= plan.patientCount(); patientNo++) {
            // Separate seed, tick and patient so a sample can be regenerated independently.
            long sampleSeed = ((long) plan.seed() << 16) | ((long) tick << 7) | patientNo;
            Random random = new Random(sampleSeed);
            int sequence = (tick - 1) * plan.patientCount() + patientNo;
            readings.add(new VitalReading(
                    sequence, patientNo, tick, generatedAt,
                    65 + random.nextInt(21),
                    95 + random.nextInt(6),
                    BigDecimal.valueOf(362 + random.nextInt(13), 1)));
        }
        return List.copyOf(readings);
    }
}
