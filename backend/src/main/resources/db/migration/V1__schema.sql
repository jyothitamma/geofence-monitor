-- V1: core schema.
-- Design rule: every rule of the brief that can be enforced by the database IS enforced by the
-- database, so that two application instances (or a bug in one of them) cannot break it.

CREATE EXTENSION IF NOT EXISTS postgis;

-- ---------------------------------------------------------------------------------------------
-- Zones: reference data, loaded by V2 from the supplied zones.geojson (normalised).
-- ---------------------------------------------------------------------------------------------
CREATE TABLE zone (
    zone_id        text PRIMARY KEY,
    name           text NOT NULL,
    zone_class     text NOT NULL CHECK (zone_class IN ('RESTRICTED', 'ADVISORY')),
    geom           geometry(MultiPolygon, 4326) NOT NULL,
    source_geojson jsonb NOT NULL              -- geometry exactly as received, for traceability
);
CREATE INDEX zone_geom_gix ON zone USING gist (geom);

-- ---------------------------------------------------------------------------------------------
-- Reports: the track of every asset. One row per accepted report.
-- R1 (exactly-once effect): the primary key on report_id. A second delivery of the same report
-- is an INSERT ... ON CONFLICT DO NOTHING and changes nothing.
-- ---------------------------------------------------------------------------------------------
CREATE TABLE report (
    report_id    varchar(64) PRIMARY KEY,
    asset_id     varchar(32) NOT NULL,
    observed_at  timestamptz NOT NULL,
    lat          double precision NOT NULL CHECK (lat BETWEEN -90 AND 90),
    lon          double precision NOT NULL CHECK (lon BETWEEN -180 AND 180),
    kind         text,
    speed_kn     double precision,
    heading_deg  double precision,
    source       text,
    received_at  timestamptz NOT NULL DEFAULT now()
);
-- Track query: one asset, ordered by event time (report_id breaks ties deterministically).
CREATE INDEX report_asset_time_ix ON report (asset_id, observed_at, report_id);

-- ---------------------------------------------------------------------------------------------
-- Assets: one row per asset holding its CURRENT position (R2).
-- An asset exists from its first accepted report, so every column is NOT NULL.
-- change_xid is the id of the transaction that last changed the row; the live stream uses it
-- to find changes that are committed (see ChangeFeed).
-- ---------------------------------------------------------------------------------------------
CREATE TABLE asset (
    asset_id       varchar(32) PRIMARY KEY,
    report_id      varchar(64) NOT NULL,
    observed_at    timestamptz NOT NULL,
    lat            double precision NOT NULL,
    lon            double precision NOT NULL,
    kind           text,
    speed_kn       double precision,
    heading_deg    double precision,
    source         text,
    geom           geometry(Point, 4326) GENERATED ALWAYS AS (ST_SetSRID(ST_MakePoint(lon, lat), 4326)) STORED,
    first_seen_at  timestamptz NOT NULL DEFAULT now(),
    updated_at     timestamptz NOT NULL DEFAULT now(),
    change_xid     xid8 NOT NULL DEFAULT pg_current_xact_id()
);
CREATE INDEX asset_geom_gix ON asset USING gist (geom);       -- viewport (bbox) query
CREATE INDEX asset_change_ix ON asset (change_xid);           -- live stream

-- ---------------------------------------------------------------------------------------------
-- Alerts.
-- ---------------------------------------------------------------------------------------------
CREATE TABLE alert (
    alert_id             bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    asset_id             varchar(32) NOT NULL REFERENCES asset (asset_id),
    zone_id              text NOT NULL REFERENCES zone (zone_id),
    status               text NOT NULL CHECK (status IN ('OPEN', 'CLAIMED', 'RESOLVED')),
    opened_at            timestamptz NOT NULL DEFAULT now(),
    trigger_report_id    varchar(64) NOT NULL,
    trigger_observed_at  timestamptz NOT NULL,
    claimed_by           text,
    claimed_at           timestamptz,
    resolved_by          text,
    resolved_at          timestamptz,
    resolution_note      text CHECK (char_length(resolution_note) BETWEEN 1 AND 500),
    -- who made the last change; read by the audit trigger below
    last_actor           text NOT NULL DEFAULT 'system',
    version              integer NOT NULL DEFAULT 1,
    change_xid           xid8 NOT NULL DEFAULT pg_current_xact_id(),
    -- The state and the owner columns must agree. R4: a CLAIMED alert has exactly one owner.
    CONSTRAINT alert_state_ck CHECK (
        (status = 'OPEN'     AND claimed_by IS NULL     AND resolved_by IS NULL) OR
        (status = 'CLAIMED'  AND claimed_by IS NOT NULL AND resolved_by IS NULL) OR
        (status = 'RESOLVED' AND resolved_by IS NOT NULL AND resolution_note IS NOT NULL)
    )
);
-- R3 (one active alert): at most one OPEN or CLAIMED alert per asset and zone, enforced by a
-- partial unique index. No application code path can create a second one.
CREATE UNIQUE INDEX alert_one_active_ux ON alert (asset_id, zone_id) WHERE status IN ('OPEN', 'CLAIMED');
CREATE INDEX alert_status_ix ON alert (status, alert_id);
CREATE INDEX alert_asset_ix  ON alert (asset_id, alert_id);
CREATE INDEX alert_zone_ix   ON alert (zone_id, alert_id);
CREATE INDEX alert_change_ix ON alert (change_xid);

