CREATE TABLE probe_task (
    id UUID PRIMARY KEY,
    timeout_ms INTEGER NOT NULL CHECK (timeout_ms BETWEEN 100 AND 5000),
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp()
);

CREATE TABLE probe_target (
    id BIGSERIAL PRIMARY KEY,
    task_id UUID NOT NULL REFERENCES probe_task(id) ON DELETE CASCADE,
    position INTEGER NOT NULL CHECK (position >= 0),
    host VARCHAR(253) NOT NULL,
    port INTEGER NOT NULL CHECK (port BETWEEN 1 AND 65535),
    status VARCHAR(16) NOT NULL DEFAULT 'QUEUED'
        CHECK (status IN ('QUEUED', 'RUNNING', 'SUCCEEDED', 'FAILED')),
    outcome VARCHAR(32),
    resolved_ip VARCHAR(64),
    duration_ms BIGINT,
    error_message VARCHAR(256),
    attempts INTEGER NOT NULL DEFAULT 0,
    owner UUID,
    lease_until TIMESTAMPTZ,
    started_at TIMESTAMPTZ,
    completed_at TIMESTAMPTZ,
    UNIQUE (task_id, position)
);

CREATE INDEX idx_probe_target_pending ON probe_target(id) WHERE status = 'QUEUED';
CREATE INDEX idx_probe_target_lease ON probe_target(lease_until) WHERE status = 'RUNNING';
