-- AMIS — Socle de persistance multi-tenant v3.0 (Lots 1 & 2, docs/ARGOS-SUPERVISION-AMIS.md).
-- Portable H2 (tests FlywayTestSchema) et PostgreSQL 16+ (profil shared-memory).
-- Pour PostgreSQL, activer en complément les politiques RLS de db/amis/postgres-rls.sql.

CREATE TABLE IF NOT EXISTS amis_monitoring_source (
  id VARCHAR(64) PRIMARY KEY,
  tenant_id VARCHAR(128) NOT NULL,
  source_key VARCHAR(128) NOT NULL,
  name VARCHAR(255) NOT NULL,
  type VARCHAR(32) NOT NULL,
  base_url VARCHAR(1024),
  webhook_endpoint_id VARCHAR(128),
  linked_prometheus_source_id VARCHAR(64),
  environment VARCHAR(64) NOT NULL,
  site VARCHAR(64),
  enabled BOOLEAN NOT NULL DEFAULT TRUE,
  raw_storage_policy VARCHAR(32) NOT NULL,
  dedup_scope VARCHAR(128) NOT NULL,
  config_json TEXT NOT NULL,
  created_at TIMESTAMP NOT NULL,
  updated_at TIMESTAMP NOT NULL
);
CREATE UNIQUE INDEX IF NOT EXISTS amis_source_tenant_key ON amis_monitoring_source (tenant_id, source_key);
CREATE UNIQUE INDEX IF NOT EXISTS amis_source_webhook_endpoint ON amis_monitoring_source (webhook_endpoint_id);

CREATE TABLE IF NOT EXISTS amis_source_health (
  source_id VARCHAR(64) PRIMARY KEY,
  tenant_id VARCHAR(128) NOT NULL,
  state VARCHAR(16) NOT NULL,
  last_success_at TIMESTAMP,
  last_failure_at TIMESTAMP,
  last_latency_ms BIGINT,
  consecutive_failures INT NOT NULL DEFAULT 0,
  error_category VARCHAR(64),
  last_watchdog_at TIMESTAMP,
  updated_at TIMESTAMP NOT NULL
);

CREATE TABLE IF NOT EXISTS amis_raw_notification (
  id VARCHAR(64) PRIMARY KEY,
  tenant_id VARCHAR(128) NOT NULL,
  source_id VARCHAR(64) NOT NULL,
  source_key VARCHAR(128) NOT NULL,
  received_at TIMESTAMP NOT NULL,
  content_type VARCHAR(128),
  size_bytes INT NOT NULL,
  sha256_raw VARCHAR(64) NOT NULL,
  storage_policy VARCHAR(32) NOT NULL,
  stored_payload TEXT NOT NULL,
  scrubbed_fields_json TEXT NOT NULL,
  truncated_by_sender INT NOT NULL DEFAULT 0,
  overflow_count INT NOT NULL DEFAULT 0,
  status VARCHAR(32) NOT NULL,
  detected_format VARCHAR(64),
  structure_hash VARCHAR(64)
);
CREATE INDEX IF NOT EXISTS amis_raw_tenant_source_time ON amis_raw_notification (tenant_id, source_id, received_at);
CREATE INDEX IF NOT EXISTS amis_raw_sha256 ON amis_raw_notification (sha256_raw);

CREATE TABLE IF NOT EXISTS amis_ingestion_rejection (
  id VARCHAR(64) PRIMARY KEY,
  tenant_id VARCHAR(128) NOT NULL,
  source_id VARCHAR(64),
  received_at TIMESTAMP NOT NULL,
  reason VARCHAR(64) NOT NULL,
  http_status INT NOT NULL,
  size_bytes INT NOT NULL,
  sha256_raw VARCHAR(64),
  remote_addr_hash VARCHAR(64)
);
CREATE INDEX IF NOT EXISTS amis_rejection_tenant_time ON amis_ingestion_rejection (tenant_id, received_at);

