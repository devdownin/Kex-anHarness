// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.net.InetAddress;
import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.supervision.SupervisionService;
import com.kex.agent.testsupport.FlywayTestSchema;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class A2aAgentRegistryTest {

    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();
    private static final Instant NOW = Instant.parse("2026-11-28T15:30:00Z");

    private static A2aAgentCard sampleCard() {
        return new A2aAgentCard("Kafka Forecast", "Prévisions TimesFM", "1.0.1",
                List.of(new A2aAgentCard.InterfaceEndpoint("https://forecast.example.com/a2a/v1", "JSONRPC", "1.0.1")),
                new A2aAgentCard.Capabilities(true, false),
                List.of(new A2aAgentCard.Skill("lag-forecast", "Prévision lag", "Horizon 6h")),
                false);
    }

    @Test
    void stockage_chiffre_persiste_et_dechiffre_sur_disque_sans_exposer_le_jeton(@TempDir Path dir) {
        Path file = dir.resolve("a2a-agents.enc");
        var props = new A2aClientProperties("kex", Duration.ofSeconds(10), 65536, 1,
                true, List.of(), file.toString(), "ma-cle-chiffrement-solide");

        var store1 = new EncryptedA2aAgentStore(JSON, props);
        var record = new A2aAgentRecord("forecast", "Forecast", "desc", "https://forecast.example.com",
                A2aAgentRecord.Origin.CONFIGURED, A2aAgentRecord.TrustLevel.APPROVED_EXTERNAL,
                true, true, Set.of("lag-forecast"), "top-secret-bearer", "1.0.1",
                sampleCard(), NOW, "abc123", NOW);
        store1.save(record);

        assertThat(file).exists();
        var store2 = new EncryptedA2aAgentStore(JSON, props);
        assertThat(store2.findById("forecast")).isPresent().get().satisfies(loaded -> {
            assertThat(loaded.bearerToken()).isEqualTo("top-secret-bearer");
            assertThat(loaded.toView("CLOSED").hasBearerToken()).isTrue();
            assertThat(loaded.agentCard().name()).isEqualTo("Kafka Forecast");
        });

        // Une mauvaise clé refuse de déchiffrer au lieu de retourner silencieusement vide.
        var badProps = new A2aClientProperties("kex", Duration.ofSeconds(10), 65536, 1,
                true, List.of(), file.toString(), "mauvaise-cle");
        assertThatThrownBy(() -> new EncryptedA2aAgentStore(JSON, badProps))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("déchiffrer");
    }

    @Test
    void depot_jdbc_migre_par_flyway_persiste_met_a_jour_et_supprime() {
        var ds = new EmbeddedDatabaseBuilder()
                .setType(EmbeddedDatabaseType.H2)
                .generateUniqueName(true)
                .build();
        try {
            FlywayTestSchema.migrate(ds);
            var repo = new JdbcA2aAgentRepository(new JdbcTemplate(ds), JSON);

            var first = new A2aAgentRecord("rag-agent", "RAG", "Recherche", "https://rag.example.com",
                    A2aAgentRecord.Origin.CONFIGURED, A2aAgentRecord.TrustLevel.LIMITED_EXTERNAL,
                    true, true, Set.of("search", "cite"), "tok-1", "1.0.1", sampleCard(), NOW, "fp1", NOW);
            repo.save(first);
            assertThat(repo.findAll()).hasSize(1);
            assertThat(repo.findById("rag-agent")).isPresent().get().satisfies(saved -> {
                assertThat(saved.allowedSkills()).containsExactlyInAnyOrder("search", "cite");
                assertThat(saved.agentCard().version()).isEqualTo("1.0.1");
            });

            var updated = new A2aAgentRecord("rag-agent", "RAG v2", "Recherche", "https://rag.example.com",
                    A2aAgentRecord.Origin.CONFIGURED, A2aAgentRecord.TrustLevel.UNTRUSTED,
                    false, false, Set.of(), "tok-1", "1.0.1", sampleCard(), NOW, "fp2", NOW.plusSeconds(10));
            repo.save(updated);
            assertThat(repo.findById("rag-agent").orElseThrow().approved()).isFalse();
            assertThat(repo.deleteById("rag-agent")).isTrue();
            assertThat(repo.findAll()).isEmpty();
        }
        finally {
            ds.shutdown();
        }
    }

    @Test
    void cycle_de_vie_registre_et_controleur_enregistrer_actualiser_approuver_revoquer_supprimer() throws Exception {
        var props = new A2aClientProperties("kex", Duration.ofSeconds(10), 65536, 1,
                false, List.of(), ".kex/unused.enc", "");
        InetAddress publicIp = InetAddress.getByAddress("forecast.example.com",
                new byte[] { 93, (byte) 184, (byte) 216, 34 });
        var validator = new A2aEndpointValidator(props, host -> new InetAddress[] { publicIp });
        var repo = new EncryptedA2aAgentStore(JSON, props);
        var a2aClient = mock(A2aClient.class);
        when(a2aClient.fetchAgentCard(eq(URI.create("https://forecast.example.com")), any())).thenReturn(sampleCard());

        var registry = new A2aAgentRegistry(repo, a2aClient, validator,
                CircuitBreakerRegistry.ofDefaults(), JSON, Clock.fixed(NOW, ZoneOffset.UTC));
        var supervision = mock(SupervisionService.class);
        var controller = new A2aRegistryController(registry, supervision);

        var created = controller.register(new A2aRegistryController.RegisterAgentRequest(
                "forecast", null, null, "https://forecast.example.com",
                A2aAgentRecord.Origin.DISCOVERED, "secret"), () -> "admin");
        assertThat(created.approved()).isFalse();
        assertThat(created.enabled()).isFalse();
        assertThat(created.hasBearerToken()).isTrue();

        var refreshed = controller.refresh("forecast", () -> "admin");
        assertThat(refreshed.name()).isEqualTo("Kafka Forecast");
        assertThat(refreshed.cardFingerprint()).hasSize(64);

        var approved = controller.approve("forecast",
                new A2aRegistryController.ApproveAgentRequest(
                        A2aAgentRecord.TrustLevel.APPROVED_EXTERNAL, Set.of("lag-forecast")),
                () -> "admin");
        assertThat(approved.approved()).isTrue();
        assertThat(approved.enabled()).isTrue();
        assertThat(approved.allowedSkills()).containsExactly("lag-forecast");

        var revoked = controller.revoke("forecast", () -> "admin");
        assertThat(revoked.approved()).isFalse();
        assertThat(revoked.enabled()).isFalse();

        controller.delete("forecast", () -> "admin");
        assertThat(controller.list()).isEmpty();
        assertThatThrownBy(() -> controller.get("forecast")).isInstanceOf(UnknownA2aAgentException.class);
        verify(supervision).auditAction("admin", "Suppression de l'agent A2A : forecast", "Retiré du registre");
    }
}
