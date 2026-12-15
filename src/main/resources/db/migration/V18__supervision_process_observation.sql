-- Observation typée d'un processus (Kex Sentinel A2.4), en JSON : topics, groupes, clé métier,
-- file de rejets, composant. Le hint devient facultatif quand elle est déclarée ; les lignes
-- existantes gardent leur hint et une observation nulle, lue depuis ce hint à la volée.
ALTER TABLE kex_supervision_process ADD COLUMN observation VARCHAR(4000);
ALTER TABLE kex_supervision_process ALTER COLUMN hint DROP NOT NULL;
