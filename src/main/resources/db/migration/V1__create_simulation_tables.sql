CREATE TABLE simulation_run (
    run_id UUID PRIMARY KEY,
    state TEXT NOT NULL CHECK (state IN ('PREPARED', 'RUNNING', 'COMPLETED', 'CANCELLED', 'INTERRUPTED')),
    seed INTEGER NOT NULL CHECK (seed >= 0),
    generator_version TEXT NOT NULL CHECK (generator_version <> ''),
    patient_count SMALLINT NOT NULL CHECK (patient_count BETWEEN 1 AND 100),
    planned_ticks INTEGER NOT NULL CHECK (planned_ticks BETWEEN 1 AND 300),
    period_ms INTEGER NOT NULL CHECK (period_ms = 1000),
    last_seq INTEGER NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL,
    started_at TIMESTAMPTZ,
    ended_at TIMESTAMPTZ,
    CHECK (last_seq BETWEEN 0 AND patient_count * planned_ticks),
    CHECK (last_seq % NULLIF(patient_count, 0) = 0),
    CHECK (started_at IS NOT NULL OR last_seq = 0),
    CHECK (CASE state
        WHEN 'PREPARED' THEN started_at IS NULL AND ended_at IS NULL
        WHEN 'RUNNING' THEN started_at IS NOT NULL AND ended_at IS NULL
        WHEN 'CANCELLED' THEN ended_at IS NOT NULL
        ELSE started_at IS NOT NULL AND ended_at IS NOT NULL
    END),
    CHECK ((state = 'COMPLETED') = (last_seq = patient_count * planned_ticks))
);

CREATE UNIQUE INDEX one_open_simulation_run ON simulation_run ((1))
    WHERE state IN ('PREPARED', 'RUNNING');

CREATE TABLE simulated_patient (
    run_id UUID NOT NULL REFERENCES simulation_run ON DELETE CASCADE,
    patient_no SMALLINT NOT NULL CHECK (patient_no BETWEEN 1 AND 100),
    PRIMARY KEY (run_id, patient_no)
);

CREATE TABLE reading (
    run_id UUID NOT NULL,
    seq INTEGER NOT NULL CHECK (seq > 0),
    patient_no SMALLINT NOT NULL,
    tick INTEGER NOT NULL CHECK (tick BETWEEN 1 AND 300),
    generated_at TIMESTAMPTZ NOT NULL,
    heart_rate_bpm SMALLINT NOT NULL CHECK (heart_rate_bpm > 0),
    spo2_pct SMALLINT NOT NULL CHECK (spo2_pct BETWEEN 0 AND 100),
    temperature_c NUMERIC(4, 1) NOT NULL CHECK (temperature_c <> 'NaN'::NUMERIC),
    PRIMARY KEY (run_id, seq),
    FOREIGN KEY (run_id, patient_no) REFERENCES simulated_patient ON DELETE CASCADE,
    UNIQUE (run_id, patient_no, tick)
);
