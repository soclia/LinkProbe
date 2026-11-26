CREATE TABLE probe_rate_limit_settings (
    id SMALLINT PRIMARY KEY CHECK (id = 1),
    permits_per_second INTEGER NOT NULL CHECK (permits_per_second BETWEEN 1 AND 100000),
    burst_capacity INTEGER NOT NULL CHECK (burst_capacity BETWEEN 100 AND 100000),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp()
);