CREATE TABLE IF NOT EXISTS amis_payload_detection (
  raw_notification_id VARCHAR(64) PRIMARY KEY,
  tenant_id VARCHAR(128) NOT NULL,
  format VARCHAR(64) NOT NULL,
  structure_hash VARCHAR(64),
  detection_json TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS amis_detection_tenant_format ON amis_payload_detection (tenant_id, format, structure_hash);

CREATE TABLE IF NOT EXISTS amis_alert_instance (
  id VARCHAR(64) PRIMARY KEY,
  tenant_id VARCHAR(128) NOT NULL,
  canonical_key VARCHAR(128) NOT NULL,
  source_id VARCHAR(64) NOT NULL,
  source_key VARCHAR(128) NOT NULL,
  alert_name VARCHAR(255) NOT NULL,
  cycle_id VARCHAR(128) NOT NULL,
  instance_seq BIGINT NOT NULL,
  status VARCHAR(16) NOT NULL,
  severity_normalized VARCHAR(16) NOT NULL,
  instance_json TEXT NOT NULL,
  last_observed_at TIMESTAMP NOT NULL
);
CREATE UNIQUE INDEX IF NOT EXISTS amis_alert_tenant_key ON amis_alert_instance (tenant_id, canonical_key);
CREATE INDEX IF NOT EXISTS amis_alert_tenant_status ON amis_alert_instance (tenant_id, status, severity_normalized);

CREATE TABLE IF NOT EXISTS amis_alert_instance_history (
  id VARCHAR(64) PRIMARY KEY,
  alert_instance_id VARCHAR(64) NOT NULL,
  tenant_id VARCHAR(128) NOT NULL,
  instance_seq BIGINT NOT NULL,
  cycle_id VARCHAR(128) NOT NULL,
  previous_status VARCHAR(16),
  next_status VARCHAR(16) NOT NULL,
  event_id VARCHAR(64),
  reason VARCHAR(512),
  transitioned_at TIMESTAMP NOT NULL
);
CREATE UNIQUE INDEX IF NOT EXISTS amis_history_instance_seq ON amis_alert_instance_history (alert_instance_id, instance_seq);

CREATE TABLE IF NOT EXISTS amis_alert_event (
  event_id VARCHAR(64) PRIMARY KEY,
  tenant_id VARCHAR(128) NOT NULL,
  source_key VARCHAR(128) NOT NULL,
  occurred_at TIMESTAMP NOT NULL,
  event_json TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS amis_event_tenant_time ON amis_alert_event (tenant_id, occurred_at);

CREATE TABLE IF NOT EXISTS amis_quarantine_item (
  id VARCHAR(64) PRIMARY KEY,
  tenant_id VARCHAR(128) NOT NULL,
  source_id VARCHAR(64) NOT NULL,
  source_key VARCHAR(128) NOT NULL,
  raw_notification_id VARCHAR(64) NOT NULL,
  reason VARCHAR(64) NOT NULL,
  status VARCHAR(16) NOT NULL,
  structure_hash VARCHAR(64),
  item_json TEXT NOT NULL,
  created_at TIMESTAMP NOT NULL
);
CREATE INDEX IF NOT EXISTS amis_quarantine_tenant_status ON amis_quarantine_item (tenant_id, status, structure_hash, created_at);

CREATE TABLE IF NOT EXISTS amis_audit_entry (
  tenant_id VARCHAR(128) NOT NULL,
  seq BIGINT NOT NULL,
  actor VARCHAR(255) NOT NULL,
  action VARCHAR(128) NOT NULL,
  target_type VARCHAR(64) NOT NULL,
  target_id VARCHAR(128) NOT NULL,
  reason VARCHAR(512),
  details TEXT,
  occurred_at TIMESTAMP NOT NULL,
  previous_hash VARCHAR(64) NOT NULL,
  entry_hash VARCHAR(64) NOT NULL,
  PRIMARY KEY (tenant_id, seq)
);
