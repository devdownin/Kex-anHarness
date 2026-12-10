-- Manifestes de supervision ARGOS reçus (A2.1), un par couple (composant, commit) : un commit n'a
-- qu'un contrat, et deux répliques qui reçoivent le même événement n'en gardent qu'un. Le document
-- est gardé entier, tel que publié, pour que l'empreinte s'en recalcule.
CREATE TABLE IF NOT EXISTS kex_argos_manifest (
  component_id VARCHAR(255) NOT NULL,
  commit_ref VARCHAR(255) NOT NULL,
  system_name VARCHAR(255) NOT NULL,
  content_hash VARCHAR(80) NOT NULL,
  schema_version VARCHAR(32) NOT NULL,
  status VARCHAR(16) NOT NULL,
  origin VARCHAR(16) NOT NULL,
  location VARCHAR(1024),
  signature VARCHAR(1024),
  published_at TIMESTAMP NOT NULL,
  received_at TIMESTAMP NOT NULL,
  document TEXT NOT NULL,
  PRIMARY KEY (component_id, commit_ref)
);

CREATE INDEX IF NOT EXISTS kex_argos_manifest_status ON kex_argos_manifest (status, component_id);
