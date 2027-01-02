// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.supervision;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Actif sous {@code shared-memory}, comme {@code JdbcAuditRepository} et {@code JdbcMemoryRepository},
 * et pour la même raison : c'est le seul profil où un {@code JdbcTemplate} existe. Les trois
 * tables sont posées par {@code db/migration/V1__baseline.sql}.
 *
 * <p>La décision voyage en JSON dans une colonne, avec son identifiant, son statut et sa date en
 * colonnes propres. Une {@link Decision} porte ses observations imbriquées : les éclater en
 * colonnes demanderait une seconde table et une jointure pour une donnée que rien n'interroge
 * autrement que par décision entière. Le statut, lui, est sorti : c'est le seul champ sur lequel
 * on filtre.
 */
class JdbcSupervisionStateRepository implements SupervisionStateRepository {

    private static final String PAUSED = "paused";

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final int historySize;

    JdbcSupervisionStateRepository(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper, Clock clock,
                                   int historySize) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.historySize = historySize;
    }

    /* ── Pause ─────────────────────────────────────────────────────────── */

    @Override
    public boolean paused() {
        List<Boolean> rows = jdbcTemplate.query("SELECT enabled FROM kex_supervision_flag WHERE name = ?",
                (rs, rowNum) -> rs.getBoolean("enabled"), PAUSED);
        // Absence de ligne : jamais mis en pause. L'agent tourne, c'est son état d'installation.
        return !rows.isEmpty() && rows.getFirst();
    }

    @Override
    public void paused(boolean paused) {
        upsert("""
                UPDATE kex_supervision_flag SET enabled = ?, updated_at = ? WHERE name = ?""",
                """
                INSERT INTO kex_supervision_flag (name, enabled, updated_at) VALUES (?, ?, ?)""",
                new Object[] {paused, Timestamp.from(clock.instant()), PAUSED},
                new Object[] {PAUSED, paused, Timestamp.from(clock.instant())});
    }

    /* ── Maintenance ───────────────────────────────────────────────────── */

    @Override
    public void putMaintenance(MaintenanceWindow window) {
        upsert("""
                UPDATE kex_supervision_maintenance
                SET process_name = ?, until_at = ?, reason = ?, declared_by = ? WHERE process_id = ?""",
                """
                INSERT INTO kex_supervision_maintenance
                (process_id, process_name, until_at, reason, declared_by) VALUES (?, ?, ?, ?, ?)""",
                new Object[] {window.processName(), Timestamp.from(window.until()), window.reason(),
                        window.declaredBy(), window.processId()},
                new Object[] {window.processId(), window.processName(), Timestamp.from(window.until()),
                        window.reason(), window.declaredBy()});
    }

    @Override
    public MaintenanceWindow removeMaintenance(String processId) {
        MaintenanceWindow window = maintenance(processId);
        if (window != null) {
            jdbcTemplate.update("DELETE FROM kex_supervision_maintenance WHERE process_id = ?", processId);
        }
        return window;
    }

    @Override
    public List<MaintenanceWindow> activeMaintenance(Instant now) {
        jdbcTemplate.update("DELETE FROM kex_supervision_maintenance WHERE until_at <= ?", Timestamp.from(now));
        return jdbcTemplate.query("""
                SELECT process_id, process_name, until_at, reason, declared_by
                FROM kex_supervision_maintenance ORDER BY until_at""", MAINTENANCE);
    }

    private MaintenanceWindow maintenance(String processId) {
        return jdbcTemplate.query("""
                SELECT process_id, process_name, until_at, reason, declared_by
                FROM kex_supervision_maintenance WHERE process_id = ?""", MAINTENANCE, processId)
                .stream().findFirst().orElse(null);
    }

    /* ── Décisions ─────────────────────────────────────────────────────── */

    @Override
    public void store(Decision decision) {
        String payload = serialize(decision);
        upsert("UPDATE kex_supervision_decision SET decided_at = ?, status = ?, payload = ? WHERE id = ?",
                "INSERT INTO kex_supervision_decision (id, decided_at, status, payload) VALUES (?, ?, ?, ?)",
                new Object[] {Timestamp.from(decision.decidedAt()), decision.status().name(), payload,
                        decision.id()},
                new Object[] {decision.id(), Timestamp.from(decision.decidedAt()),
                        decision.status().name(), payload});
        // Même raison que pour la mémoire : une fenêtre de lecture bornée ne borne pas la table.
        jdbcTemplate.update("""
                DELETE FROM kex_supervision_decision WHERE id NOT IN (
                  SELECT id FROM kex_supervision_decision ORDER BY decided_at DESC, id DESC LIMIT ?)""",
                historySize);
    }

    @Override
    public Optional<Decision> decision(String id) {
        return jdbcTemplate.query("SELECT payload FROM kex_supervision_decision WHERE id = ?",
                (rs, rowNum) -> deserialize(rs.getString("payload")), id).stream().findFirst();
    }

    /**
     * {@code WHERE claimed_at IS NULL} fait toute la garantie : c'est la base qui tranche la
     * course, en un seul ordre, là où lire puis écrire en laisserait toujours une.
     */
    @Override
    public boolean claim(String id) {
        return jdbcTemplate.update("""
                UPDATE kex_supervision_decision SET claimed_at = ?
                WHERE id = ? AND claimed_at IS NULL""",
                Timestamp.from(clock.instant()), id) > 0;
    }

    @Override
    public List<Decision> decisions() {
        // `id` en second critère : deux décisions du même cycle partagent souvent la milliseconde,
        // et un ordre qui dépend alors du plan d'exécution rend une liste différente à chaque appel.
        return jdbcTemplate.query("""
                SELECT payload FROM kex_supervision_decision
                ORDER BY decided_at DESC, id DESC LIMIT ?""",
                (rs, rowNum) -> deserialize(rs.getString("payload")), historySize);
    }

    /* ── Suivi des alertes ─────────────────────────────────────────────── */

    private static final String EPISODE_COLUMNS = """
            SELECT id, alert_id, process_id, process_name, title, severity, opened_at, last_seen_at, occurrences,
              status, status_at, status_reason, observations, owner
            FROM kex_supervision_alert_episode
            """;

    @Override
    public List<AlertEpisode> openEpisodes() {
        return episodes("WHERE status IN ('ACTIVE', 'UNCONFIRMED') ORDER BY opened_at, id");
    }

    @Override
    public List<AlertEpisode> closedEpisodes() {
        return episodes("WHERE status NOT IN ('ACTIVE', 'UNCONFIRMED') ORDER BY status_at DESC, id DESC LIMIT ?",
                historySize);
    }

    @Override
    public Optional<AlertEpisode> episode(String id) {
        return episodes("WHERE id = ?", id).stream().findFirst();
    }

    @Override
    public void storeEpisode(AlertEpisode episode) {
        // `owner` n'y figure pas : voir l'interface, le cycle effacerait une prise en charge.
        String observations = write(episode.observations());
        upsert("""
                UPDATE kex_supervision_alert_episode
                SET process_name = ?, title = ?, severity = ?, last_seen_at = ?, occurrences = ?, status = ?,
                  status_at = ?, status_reason = ?, observations = ? WHERE id = ?""",
                """
                INSERT INTO kex_supervision_alert_episode
                (id, alert_id, process_id, process_name, title, severity, opened_at, last_seen_at, occurrences,
                 status, status_at, status_reason, observations) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                new Object[] {episode.processName(), episode.title(), episode.severity().name(),
                        Timestamp.from(episode.lastSeenAt()), episode.occurrences(), episode.status().name(),
                        Timestamp.from(episode.statusAt()), episode.statusReason(), observations, episode.id()},
                new Object[] {episode.id(), episode.alertId(), episode.processId(), episode.processName(),
                        episode.title(), episode.severity().name(), Timestamp.from(episode.openedAt()),
                        Timestamp.from(episode.lastSeenAt()), episode.occurrences(), episode.status().name(),
                        Timestamp.from(episode.statusAt()), episode.statusReason(), observations});
        if (!episode.status().open()) {
            // Les notes suivent par `ON DELETE CASCADE`.
            jdbcTemplate.update("""
                    DELETE FROM kex_supervision_alert_episode
                    WHERE status NOT IN ('ACTIVE', 'UNCONFIRMED') AND id NOT IN (
                      SELECT id FROM kex_supervision_alert_episode
                      WHERE status NOT IN ('ACTIVE', 'UNCONFIRMED')
                      ORDER BY status_at DESC, id DESC LIMIT ?)""", historySize);
        }
    }

    /** Une seule condition sur le responsable, dans l'ordre qui l'écrit : la base tranche la course. */
    @Override
    public boolean follow(String id, String expectedOwner, String nextOwner, AlertNote note) {
        int changed = expectedOwner == null
                ? jdbcTemplate.update("UPDATE kex_supervision_alert_episode SET owner = ? WHERE id = ? AND owner IS NULL",
                        nextOwner, id)
                : jdbcTemplate.update("UPDATE kex_supervision_alert_episode SET owner = ? WHERE id = ? AND owner = ?",
                        nextOwner, id, expectedOwner);
        if (changed == 0) {
            return false;
        }
        jdbcTemplate.update("""
                INSERT INTO kex_supervision_alert_note (episode_id, noted_at, actor, kind, recipient, note)
                VALUES (?, ?, ?, ?, ?, ?)""",
                id, Timestamp.from(note.at()), note.actor(), note.kind().name(), note.recipient(), note.text());
        return true;
    }

    private List<AlertEpisode> episodes(String clause, Object... arguments) {
        List<AlertEpisode> rows = jdbcTemplate.query(EPISODE_COLUMNS + clause, (rs, rowNum) -> new AlertEpisode(
                rs.getString("id"), rs.getString("alert_id"), rs.getString("process_id"), rs.getString("process_name"),
                rs.getString("title"), ProcessState.valueOf(rs.getString("severity")),
                rs.getTimestamp("opened_at").toInstant(), rs.getTimestamp("last_seen_at").toInstant(),
                rs.getInt("occurrences"), AlertStatus.valueOf(rs.getString("status")),
                rs.getTimestamp("status_at").toInstant(), rs.getString("status_reason"),
                read(rs.getString("observations")), rs.getString("owner"), List.of()), arguments);
        Map<String, List<AlertNote>> notes = notes(rows.stream().map(AlertEpisode::id).toList());
        return rows.stream().map(row -> row.withNotes(notes.getOrDefault(row.id(), List.of()))).toList();
    }

    /** En une requête pour toute la liste : la console la relit à chaque sondage. */
    private Map<String, List<AlertNote>> notes(List<String> episodeIds) {
        Map<String, List<AlertNote>> notes = new HashMap<>();
        if (!episodeIds.isEmpty()) {
            jdbcTemplate.query("SELECT episode_id, noted_at, actor, kind, recipient, note FROM kex_supervision_alert_note"
                    + " WHERE episode_id IN (" + String.join(", ", Collections.nCopies(episodeIds.size(), "?"))
                    + ") ORDER BY id", rs -> {
                        notes.computeIfAbsent(rs.getString("episode_id"), key -> new ArrayList<>()).add(new AlertNote(
                                rs.getTimestamp("noted_at").toInstant(), rs.getString("actor"),
                                AlertNote.Kind.valueOf(rs.getString("kind")), rs.getString("recipient"),
                                rs.getString("note")));
                    }, episodeIds.toArray());
        }
        return notes;
    }

    private String write(List<Observation> observations) {
        try {
            return objectMapper.writeValueAsString(observations);
        }
        catch (JsonProcessingException ex) {
            throw new IllegalStateException("Observations non sérialisables", ex);
        }
    }

    private List<Observation> read(String observations) {
        try {
            return List.of(objectMapper.readValue(observations, Observation[].class));
        }
        catch (JsonProcessingException ex) {
            throw new IllegalStateException("Observations illisibles en base", ex);
        }
    }

    /* ── Outils ────────────────────────────────────────────────────────── */

    private static final org.springframework.jdbc.core.RowMapper<MaintenanceWindow> MAINTENANCE =
            (rs, rowNum) -> new MaintenanceWindow(rs.getString("process_id"), rs.getString("process_name"),
                    rs.getTimestamp("until_at").toInstant(), rs.getString("reason"),
                    rs.getString("declared_by"));

    /**
     * {@code UPDATE} puis {@code INSERT} si rien n'a bougé : {@code MERGE} et {@code ON CONFLICT}
     * ne s'écrivent pas pareil selon le moteur, et ces tables comptent au plus quelques lignes.
     *
     * <p>Deux répliques peuvent insérer la même clé au même instant — c'est précisément le cas que
     * ce dépôt existe pour servir. La clé primaire tranche, et le perdant reprend sur l'{@code
     * UPDATE} : sans cette reprise, déclarer une maintenance depuis deux écrans à la même seconde
     * rendrait une erreur pour une opération qui a pourtant abouti.
     */
    private void upsert(String update, String insert, Object[] updateArguments, Object[] insertArguments) {
        if (jdbcTemplate.update(update, updateArguments) > 0) {
            return;
        }
        try {
            jdbcTemplate.update(insert, insertArguments);
        }
        catch (DuplicateKeyException concurrent) {
            jdbcTemplate.update(update, updateArguments);
        }
    }

    private String serialize(Decision decision) {
        try {
            return objectMapper.writeValueAsString(decision);
        }
        catch (JsonProcessingException ex) {
            throw new IllegalStateException("Décision non sérialisable : " + decision.id(), ex);
        }
    }

    private Decision deserialize(String payload) {
        try {
            return objectMapper.readValue(payload, Decision.class);
        }
        catch (JsonProcessingException ex) {
            throw new IllegalStateException("Décision illisible en base", ex);
        }
    }

    /* ── Qualification d'autonomie ─────────────────────────────────────── */

    @Override
    public Map<AutonomyQualificationTracker.Key, AutonomyQualificationTracker.Snapshot> qualifications() {
        Map<AutonomyQualificationTracker.Key, AutonomyQualificationTracker.Snapshot> loaded = new HashMap<>();
        jdbcTemplate.query("""
                SELECT process_id, capability, verified_count, failed_count, downgraded,
                       downgraded_reason, updated_at
                FROM kex_supervision_autonomy_qualification""", rs -> {
            Capability capability = parseCapability(rs.getString("capability"));
            if (capability == null) {
                return;
            }
            AutonomyQualificationTracker.Key key =
                    new AutonomyQualificationTracker.Key(rs.getString("process_id"), capability);
            Timestamp updated = rs.getTimestamp("updated_at");
            loaded.put(key, new AutonomyQualificationTracker.Snapshot(
                    rs.getInt("verified_count"), rs.getInt("failed_count"),
                    rs.getBoolean("downgraded"), rs.getString("downgraded_reason"),
                    updated == null ? null : updated.toInstant()));
        });
        return loaded;
    }

    @Override
    public void storeQualification(AutonomyQualificationTracker.Key key,
                                   AutonomyQualificationTracker.Snapshot snapshot) {
        if (key == null || snapshot == null) {
            return;
        }
        Timestamp updatedAt = Timestamp.from(snapshot.updatedAt() != null ? snapshot.updatedAt() : clock.instant());
        upsert("""
                UPDATE kex_supervision_autonomy_qualification
                SET verified_count = ?, failed_count = ?, downgraded = ?, downgraded_reason = ?, updated_at = ?
                WHERE process_id = ? AND capability = ?""",
                """
                INSERT INTO kex_supervision_autonomy_qualification
                (process_id, capability, verified_count, failed_count, downgraded, downgraded_reason, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)""",
                new Object[] {snapshot.verifiedCount(), snapshot.failedCount(), snapshot.downgraded(),
                        snapshot.downgradedReason(), updatedAt, key.processId(), key.capability().name()},
                new Object[] {key.processId(), key.capability().name(), snapshot.verifiedCount(),
                        snapshot.failedCount(), snapshot.downgraded(), snapshot.downgradedReason(), updatedAt});
    }

    private static Capability parseCapability(String raw) {
        try {
            return raw == null ? null : Capability.valueOf(raw);
        }
        catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
