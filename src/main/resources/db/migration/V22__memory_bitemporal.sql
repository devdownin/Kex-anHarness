-- Horodatage de remplacement des souvenirs pour les lectures bi-temporelles (asOf).
ALTER TABLE kex_agent_memory ADD COLUMN superseded_at TIMESTAMP;
