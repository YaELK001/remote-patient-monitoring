-- V1 defines which timestamps each state requires. A prepared run can be cancelled without starting.
ALTER TABLE simulation_run
    ADD CONSTRAINT simulation_run_start_after_creation
        CHECK (started_at IS NULL OR started_at >= created_at),
    ADD CONSTRAINT simulation_run_end_after_creation
        CHECK (ended_at IS NULL OR ended_at >= created_at),
    ADD CONSTRAINT simulation_run_end_after_start
        CHECK (started_at IS NULL OR ended_at IS NULL OR ended_at >= started_at);
