// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.investigation;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FileInvestigationRepositoryTest {

    @TempDir Path directory;

    static Investigation investigation(String id, String tenant, Instant created, long version) {
        return new Investigation(id, tenant, tenant + "|k", InvestigationState.INGESTED, Map.of("a", 1),
                InvestigationBudget.DEFAULT, created, null, null, 0, 0, null, null, null, null, version);
    }

    @Test
    void refuse_un_checkpoint_qui_ne_succede_pas_a_celui_qui_est_stocke() {
        var repository = new FileInvestigationRepository(new ObjectMapper(), directory);
        Instant t = Instant.parse("2026-12-03T08:00:00Z");
        repository.save(investigation("INV-1", "t", t, 0));

        assertThatThrownBy(() -> repository.save(investigation("INV-1", "t", t, 0)))
                .isInstanceOf(InvestigationRepository.CheckpointConflictException.class)
                .hasMessageContaining("attendue -1, trouvée 0");
        assertThatThrownBy(() -> repository.save(investigation("INV-2", "t", t, 3)))
                .isInstanceOf(InvestigationRepository.CheckpointConflictException.class);
        repository.save(investigation("INV-1", "t", t, 1));
        assertThat(repository.find("INV-1").orElseThrow().version()).isEqualTo(1);
    }

    @Test
    void un_identifiant_ne_sort_jamais_du_repertoire() {
        var repository = new FileInvestigationRepository(new ObjectMapper(), directory);

        assertThat(repository.find("../secret")).isEmpty();
        assertThat(repository.find(null)).isEmpty();
        assertThatThrownBy(() -> repository.save(investigation("../x", "t", Instant.now(), 0)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void liste_par_locataire_la_plus_recente_dabord_et_ignore_les_autres_fichiers() throws Exception {
        var repository = new FileInvestigationRepository(new ObjectMapper(), directory);
        assertThat(repository.list("t")).isEmpty();
        repository.save(investigation("INV-A", "t", Instant.parse("2026-12-03T08:00:00Z"), 0));
        repository.save(investigation("INV-B", "t", Instant.parse("2026-12-03T09:00:00Z"), 0));
        repository.save(investigation("INV-C", "u", Instant.parse("2026-12-03T10:00:00Z"), 0));
        Files.writeString(directory.resolve("notes.txt"), "rien");

        assertThat(repository.list("t")).extracting(Investigation::id).containsExactly("INV-B", "INV-A");
        assertThat(repository.findOpen("u|k")).map(Investigation::id).contains("INV-C");
        assertThat(repository.findOpen("v|k")).isEmpty();
        assertThat(new FileInvestigationRepository(new ObjectMapper(), directory.resolve("absent")).list("t")).isEmpty();
    }

    @Test
    void un_checkpoint_illisible_est_signale_pas_ignore() throws Exception {
        var repository = new FileInvestigationRepository(new ObjectMapper(), directory);
        Files.writeString(directory.resolve("INV-X.json"), "{tronqué");

        assertThatThrownBy(() -> repository.find("INV-X")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void les_hypotheses_et_observations_survivent_au_format_json() {
        var repository = new FileInvestigationRepository(new ObjectMapper(), directory);
        Instant t = Instant.parse("2026-12-03T08:00:00Z");
        var hypothesis = new Hypothesis("H1", "e", HypothesisStatus.SUPPORTED, 0.4, null,
                List.of(new Evidence("EV-001", "pg", "db.get_active_locks", null, "o")), List.of(), List.of(), List.of());
        var observation = new ToolObservation("EV-001", "db.get_active_locks", "pg", ToolEnvelope.Status.SUCCESS, t, true,
                false, "EXHAUSTED");
        var stored = new Investigation("INV-J", "t", "t|k", InvestigationState.INVESTIGATING, Map.of(),
                new InvestigationBudget(3, 10, java.time.Duration.ofSeconds(90)), t, t, t, 1, 10, List.of(hypothesis),
                List.of(observation), List.of(new InvestigationEvent(null, InvestigationState.INGESTED, t, "r")), null, 0);
        repository.save(stored);

        assertThat(repository.find("INV-J")).contains(stored);
    }

    @Test
    void un_nom_qui_sortirait_du_repertoire_est_refuse() {
        Path root = directory.toAbsolutePath().normalize();
        org.assertj.core.api.Assertions.assertThat(FileInvestigationRepository.inside(root, "INV-1.json"))
                .isEqualTo(root.resolve("INV-1.json"));
        for (String escaping : java.util.List.of("../x.json", "a/../../x.json", ".", "")) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> FileInvestigationRepository.inside(root, escaping))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }
}
