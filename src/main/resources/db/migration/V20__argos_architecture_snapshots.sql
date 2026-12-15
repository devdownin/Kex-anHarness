-- Instantanés du graphe d'architecture attendu (ARGOS A2.2), un par identifiant : l'empreinte des
-- versions de manifestes utilisées. Le document est l'instantané entier, relu tel quel.
CREATE TABLE IF NOT EXISTS kex_argos_architecture_snapshot (
  id VARCHAR(80) PRIMARY KEY,
  taken_at TIMESTAMP NOT NULL,
  document TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS kex_argos_architecture_snapshot_taken ON kex_argos_architecture_snapshot (taken_at);
