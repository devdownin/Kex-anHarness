-- Propositions de configuration de la supervision ARGOS (A2.3) et leur machine à états. Une par
-- couple (composant, commit) ; la révision sert de verrou optimiste entre répliques, le document
-- porte l'historique des transitions avec leurs acteurs.
CREATE TABLE IF NOT EXISTS kex_argos_proposal (
  id VARCHAR(36) PRIMARY KEY,
  component_id VARCHAR(255) NOT NULL,
  commit_ref VARCHAR(255) NOT NULL,
  state VARCHAR(16) NOT NULL,
  revision BIGINT NOT NULL,
  proposed_at TIMESTAMP NOT NULL,
  document TEXT NOT NULL,
  UNIQUE (component_id, commit_ref)
);

CREATE INDEX IF NOT EXISTS kex_argos_proposal_state ON kex_argos_proposal (state, component_id);
