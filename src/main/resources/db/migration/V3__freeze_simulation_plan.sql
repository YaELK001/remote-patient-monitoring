-- Once a run exists, its inputs must still describe the experiment that produced its readings.
CREATE FUNCTION enforce_simulation_plan_immutability() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.seed IS DISTINCT FROM OLD.seed
        OR NEW.generator_version IS DISTINCT FROM OLD.generator_version
        OR NEW.patient_count IS DISTINCT FROM OLD.patient_count
        OR NEW.planned_ticks IS DISTINCT FROM OLD.planned_ticks
        OR NEW.period_ms IS DISTINCT FROM OLD.period_ms THEN
        RAISE EXCEPTION 'simulation_run_plan_immutable: create a new run to change the simulation plan'
            USING ERRCODE = '23514', CONSTRAINT = 'simulation_run_plan_immutable';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER simulation_run_plan_immutable
    BEFORE UPDATE ON simulation_run
    FOR EACH ROW EXECUTE FUNCTION enforce_simulation_plan_immutability();
