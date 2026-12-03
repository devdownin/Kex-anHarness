// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

/** Mémoire épisodique partagée entre répliques (profil {@code shared-memory}, migration {@code V17}). */
public final class JdbcIncidentStore implements IncidentStore {

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public JdbcIncidentStore(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper.copy().findAndRegisterModules().disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    }

    @Override
    public boolean save(IncidentRecord incident) {
        try {
            return jdbc.update("""
                    INSERT INTO kex_incident_memory (incident_id, tenant, investigation_id, closed_at, document)
                    VALUES (?, ?, ?, ?, ?)
                    """, incident.incidentId(), incident.tenant(), incident.investigationId(),
                    Timestamp.from(incident.closedAt()), write(incident)) == 1;
        }
        catch (DuplicateKeyException ex) {
            return false;
        }
    }

    @Override
    public List<IncidentRecord> list(String tenant) {
        return jdbc.query("SELECT document FROM kex_incident_memory WHERE tenant = ? ORDER BY closed_at DESC",
                (rs, row) -> read(rs.getString(1)), tenant);
    }

    @Override
    public boolean delete(String tenant, String incidentId) {
        return jdbc.update("DELETE FROM kex_incident_memory WHERE tenant = ? AND incident_id = ?", tenant, incidentId) == 1;
    }

    @Override
    public int purgeBefore(Instant cutoff) {
        return jdbc.update("DELETE FROM kex_incident_memory WHERE closed_at < ?", Timestamp.from(cutoff));
    }

    private String write(IncidentRecord incident) {
        try {
            return mapper.writeValueAsString(incident);
        }
        catch (JsonProcessingException ex) {
            throw new IllegalStateException("Incident illisible", ex);
        }
    }

    private IncidentRecord read(String document) {
        try {
            return mapper.readValue(document, IncidentRecord.class);
        }
        catch (JsonProcessingException ex) {
            throw new IllegalStateException("Incident stocké illisible", ex);
        }
    }
}