-- ---------------------------------------------------------------------------------------------
-- R5 (audit trail): written by a trigger on the alert table, so it is always in the same
-- transaction as the change - both happen or neither - and no code path can skip it.
-- The audit table itself is append-only: UPDATE, DELETE and TRUNCATE are refused.
-- ---------------------------------------------------------------------------------------------
CREATE TABLE alert_audit (
    audit_id     bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    alert_id     bigint NOT NULL REFERENCES alert (alert_id),
    at           timestamptz NOT NULL DEFAULT clock_timestamp(),
    actor        text NOT NULL,
    action       text NOT NULL CHECK (action IN ('OPENED', 'CLAIMED', 'RELEASED', 'RESOLVED')),
    from_status  text,
    to_status    text NOT NULL,
    alert_version integer NOT NULL,
    UNIQUE (alert_id, alert_version)
);

CREATE FUNCTION alert_audit_write() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    v_action text;
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW.status <> 'OPEN' OR NEW.version <> 1 THEN
            RAISE EXCEPTION 'a new alert must be OPEN with version 1';
        END IF;
        v_action := 'OPENED';
        INSERT INTO alert_audit (alert_id, actor, action, from_status, to_status, alert_version)
        VALUES (NEW.alert_id, NEW.last_actor, v_action, NULL, NEW.status, NEW.version);
        RETURN NEW;
    END IF;

    v_action := CASE
        WHEN OLD.status = 'OPEN'    AND NEW.status = 'CLAIMED'  THEN 'CLAIMED'
        WHEN OLD.status = 'CLAIMED' AND NEW.status = 'OPEN'     THEN 'RELEASED'
        WHEN OLD.status = 'CLAIMED' AND NEW.status = 'RESOLVED' THEN 'RESOLVED'
    END;
    IF v_action IS NULL THEN
        RAISE EXCEPTION 'illegal alert transition % -> %', OLD.status, NEW.status;
    END IF;
    IF NEW.version <> OLD.version + 1 THEN
        RAISE EXCEPTION 'alert version must increase by one on a state change';
    END IF;
    INSERT INTO alert_audit (alert_id, actor, action, from_status, to_status, alert_version)
    VALUES (NEW.alert_id, NEW.last_actor, v_action, OLD.status, NEW.status, NEW.version);
    RETURN NEW;
END $$;

CREATE TRIGGER alert_audit_ins AFTER INSERT ON alert
    FOR EACH ROW EXECUTE FUNCTION alert_audit_write();
CREATE TRIGGER alert_audit_upd AFTER UPDATE OF status ON alert
    FOR EACH ROW WHEN (OLD.status IS DISTINCT FROM NEW.status) EXECUTE FUNCTION alert_audit_write();

-- A state change is the only allowed update; anything that changes status must go through
-- the transitions above. Changing other columns without a status change is refused.
CREATE FUNCTION alert_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.status IS NOT DISTINCT FROM NEW.status THEN
        RAISE EXCEPTION 'alert % can only change through a state transition', OLD.alert_id;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER alert_guard_upd BEFORE UPDATE ON alert
    FOR EACH ROW EXECUTE FUNCTION alert_guard();

CREATE FUNCTION audit_append_only() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'alert_audit is append-only';
END $$;
CREATE TRIGGER alert_audit_no_update BEFORE UPDATE OR DELETE ON alert_audit
    FOR EACH ROW EXECUTE FUNCTION audit_append_only();
CREATE TRIGGER alert_audit_no_truncate BEFORE TRUNCATE ON alert_audit
    FOR EACH STATEMENT EXECUTE FUNCTION audit_append_only();
CREATE INDEX alert_audit_alert_ix ON alert_audit (alert_id, audit_id);

-- ---------------------------------------------------------------------------------------------
-- R6 (bad input is isolated): every rejected line is kept so it can be inspected later.
-- ---------------------------------------------------------------------------------------------
CREATE TABLE rejected_line (
    rejection_id  bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    received_at   timestamptz NOT NULL DEFAULT now(),
    request_id    text,
    line_no       integer NOT NULL,
    code          text NOT NULL,
    detail        text,
    raw_line      text NOT NULL,      -- first 4,096 characters of the line
    raw_truncated boolean NOT NULL DEFAULT false
);
CREATE INDEX rejected_line_time_ix ON rejected_line (received_at);

-- ---------------------------------------------------------------------------------------------
-- Running totals for GET /stats. Sharded (16 rows) so that parallel ingest requests do not all
-- queue on one row lock; GET /stats sums the shards. Updated in the same transaction as the
-- reports, so the totals always match the stored data.
-- ---------------------------------------------------------------------------------------------
CREATE TABLE ingest_stats (
    shard                  smallint PRIMARY KEY,
    received               bigint NOT NULL DEFAULT 0,
    accepted               bigint NOT NULL DEFAULT 0,
    duplicates             bigint NOT NULL DEFAULT 0,
    rejected               bigint NOT NULL DEFAULT 0,
    conflicting_duplicates bigint NOT NULL DEFAULT 0   -- same reportId, different content
);
INSERT INTO ingest_stats (shard) SELECT generate_series(0, 15);
