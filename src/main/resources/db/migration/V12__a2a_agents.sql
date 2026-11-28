-- Registre des agents A2A v1.0.1 sous le profil shared-memory.
-- Compatible PostgreSQL et H2, ainsi qu'avec baseline-version="0".
CREATE TABLE IF NOT EXISTS kex_a2a_agents (
    id                VARCHAR(64) PRIMARY KEY,
    name              VARCHAR(255) NOT NULL,
    description       TEXT NOT NULL,
    endpoint          VARCHAR(2048) NOT NULL,
    origin            VARCHAR(32) NOT NULL,
    trust_level       VARCHAR(32) NOT NULL,
    approved          BOOLEAN NOT NULL DEFAULT FALSE,
    enabled           BOOLEAN NOT NULL DEFAULT FALSE,
    allowed_skills    TEXT NOT NULL,
    bearer_token      TEXT NOT NULL,
    protocol_version  VARCHAR(32) NOT NULL,
    agent_card_json   TEXT,
    card_fetched_at   TIMESTAMP WITH TIME ZONE,
    card_fingerprint  VARCHAR(64),
    updated_at        TIMESTAMP WITH TIME ZONE NOT NULL
);
