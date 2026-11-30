CREATE TABLE kex_workspace_mission (
    id VARCHAR(36) PRIMARY KEY,
    tenant VARCHAR(160) NOT NULL,
    updated_at TIMESTAMP NOT NULL,
    payload TEXT NOT NULL
);
CREATE INDEX idx_kex_workspace_mission_tenant ON kex_workspace_mission (tenant, updated_at);
