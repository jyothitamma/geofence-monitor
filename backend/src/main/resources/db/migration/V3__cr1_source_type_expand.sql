-- CR-1 step 1 (expand). Safe while v1.0.0 instances are running.
--   * a nullable column with no default: a catalogue change only, no table rewrite, no scan
--   * a CHECK on the allowed values, NOT VALID: enforced for new rows, old rows not scanned
--   * a trigger that derives source_type from source on every insert (and on a change of source).
--     v1.0.0 instances do not know the column; the trigger fills it for their writes too, so every
--     new row is complete from this moment and only rows that existed before need the backfill.
-- Locks: ACCESS EXCLUSIVE on report for milliseconds (ALTER TABLE, CREATE TRIGGER). lock_timeout makes
-- the step give up after 3 s instead of queueing behind a long transaction and blocking writes; it
-- can then simply be run again.
SET LOCAL lock_timeout = '3s';

-- The prefix decides, as written in CR-1: SAT..., GND..., MOB...; anything else or no source: UNKNOWN.
-- Case-sensitive, like the source values in the feed (SAT-1, GND-2, MOB-3).
CREATE FUNCTION source_type_of(src text) RETURNS text
    LANGUAGE sql IMMUTABLE PARALLEL SAFE AS $$
    SELECT CASE
        WHEN src LIKE 'SAT%' THEN 'SATELLITE'
        WHEN src LIKE 'GND%' THEN 'GROUND'
        WHEN src LIKE 'MOB%' THEN 'MOBILE'
        ELSE 'UNKNOWN'
    END
$$;

ALTER TABLE report
    ADD COLUMN source_type text,
    ADD CONSTRAINT report_source_type_ck
        CHECK (source_type IN ('SATELLITE', 'GROUND', 'MOBILE', 'UNKNOWN')) NOT VALID;

CREATE FUNCTION report_set_source_type() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    NEW.source_type := source_type_of(NEW.source);
    RETURN NEW;
END $$;

CREATE TRIGGER report_source_type_trg BEFORE INSERT OR UPDATE OF source ON report
    FOR EACH ROW EXECUTE FUNCTION report_set_source_type();

-- Progress of the backfill job, so it can be stopped and resumed at any time.
CREATE TABLE cr1_backfill_progress (
    id          smallint PRIMARY KEY CHECK (id = 1),
    last_key    varchar(64) NOT NULL DEFAULT '',
    rows_done   bigint NOT NULL DEFAULT 0,
    finished_at timestamptz,
    updated_at  timestamptz NOT NULL DEFAULT now()
);
INSERT INTO cr1_backfill_progress (id) VALUES (1);
