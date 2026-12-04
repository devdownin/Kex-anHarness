// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Les cycles entre paquets de premier niveau ne s'étendent pas. L'échelle N0–N3 avait fait importer
 * {@code investigation.RiskLevel} par {@code supervision}, qui était déjà importé par
 * {@code investigation} : un cycle de plus, passé inaperçu faute de règle. Les cycles ci-dessous
 * existaient avant ; ce test n'interdit que d'en ajouter. Un cycle rompu se retire de la liste.
 */
class PackageCycleTest {

    private static final Path SOURCES = Path.of("src/main/java/com/kex/agent");
    private static final Pattern IMPORT = Pattern.compile("^import (?:static )?com\\.kex\\.agent\\.(\\w+)\\.",
            Pattern.MULTILINE);

    private static final Set<String> KNOWN = Set.of(
            "agent<->config", "agent<->memory", "agent<->supervision", "channels<->supervision",
            "config<->knowledge", "config<->memory", "config<->supervision", "config<->tools",
            "kafka<->mcp", "mcp<->supervision", "memory<->skills");

    @Test
    void aucun_nouveau_cycle_entre_paquets() {
        assertThat(cycles()).as("cycles entre paquets de premier niveau").isSubsetOf(KNOWN);
    }

    @Test
    void la_supervision_ne_depend_pas_des_investigations() {
        assertThat(dependencies().getOrDefault("supervision", Set.of())).doesNotContain("investigation");
    }

    private static Set<String> cycles() {
        Map<String, Set<String>> dependencies = dependencies();
        Set<String> cycles = new TreeSet<>();
        dependencies.forEach((from, targets) -> targets.forEach(to -> {
            if (dependencies.getOrDefault(to, Set.of()).contains(from)) {
                cycles.add(from.compareTo(to) < 0 ? from + "<->" + to : to + "<->" + from);
            }
        }));
        return cycles;
    }

    private static Map<String, Set<String>> dependencies() {
        Map<String, Set<String>> dependencies = new HashMap<>();
        try (Stream<Path> files = Files.walk(SOURCES)) {
            files.filter(file -> file.toString().endsWith(".java")).forEach(file -> {
                Path relative = SOURCES.relativize(file);
                if (relative.getNameCount() < 2) {
                    return;
                }
                String from = relative.getName(0).toString();
                Matcher matcher = IMPORT.matcher(read(file));
                while (matcher.find()) {
                    if (!matcher.group(1).equals(from)) {
                        dependencies.computeIfAbsent(from, key -> new TreeSet<>()).add(matcher.group(1));
                    }
                }
            });
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        return dependencies;
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }
}
