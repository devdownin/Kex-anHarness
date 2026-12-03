-- Mémoire épisodique des investigations (Évolution 3, Phase 2) sous le profil shared-memory.
-- Un incident par investigation close (CLOSED = vérifiée ou confirmée par un humain), déjà masqué.
-- La clé primaire rend la capture idempotente ; closed_at sert la rétention.
CREATE TABLE IF NOT EXISTS kex_incident_memory (
    incident_id      VARCHAR(96) PRIMARY KEY,
    tenant           VARCHAR(255) NOT NULL,
    investigation_id VARCHAR(96) NOT NULL,
    closed_at        TIMESTAMP WITH TIME ZONE NOT NULL,
    document         TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS kex_incident_memory_tenant_closed
    ON kex_incident_memory (tenant, closed_at);
