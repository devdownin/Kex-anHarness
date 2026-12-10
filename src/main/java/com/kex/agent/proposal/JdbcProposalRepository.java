// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.proposal;

import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Sous {@code shared-memory}. La révision est une colonne : le {@code UPDATE … WHERE revision = ?}
 * fait qu'entre deux répliques, une seule validation concurrente passe.
 */
final class JdbcProposalRepository implements ProposalRepository {

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper mapper;

    JdbcProposalRepository(JdbcTemplate jdbcTemplate, ObjectMapper mapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.mapper = mapper;
    }

    @Override
    public boolean create(SupervisionProposal p) {
        try {
            return jdbcTemplate.update("INSERT INTO kex_argos_proposal (id, component_id, commit_ref, state, revision, "
                            + "proposed_at, document) VALUES (?,?,?,?,?,?,?)", p.id(), p.componentId(), p.commit(),
                    p.state().name(), p.revision(), Timestamp.from(p.proposedAt()), write(p)) == 1;
        } catch (DuplicateKeyException exists) {
            return false;
        }
    }

    @Override
    public Optional<SupervisionProposal> find(String id) {
        return jdbcTemplate.query("SELECT document FROM kex_argos_proposal WHERE id = ?", (rs, n) -> read(rs.getString(1)), id)
                .stream().findFirst();
    }

    @Override
    public List<SupervisionProposal> list() {
        return jdbcTemplate.query("SELECT document FROM kex_argos_proposal ORDER BY proposed_at DESC",
                (rs, n) -> read(rs.getString(1)));
    }

    @Override
    public boolean replace(SupervisionProposal p, long expectedRevision) {
        return jdbcTemplate.update("UPDATE kex_argos_proposal SET state = ?, revision = ?, document = ? "
                + "WHERE id = ? AND revision = ?", p.state().name(), p.revision(), write(p), p.id(), expectedRevision) == 1;
    }

    private String write(SupervisionProposal proposal) {
        try {
            return mapper.writeValueAsString(proposal);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Proposition non sérialisable", e);
        }
    }

    private SupervisionProposal read(String document) {
        try {
            return mapper.readValue(document, SupervisionProposal.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Proposition stockée illisible", e);
        }
    }
}
