// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.mcp.McpResourceContent;
import com.kex.agent.mcp.McpToolCatalog;
import com.kex.agent.memory.LearningEntry;
import com.kex.agent.memory.LearningRepository;
import com.kex.agent.memory.SkillScope;
import com.kex.agent.skills.McpSkillImporter;
import com.kex.agent.skills.SkillsService;
import com.kex.agent.tools.ToolControlProperties;
import com.kex.agent.tools.ToolInvocationPolicy;
import org.junit.jupiter.api.Test;
import org.springframework.ai.mcp.client.common.autoconfigure.properties.McpStreamableHttpClientProperties;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.ClassPathResource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.BDDMockito.willReturn;
import static org.mockito.Mockito.mock;

class MyArchitecMcpConnectionTest {

    private static Binder binder(Map<String, Object> env) throws IOException {
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().replace(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                new SystemEnvironmentPropertySource(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, env));
        new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yml"))
                .forEach(source -> environment.getPropertySources().addLast(source));
        return Binder.get(environment);
    }

    private static ToolInvocationPolicy policy(Binder binder) {
        return new ToolInvocationPolicy(binder.bind("kex.agent.tools", ToolControlProperties.class)
                .orElseGet(ToolControlProperties::defaults), new ObjectMapper());
    }

    @Test
    void myarchitec_est_declaree_par_defaut_avec_son_jeton_et_ses_outils_gouvernes() throws IOException {
        Binder defaultBinder = binder(Map.of());
        McpStreamableHttpClientProperties http = defaultBinder
                .bind("spring.ai.mcp.client.streamable-http", McpStreamableHttpClientProperties.class).get();
        assertThat(http.getConnections()).containsKeys("kafka-explorer", "myarchitec");
        assertThat(http.getConnections().get("myarchitec").url()).isEqualTo("http://localhost:8090");
        assertThat(http.getConnections().get("myarchitec").endpoint()).isEqualTo("/mcp");

        ToolInvocationPolicy defaultPolicy = policy(defaultBinder);
        assertThat(defaultPolicy.isGovernedOnly("run_static_analysis")).isTrue();
        assertThat(defaultPolicy.isGovernedOnly("myarchitec__run_static_analysis")).isTrue();
        assertThat(defaultPolicy.isGovernedOnly("myarchitec__run_architecture_rules")).isTrue();
        assertThat(defaultPolicy.isGovernedOnly("myarchitec__apply_human_review")).isTrue();
        // Toute décision humaine de MyArchitec, pas seulement la fiche : sinon le modèle déroge seul à un constat.
        assertThat(List.of("set_human_review", "apply_batch_review", "review_dat_decision", "manage_dat_mapping"))
                .allSatisfy(tool -> {
                    assertThat(defaultPolicy.isGovernedOnly("myarchitec__" + tool)).isTrue();
                    assertThat(defaultPolicy.isDenied("myarchitec__" + tool)).isTrue();
                });
        assertThat(defaultPolicy.isDenied("run_static_analysis")).isTrue();
        assertThat(defaultPolicy.isDenied("myarchitec__run_static_analysis")).isTrue();
        assertThat(defaultPolicy.isDenied("myarchitec__bootstrap_audit")).isFalse();
        assertThat(defaultPolicy.isDenied("myarchitec__discover_topology")).isFalse();

        Binder envBinder = binder(Map.of(
                "MYARCHITEC_MCP_URL", "http://myarchitec-mcp:8090",
                "MYARCHITEC_MCP_AUTH_TOKEN", "jeton-myarchitec",
                "KEX_GOVERN_MYARCHITEC_EXEC", "false",
                "KEX_GOVERN_MYARCHITEC_REVIEW", "false"));
        McpAuthProperties auth = envBinder.bind("kex.mcp", McpAuthProperties.class).get();
        assertThat(auth.bearerTokens()).anySatisfy(token -> {
            assertThat(token.urlPrefix()).isEqualTo("http://myarchitec-mcp:8090");
            assertThat(token.token()).isEqualTo("jeton-myarchitec");
            assertThat(token.header()).isNull();
        });

        ToolInvocationPolicy relaxedPolicy = policy(envBinder);
        assertThat(relaxedPolicy.isGovernedOnly("myarchitec__run_static_analysis")).isFalse();
        assertThat(relaxedPolicy.isGovernedOnly("myarchitec__apply_human_review")).isFalse();
        assertThat(relaxedPolicy.isDenied("myarchitec__run_static_analysis")).isFalse();
    }

