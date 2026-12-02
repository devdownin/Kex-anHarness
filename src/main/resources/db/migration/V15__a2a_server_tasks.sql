-- Tâches reçues par le serveur A2A, partagées entre répliques sous le profil shared-memory.
-- Compatible PostgreSQL et H2, ainsi qu'avec baseline-version="0".
CREATE TABLE IF NOT EXISTS kex_a2a_server_tasks (
    tenant          VARCHAR(255) NOT NULL,
    id              VARCHAR(64) NOT NULL,
    context_id      VARCHAR(255),
    state           VARCHAR(48) NOT NULL,
    status_message  TEXT,
    artifacts_json  TEXT,
    observed_at     VARCHAR(64),
    remote_agent_id VARCHAR(128),
    created_at      TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at      TIMESTAMP WITH TIME ZONE NOT NULL,
    PRIMARY KEY (tenant, id)
);

CREATE INDEX IF NOT EXISTS kex_a2a_server_tasks_tenant_updated
    ON kex_a2a_server_tasks (tenant, updated_at);
