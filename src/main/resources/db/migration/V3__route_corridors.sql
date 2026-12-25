CREATE TABLE vehicle_route (
    vehicle_id VARCHAR(48) PRIMARY KEY REFERENCES vehicle(vehicle_id),
    revision BIGINT NOT NULL CHECK (revision > 0),
    width_m INT NOT NULL,
    points TEXT NOT NULL,
    on_route BOOLEAN NOT NULL,
    candidate_ms BIGINT NOT NULL,
    hits INT NOT NULL,
    last_ms BIGINT NOT NULL
);
