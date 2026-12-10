// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.proposal;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.memory.DurableFiles;

/** Un fichier par proposition, écrit comme les tâches durables ({@link DurableFiles}) ; instance unique. */
final class FileProposalRepository implements ProposalRepository {

    private static final String ID = "[a-f0-9-]{36}";

    private final ObjectMapper mapper;
    private final Path directory;

    FileProposalRepository(ObjectMapper mapper, Path directory) {
        this.mapper = mapper;
        this.directory = directory;
    }

    private Path path(String id) {
        if (id == null || !id.matches(ID)) {
            throw new IllegalArgumentException("Identifiant de proposition invalide");
        }
        return directory.resolve(id + ".json");
    }

    @Override
    public synchronized boolean create(SupervisionProposal proposal) {
        Path path = path(proposal.id());
        if (Files.exists(path)) {
            return false;
        }
        new DurableFiles(mapper, path).write(proposal);
        return true;
    }

    @Override
    public synchronized Optional<SupervisionProposal> find(String id) {
        if (id == null || !id.matches(ID)) {
            return Optional.empty();
        }
        return Optional.ofNullable(new DurableFiles(mapper, path(id)).read(SupervisionProposal.class, null));
    }

    @Override
    public synchronized List<SupervisionProposal> list() {
        if (!Files.exists(directory)) {
            return List.of();
        }
        try (var files = Files.list(directory)) {
            return files.filter(p -> p.getFileName().toString().matches(ID + "\\.json"))
                    .map(p -> new DurableFiles(mapper, p).read(SupervisionProposal.class, null))
                    .filter(Objects::nonNull)
                    .sorted(Comparator.comparing(SupervisionProposal::proposedAt).reversed())
                    .toList();
        } catch (IOException e) {
            throw new IllegalStateException("Lecture des propositions impossible", e);
        }
    }

    @Override
    public synchronized boolean replace(SupervisionProposal proposal, long expectedRevision) {
        Optional<SupervisionProposal> current = find(proposal.id());
        if (current.isEmpty() || current.get().revision() != expectedRevision) {
            return false;
        }
        new DurableFiles(mapper, path(proposal.id())).write(proposal);
        return true;
    }
}
