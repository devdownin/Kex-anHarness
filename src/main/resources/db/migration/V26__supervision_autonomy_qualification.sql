-- SPDX-License-Identifier: GPL-3.0-or-later
-- Qualification d'autonomie par couple (processus, capacité) : compteurs vérifiés et rétrogradation.
CREATE TABLE IF NOT EXISTS kex_supervision_autonomy_qualification (
  process_id VARCHAR(255) NOT NULL,
  capability VARCHAR(64) NOT NULL,
  verified_count INT NOT NULL,
  failed_count INT NOT NULL,
  downgraded BOOLEAN NOT NULL,
  downgraded_reason VARCHAR(2000),
  updated_at TIMESTAMP NOT NULL,
  PRIMARY KEY (process_id, capability)
);
