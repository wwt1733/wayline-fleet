CREATE TABLE vehicle (
    vehicle_id VARCHAR(48) PRIMARY KEY,
    label VARCHAR(80) NOT NULL,
    watermark_ms BIGINT NOT NULL DEFAULT -1,
    fix_ms BIGINT NOT NULL DEFAULT -1,
    latitude DOUBLE PRECISION,
    longitude DOUBLE PRECISION,
    accuracy_m DOUBLE PRECISION,
    CHECK (fix_ms <= watermark_ms)
);
CREATE INDEX vehicle_lat ON vehicle (latitude, longitude);

CREATE TABLE stop_site (
    site_id VARCHAR(48) PRIMARY KEY,
    label VARCHAR(80) NOT NULL,
    latitude DOUBLE PRECISION NOT NULL,
    longitude DOUBLE PRECISION NOT NULL,
    radius_m DOUBLE PRECISION NOT NULL CHECK(radius_m > 0),
    margin_m DOUBLE PRECISION NOT NULL CHECK(margin_m >= 0 AND margin_m < radius_m),
    dwell_s INT NOT NULL,
    exit_s INT NOT NULL,
    min_fixes INT NOT NULL,
    max_gap_s INT NOT NULL,
    accuracy_m DOUBLE PRECISION NOT NULL,
    overstay_s INT NOT NULL
);

CREATE TABLE telemetry (
    vehicle_id VARCHAR(48) NOT NULL REFERENCES vehicle(vehicle_id),
    message_id VARCHAR(64) NOT NULL,
    observed_ms BIGINT NOT NULL,
    received_ms BIGINT NOT NULL,
    latitude DOUBLE PRECISION NOT NULL,
    longitude DOUBLE PRECISION NOT NULL,
    accuracy_m DOUBLE PRECISION NOT NULL,
    disposition VARCHAR(16) NOT NULL,
    PRIMARY KEY(vehicle_id, message_id)
);
CREATE INDEX telemetry_track ON telemetry(vehicle_id, observed_ms DESC, message_id);
CREATE INDEX telemetry_age ON telemetry(received_ms);

CREATE TABLE visit_state (
    vehicle_id VARCHAR(48) NOT NULL REFERENCES vehicle(vehicle_id),
    site_id VARCHAR(48) NOT NULL REFERENCES stop_site(site_id),
    inside BOOLEAN NOT NULL,
    candidate_ms BIGINT NOT NULL,
    hits INT NOT NULL,
    last_ms BIGINT NOT NULL,
    arrival_ms BIGINT NOT NULL,
    warned BOOLEAN NOT NULL,
    PRIMARY KEY(vehicle_id,site_id)
);
CREATE INDEX on_site ON visit_state(site_id,inside);

-- Serialize only transitions, not every position. Clients can safely resume by event_id.
CREATE TABLE stream_head (stream_id INT PRIMARY KEY, last_id BIGINT NOT NULL);
INSERT INTO stream_head VALUES (1,0);
CREATE TABLE fleet_event (
    event_id BIGINT PRIMARY KEY,
    vehicle_id VARCHAR(48) NOT NULL,
    site_id VARCHAR(48) NOT NULL,
    event_kind VARCHAR(24) NOT NULL,
    evidence_ms BIGINT NOT NULL,
    confirmed_ms BIGINT NOT NULL,
    message_id VARCHAR(64) NOT NULL,
    published BOOLEAN NOT NULL DEFAULT FALSE,
    UNIQUE(vehicle_id, site_id, event_kind, message_id)
);
CREATE INDEX fleet_outbox ON fleet_event(published,event_id);
CREATE INDEX fleet_by_vehicle ON fleet_event(vehicle_id,event_id);
