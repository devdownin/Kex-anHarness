// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.kex.agent.memory.DurableFiles;

/** Un fichier JSON par incident, écrit atomiquement ; instance unique, comme les checkpoints. */
public final class FileIncidentStore implements IncidentStore {

    private final ObjectMapper mapper;
    private final Path directory;

    public FileIncidentStore(ObjectMapper mapper, Path directory) {
        this.mapper = mapper.copy().findAndRegisterModules().disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        this.directory = directory.toAbsolutePath().normalize();
    }

    @Override
    public synchronized boolean save(IncidentRecord incident) {
        Path path = path(incident.incidentId());
        if (Files.exists(path)) return false;
        new DurableFiles(mapper, path).write(incident);
        return true;
    }

    @Override
    public synchronized List<IncidentRecord> list(String tenant) {
        return all().stream().filter(incident -> incident.tenant().equals(tenant))
                .sorted(Comparator.comparing(IncidentRecord::closedAt).reversed()).toList();
    }

    @Override
    public synchronized boolean delete(String tenant, String incidentId) {
        if (incidentId == null || !FileInvestigationRepository.ID.matcher(incidentId).matches()) return false;
        Path path = path(incidentId);
        IncidentRecord stored = new DurableFiles(mapper, path).read(IncidentRecord.class, null);
        if (stored == null || !stored.tenant().equals(tenant)) return false;
        return remove(path);
    }

    @Override
    public synchronized int purgeBefore(Instant cutoff) {
        int removed = 0;
        for (IncidentRecord incident : all()) {
            if (incident.closedAt().isBefore(cutoff) && remove(path(incident.incidentId()))) removed++;
        }
        return removed;
    }

    private Path path(String incidentId) {
        if (!FileInvestigationRepository.ID.matcher(incidentId).matches()) {
            throw new IllegalArgumentException("Identifiant d'incident invalide");
        }
        return FileInvestigationRepository.inside(directory, incidentId + ".json");
    }

    private static boolean remove(Path path) {
        try {
            return Files.deleteIfExists(path);
        }
        catch (IOException ex) {
            throw new UncheckedIOException("Impossible d'effacer " + path, ex);
        }
    }

    private List<IncidentRecord> all() {
        if (!Files.isDirectory(directory)) return List.of();
        List<IncidentRecord> result = new ArrayList<>();
        try (Stream<Path> paths = Files.list(directory)) {
            for (Path path : paths.filter(p -> p.getFileName().toString().endsWith(".json")).toList()) {
                IncidentRecord incident = new DurableFiles(mapper, path).read(IncidentRecord.class, null);
                if (incident != null) result.add(incident);
            }
        }
        catch (IOException ex) {
            throw new UncheckedIOException("Impossible de lister la mémoire épisodique : " + directory, ex);
        }
        return result;
    }
}
