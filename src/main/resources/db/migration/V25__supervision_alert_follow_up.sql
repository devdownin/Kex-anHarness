-- SPDX-License-Identifier: GPL-3.0-or-later
-- Suivi des alertes : un épisode de l'ouverture à la résolution, qui s'en occupe, et ce qui a été dit.
CREATE TABLE IF NOT EXISTS kex_supervision_alert_episode (
  id VARCHAR(64) PRIMARY KEY,
  alert_id TEXT NOT NULL,
  process_id VARCHAR(255) NOT NULL,
  process_name VARCHAR(255),
  title TEXT NOT NULL,
  severity VARCHAR(16) NOT NULL,
  opened_at TIMESTAMP NOT NULL,
  last_seen_at TIMESTAMP NOT NULL,
  occurrences INT NOT NULL,
  status VARCHAR(16) NOT NULL,
  status_at TIMESTAMP NOT NULL,
  status_reason VARCHAR(2000),
  observations TEXT NOT NULL,
  owner VARCHAR(255)
);
CREATE INDEX IF NOT EXISTS kex_supervision_alert_episode_status
  ON kex_supervision_alert_episode (status, status_at);

CREATE TABLE IF NOT EXISTS kex_supervision_alert_note (
  id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  episode_id VARCHAR(64) NOT NULL REFERENCES kex_supervision_alert_episode (id) ON DELETE CASCADE,
  noted_at TIMESTAMP NOT NULL,
  actor VARCHAR(255) NOT NULL,
  kind VARCHAR(16) NOT NULL,
  recipient VARCHAR(255),
  note VARCHAR(2000)
);
CREATE INDEX IF NOT EXISTS kex_supervision_alert_note_episode
  ON kex_supervision_alert_note (episode_id);
