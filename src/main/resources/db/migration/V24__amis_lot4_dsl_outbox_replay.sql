-- AMIS Lot 4 — Parseurs déclaratifs DSL & Shadow, Outbox shardée à baux et Replay borné (§8.3, §12, §13).
-- Portable H2 (tests FlywayTestSchema) et PostgreSQL 16+ (profil shared-memory).

CREATE TABLE IF NOT EXISTS amis_declarative_parser (
  id VARCHAR(64) PRIMARY KEY,
  tenant_id VARCHAR(128) NOT NULL,
  parser_id VARCHAR(128) NOT NULL,
  parser_version VARCHAR(64) NOT NULL,
  status VARCHAR(24) NOT NULL,
  priority INT NOT NULL,
  created_by VARCHAR(255) NOT NULL,
  promoted_by VARCHAR(255),
  definition_json TEXT NOT NULL,
  created_at TIMESTAMP NOT NULL,
  updated_at TIMESTAMP NOT NULL
);
CREATE UNIQUE INDEX IF NOT EXISTS amis_dsl_parser_tenant_ver
  ON amis_declarative_parser (tenant_id, parser_id, parser_version);
CREATE INDEX IF NOT EXISTS amis_dsl_parser_tenant_status
  ON amis_declarative_parser (tenant_id, status);

CREATE TABLE IF NOT EXISTS amis_parser_shadow_result (
  id VARCHAR(64) PRIMARY KEY,
  tenant_id VARCHAR(128) NOT NULL,
  parser_id VARCHAR(128) NOT NULL,
  parser_version VARCHAR(64) NOT NULL,
  raw_notification_id VARCHAR(64) NOT NULL,
  matched BOOLEAN NOT NULL,
  active_count INT NOT NULL,
  shadow_count INT NOT NULL,
  divergence_summary TEXT,
  observed_at TIMESTAMP NOT NULL
);
CREATE INDEX IF NOT EXISTS amis_shadow_tenant_parser_time
  ON amis_parser_shadow_result (tenant_id, parser_id, observed_at);

CREATE TABLE IF NOT EXISTS amis_outbox_event (
  id VARCHAR(64) PRIMARY KEY,
  tenant_id VARCHAR(128) NOT NULL,
  shard INT NOT NULL,
  partition_key VARCHAR(255) NOT NULL,
  topic VARCHAR(128) NOT NULL,
  event_id VARCHAR(64) NOT NULL,
  payload_json TEXT NOT NULL,
  status VARCHAR(24) NOT NULL,
  leased_by VARCHAR(128),
  leased_until TIMESTAMP,
  attempts INT NOT NULL DEFAULT 0,
  next_attempt_at TIMESTAMP NOT NULL,
  last_error VARCHAR(512),
  created_at TIMESTAMP NOT NULL,
  published_at TIMESTAMP
);
CREATE INDEX IF NOT EXISTS amis_outbox_shard_poll
  ON amis_outbox_event (shard, status, next_attempt_at, created_at);
CREATE INDEX IF NOT EXISTS amis_outbox_tenant_status
  ON amis_outbox_event (tenant_id, status);

CREATE TABLE IF NOT EXISTS amis_replay_job (
  id VARCHAR(64) PRIMARY KEY,
  tenant_id VARCHAR(128) NOT NULL,
  status VARCHAR(24) NOT NULL,
  mode VARCHAR(16) NOT NULL,
  source_id VARCHAR(64),
  structure_hash VARCHAR(64),
  parser_id VARCHAR(128) NOT NULL,
  parser_version VARCHAR(64) NOT NULL,
  reason VARCHAR(512) NOT NULL,
  max_items INT NOT NULL,
  processed INT NOT NULL DEFAULT 0,
  succeeded INT NOT NULL DEFAULT 0,
  failed INT NOT NULL DEFAULT 0,
  skipped INT NOT NULL DEFAULT 0,
  created_by VARCHAR(255) NOT NULL,
  created_at TIMESTAMP NOT NULL,
  updated_at TIMESTAMP NOT NULL,
  finished_at TIMESTAMP,
  job_json TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS amis_replay_tenant_status
  ON amis_replay_job (tenant_id, status, created_at);
