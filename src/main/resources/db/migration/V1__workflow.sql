CREATE TABLE workflow_definition (
    id uuid PRIMARY KEY,
    name text NOT NULL,
    graph jsonb NOT NULL
);

CREATE TABLE workflow_run (
    id uuid PRIMARY KEY,
    definition_id uuid NOT NULL REFERENCES workflow_definition,
    state text NOT NULL CHECK (state IN ('RUNNING','SUCCEEDED','FAILED')),
    created_at timestamptz NOT NULL DEFAULT now(),
    finished_at timestamptz
);

CREATE TABLE worker (
    id uuid PRIMARY KEY,
    last_heartbeat timestamptz NOT NULL DEFAULT now(),
    capacity integer NOT NULL CHECK (capacity > 0)
);

CREATE TABLE step_run (
    id uuid PRIMARY KEY,
    run_id uuid NOT NULL REFERENCES workflow_run,
    step_key text NOT NULL,
    state text NOT NULL CHECK (state IN ('BLOCKED','READY','RUNNING','SUCCEEDED','DEAD','SKIPPED')),
    attempt_count integer NOT NULL DEFAULT 0,
    max_attempts integer NOT NULL DEFAULT 3 CHECK (max_attempts > 0),
    available_at timestamptz NOT NULL DEFAULT now(),
    worker_id uuid REFERENCES worker,
    lease_token uuid,
    lease_expires_at timestamptz,
    UNIQUE (run_id, step_key),
    UNIQUE (run_id, id),
    CHECK (attempt_count BETWEEN 0 AND max_attempts),
    CHECK (num_nonnulls(worker_id, lease_token, lease_expires_at) =
        CASE WHEN state = 'RUNNING' THEN 3 ELSE 0 END)
);

CREATE TABLE step_dependency (
    run_id uuid NOT NULL,
    child_id uuid NOT NULL,
    parent_id uuid NOT NULL,
    PRIMARY KEY (child_id, parent_id),
    FOREIGN KEY (run_id, child_id) REFERENCES step_run(run_id, id),
    FOREIGN KEY (run_id, parent_id) REFERENCES step_run(run_id, id),
    CHECK (child_id <> parent_id)
);

CREATE TABLE step_attempt (
    step_id uuid REFERENCES step_run,
    attempt_number integer CHECK (attempt_number > 0),
    worker_id uuid NOT NULL REFERENCES worker,
    started_at timestamptz NOT NULL DEFAULT now(),
    ended_at timestamptz,
    outcome text CHECK (outcome IN ('SUCCEEDED','FAILED','EXPIRED')),
    error text,
    PRIMARY KEY (step_id, attempt_number),
    CHECK ((ended_at IS NULL) = (outcome IS NULL))
);

CREATE TABLE step_result (
    step_id uuid PRIMARY KEY REFERENCES step_run,
    result jsonb NOT NULL
);

CREATE INDEX ready_queue ON step_run (available_at, id) WHERE state = 'READY';
CREATE INDEX expired_leases ON step_run (lease_expires_at) WHERE state = 'RUNNING';
CREATE INDEX children_by_parent ON step_dependency (parent_id);
CREATE UNIQUE INDEX one_success ON step_attempt (step_id) WHERE outcome = 'SUCCEEDED';
CREATE UNIQUE INDEX one_active_attempt ON step_attempt (step_id) WHERE ended_at IS NULL;