    @Test
    void les_competences_myarchitec_publiees_sur_kex_skills_sont_importees_en_revue() throws Exception {
        String auditMd = """
                ---
                name: software-architecture-audit
                description: Orchestre un audit d'architecture Java/.NET reproductible via Argos Architect MCP.
                ---

                # Audit d'architecture logicielle
                """;
        String specMd = """
                ---
                name: software-specification-discovery
                description: Découvre la topologie et génère les spécifications projet et techniques.
                ---

                # Software Specification Discovery
                """;
        String catalogue = "[" + entry("software-architecture-audit", auditMd) + ","
                + entry("software-specification-discovery", specMd) + "]";

        McpToolCatalog catalog = mock(McpToolCatalog.class);
        LearningRepository repository = mock(LearningRepository.class);
        List<LearningEntry> stored = new ArrayList<>();
        given(repository.list(eq("equipe"), eq("SKILL"), any())).willAnswer(inv -> List.copyOf(stored));
        willAnswer(inv -> stored.add(inv.getArgument(0))).given(repository).add(any());
        willReturn(List.of(new McpResourceContent("kex://skills", "application/json", catalogue, null)))
                .given(catalog).readResource("myarchitec", "kex://skills");
        given(catalog.readResource("myarchitec", "skill://software-architecture-audit/SKILL.md"))
                .willReturn(List.of(new McpResourceContent(
                        "skill://software-architecture-audit/SKILL.md", "text/markdown", auditMd, null)));
        given(catalog.readResource("myarchitec", "skill://software-specification-discovery/SKILL.md"))
                .willReturn(List.of(new McpResourceContent(
                        "skill://software-specification-discovery/SKILL.md", "text/markdown", specMd, null)));

        Clock clock = Clock.fixed(Instant.parse("2026-12-08T08:00:00Z"), ZoneId.of("UTC"));
        McpSkillImporter importer = new McpSkillImporter(catalog, new SkillsService(repository, clock),
                new ObjectMapper(), clock);

        McpSkillImporter.Report report = importer.importFrom("equipe", "myarchitec");

        assertThat(report.connection()).isEqualTo("myarchitec");
        assertThat(report.proposed()).isEqualTo(2);
        assertThat(stored).hasSize(2);
        assertThat(stored).allSatisfy(entry -> {
            assertThat(entry.status()).isEqualTo("PENDING");
            assertThat(entry.effectiveScope()).isEqualTo(SkillScope.DOMAIN);
        });
        assertThat(stored.getFirst().triggers()).containsExactly("software", "architecture", "audit");
        assertThat(new SkillsService(repository, clock).approved("equipe")).isEmpty();
    }

    private static String entry(String name, String markdown) throws Exception {
        byte[] bytes = markdown.getBytes(StandardCharsets.UTF_8);
        String uri = "skill://" + name + "/SKILL.md";
        String description = markdown.lines().filter(line -> line.startsWith("description: ")).findFirst()
                .map(line -> line.substring("description: ".length())).orElse("");
        String digest = "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        return """
                {"uri":"%s","frontmatter":{"name":"%s","description":"%s"},
                 "resources":[{"uri":"%s","digest":"%s","size":%d}]}""".formatted(
                uri, name, description.replace("\"", "\\\""), uri, digest, bytes.length);
    }
}
