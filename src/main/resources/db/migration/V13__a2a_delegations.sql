-- Délégations A2A durables (Phase P1 — Lot D), isolées par locataire et idempotentes.
-- Compatible PostgreSQL et H2, ainsi qu'avec baseline-version="0".
CREATE TABLE IF NOT EXISTS kex_a2a_delegations (
    id                      VARCHAR(64) PRIMARY KEY,
    owner                   VARCHAR(255) NOT NULL,
    actor                   VARCHAR(255) NOT NULL,
    idempotency_key         VARCHAR(128) NOT NULL,
    agent_id                VARCHAR(64) NOT NULL,
    remote_task_id          VARCHAR(128),
    context_id              VARCHAR(128),
    workspace_request_id    VARCHAR(128),
    durable_task_id         VARCHAR(128),
    state                   VARCHAR(48) NOT NULL,
    input_message           TEXT NOT NULL,
    status_message          TEXT NOT NULL,
    artifacts_json          TEXT,
    evidence_hash           VARCHAR(64),
    delegation_context_json TEXT,
    expires_at              TIMESTAMP WITH TIME ZONE,
    revision                BIGINT NOT NULL DEFAULT 0,
    created_at              TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at              TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE UNIQUE INDEX IF NOT EXISTS kex_a2a_delegations_owner_idem
    ON kex_a2a_delegations (owner, idempotency_key);
