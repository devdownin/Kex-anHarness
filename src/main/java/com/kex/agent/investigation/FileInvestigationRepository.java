// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.kex.agent.memory.DurableFiles;

/**
 * Un fichier JSON par investigation, écrit atomiquement (ADR-07) : un arrêt en pleine écriture laisse
 * le checkpoint précédent, jamais un JSON partiel. Instance unique ; plusieurs répliques passent par
 * le dépôt JDBC du profil {@code shared-memory}.
 */
public final class FileInvestigationRepository implements InvestigationRepository {

    /** L'identifiant devient un nom de fichier : rien qui puisse sortir du répertoire. */
    static final Pattern ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9-]{0,95}");

    private final ObjectMapper mapper;
    private final Path directory;

    public FileInvestigationRepository(ObjectMapper mapper, Path directory) {
        this.mapper = mapper.copy().findAndRegisterModules().disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        this.directory = directory.toAbsolutePath();
    }

    @Override
    public synchronized Optional<Investigation> find(String id) {
        if (id == null || !ID.matcher(id).matches()) return Optional.empty();
        return Optional.ofNullable(files(id).read(Investigation.class, null));
    }

    @Override
    public synchronized Optional<Investigation> findOpen(String dedupKey) {
        return all().stream().filter(investigation -> investigation.dedupKey().equals(dedupKey)
                && !investigation.state().isTerminal()).findFirst();
    }

    @Override
    public synchronized List<Investigation> list(String tenant) {
        return all().stream().filter(investigation -> investigation.tenant().equals(tenant))
                .sorted(Comparator.comparing(Investigation::createdAt).reversed()).toList();
    }

    @Override
    public synchronized void save(Investigation investigation) {
        if (!ID.matcher(investigation.id()).matches()) {
            throw new IllegalArgumentException("Identifiant d'investigation invalide");
        }
        long found = find(investigation.id()).map(Investigation::version).orElse(-1L);
        if (found != investigation.version() - 1) {
            throw new CheckpointConflictException(investigation.id(), investigation.version() - 1, found);
        }
        files(investigation.id()).write(investigation);
    }

    private DurableFiles files(String id) {
        return new DurableFiles(mapper, directory.resolve(id + ".json"));
    }

    private List<Investigation> all() {
        if (!Files.isDirectory(directory)) return List.of();
        List<Investigation> result = new ArrayList<>();
        try (Stream<Path> paths = Files.list(directory)) {
            for (Path path : paths.filter(p -> p.getFileName().toString().endsWith(".json")).toList()) {
                String name = path.getFileName().toString();
                find(name.substring(0, name.length() - ".json".length())).ifPresent(result::add);
            }
        }
        catch (IOException ex) {
            throw new IllegalStateException("Impossible de lister les investigations : " + directory, ex);
        }
        return result;
    }
}
