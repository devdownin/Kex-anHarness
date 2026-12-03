-- Checkpoints des investigations (Évolution 3, Phase 1), partagés entre répliques sous le profil
-- shared-memory. Compatible PostgreSQL et H2, ainsi qu'avec baseline-version="0".
-- open_dedup_hash vaut l'empreinte SHA-256 de dedup_key tant que l'investigation n'est pas
-- terminale, NULL ensuite : l'index unique garantit une seule investigation ouverte par alerte
-- (ADR-08) même entre deux répliques, sans index partiel, que H2 ne connaît pas.
CREATE TABLE IF NOT EXISTS kex_investigations (
    id             VARCHAR(96) PRIMARY KEY,
    tenant         VARCHAR(255) NOT NULL,
    dedup_key      TEXT NOT NULL,
    open_dedup_hash VARCHAR(64),
    state          VARCHAR(48) NOT NULL,
    version        BIGINT NOT NULL,
    document       TEXT NOT NULL,
    created_at     TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at     TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE UNIQUE INDEX IF NOT EXISTS kex_investigations_open_dedup
    ON kex_investigations (open_dedup_hash);

CREATE INDEX IF NOT EXISTS kex_investigations_tenant_created
    ON kex_investigations (tenant, created_at);
