// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.config;

import java.time.Duration;
import java.util.Map;

import com.kex.agent.knowledge.KnowledgeProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;

class LlmViewServiceTest {

    private MockEnvironment environment;
    private AgentProperties agentProperties;
    private KnowledgeProperties knowledgeProperties;
    private LlmViewService service;

    @BeforeEach
    void setUp() {
        environment = new MockEnvironment();
        agentProperties = new AgentProperties("prompt", 40, 4000, true, "secret", Map.of(), Map.of(), Map.of(), Duration.ofSeconds(120));
        knowledgeProperties = new KnowledgeProperties(false, 4, 0.6, "");
        service = new LlmViewService(environment, agentProperties, knowledgeProperties, new LocalModelProperties(""));
    }

    @Test
    void describes_anthropic_and_openai_providers() {
        environment.setProperty("spring.ai.model.chat", "anthropic");
        environment.setProperty("spring.ai.anthropic.base-url", "https://api.anthropic.com");
        environment.setProperty("spring.ai.anthropic.api-key", "sk-ant-test");
        environment.setProperty("spring.ai.anthropic.chat.options.model", "claude-3-5-sonnet");

        LlmView view = service.describe();

        assertThat(view.provider()).isEqualTo("anthropic");
        assertThat(view.model()).isEqualTo("claude-3-5-sonnet");
        assertThat(view.apiKeyPresent()).isTrue();
        assertThat(service.keyKnownMissing()).isFalse();

        // Missing key
        environment.setProperty("spring.ai.anthropic.api-key", "");
        assertThat(service.keyKnownMissing()).isTrue();
    }

    @Test
    void describes_openai_and_openrouter_gateways() {
        environment.setProperty("spring.ai.model.chat", "openai");
        environment.setProperty("spring.ai.openai.base-url", "https://openrouter.ai/api/v1");
        environment.setProperty("spring.ai.openai.api-key", "sk-or-v1-test");
        environment.setProperty("spring.ai.openai.chat.options.model", "openai/gpt-4o");

        LlmView view = service.describe();

        assertThat(view.provider()).isEqualTo("openai");
        assertThat(view.label()).isEqualTo("OpenRouter");
        assertThat(view.gateway()).isTrue();
        assertThat(view.apiKeyVariable()).isEqualTo("OPENROUTER_API_KEY");
    }

    @Test
    void distingue_openai_direct_et_google_gemini_comme_fournisseurs_directs() {
        environment.setProperty("spring.ai.model.chat", "openai");
        environment.setProperty("spring.ai.openai.base-url", "https://api.openai.com/v1");
        environment.setProperty("spring.ai.openai.api-key", "sk-openai-test");
        environment.setProperty("spring.ai.openai.chat.options.model", "gpt-4o");

        LlmView openai = service.describe();
        assertThat(openai.label()).isEqualTo("OpenAI");
        assertThat(openai.gateway()).isFalse();
        assertThat(openai.apiKeyVariable()).isEqualTo("OPENAI_API_KEY");
        assertThat(openai.warnings()).noneMatch(w -> w.contains("Passerelle hébergée"));

        environment.setProperty("spring.ai.openai.base-url", "https://generativelanguage.googleapis.com/v1beta/openai");
        environment.setProperty("spring.ai.openai.api-key", "");
        environment.setProperty("spring.ai.openai.chat.options.model", "gemini-2.5-flash");

        LlmView gemini = service.describe();
        assertThat(gemini.label()).isEqualTo("Google Gemini");
        assertThat(gemini.gateway()).isFalse();
        assertThat(gemini.apiKeyPresent()).isFalse();
        assertThat(gemini.apiKeyVariable()).isEqualTo("GEMINI_API_KEY");
        assertThat(gemini.warnings()).anyMatch(w -> w.contains("GEMINI_API_KEY"));
        assertThat(gemini.warnings()).noneMatch(w -> w.contains("Passerelle hébergée"));

        environment.setProperty("spring.ai.openai.base-url", "https://api.mistral.ai/v1");
        environment.setProperty("spring.ai.openai.api-key", "mistral-test");
        environment.setProperty("spring.ai.openai.chat.options.model", "mistral-large-latest");

        LlmView mistral = service.describe();
        assertThat(mistral.label()).isEqualTo("Mistral AI");
        assertThat(mistral.gateway()).isFalse();
        assertThat(mistral.apiKeyPresent()).isTrue();
        assertThat(mistral.apiKeyVariable()).isEqualTo("MISTRAL_API_KEY");
        assertThat(mistral.warnings()).noneMatch(w -> w.contains("Passerelle hébergée"));
    }

    /**
     * {@code kex.models.local-provider} passe par {@link LocalModelProperties}, pas par une
     * lecture brute de l'{@code Environment} : un nom mal orthographié échouerait ici à la
     * liaison, plutôt qu'à silencieusement rendre « Passerelle compatible OpenAI ».
     */
    @Test
    void nomme_le_runtime_local_derriere_le_fournisseur_openai() {
        LlmViewService ollama = new LlmViewService(environment, agentProperties, knowledgeProperties,
                new LocalModelProperties("ollama"));
        environment.setProperty("spring.ai.model.chat", "openai");
        environment.setProperty("spring.ai.openai.base-url", "http://localhost:11434/v1");
        environment.setProperty("spring.ai.openai.api-key", "kex-local");

        LlmView view = ollama.describe();

        assertThat(view.label()).isEqualTo("Ollama (API locale)");
        assertThat(view.gateway()).isFalse();
        assertThat(view.apiKeyVariable()).isEqualTo("OLLAMA_API_KEY (facultative)");
    }

    @Test
    void un_serveur_local_compatible_openai_n_est_pas_une_passerelle_hebergee() {
        // llama-server derrière le service Compose `llama-cpp` : rien ne quitte la machine, et le dire
        // dans la console comme dans les journaux serait affirmer le contraire du fait.
        for (String url : new String[] {"http://llama-cpp:8080/v1", "http://localhost:8083/v1", "http://127.0.0.1:8083/v1",
                "http://[::1]:8083/v1", "http://192.168.1.20:8000/v1", "http://10.0.0.5/v1", "http://172.20.0.2:8080/v1",
                "http://gpu-box.local:8000/v1", "http://host.docker.internal:11434/v1"}) {
            environment.setProperty("spring.ai.model.chat", "openai");
            environment.setProperty("spring.ai.openai.base-url", url);
            environment.setProperty("spring.ai.openai.api-key", "local-llm-no-key");

            LlmView view = service.describe();

            // Son catalogue reste lisible (`gateway`), mais il n'est pas un tiers (`local`).
            assertThat(view.gateway()).as(url).isTrue();
            assertThat(view.local()).as(url).isTrue();
            assertThat(view.label()).as(url).isEqualTo("API locale compatible OpenAI");
            assertThat(view.warnings()).as(url).noneMatch(w -> w.contains("quittent la machine"));
        }
    }

    @Test
    void une_adresse_publique_reste_une_passerelle_hebergee() {
        // Le piège inverse : 172.32.x est public (le privé s'arrête à 172.31), un nom à point aussi.
        for (String url : new String[] {"https://gateway.example.com/v1", "http://172.32.0.1/v1", "http://8.8.8.8/v1",
                "http://192.169.0.1/v1", "https://openrouter.ai.evil.example/v1"}) {
            environment.setProperty("spring.ai.model.chat", "openai");
            environment.setProperty("spring.ai.openai.base-url", url);
            environment.setProperty("spring.ai.openai.api-key", "k");

            LlmView view = service.describe();

            assertThat(view.gateway()).as(url).isTrue();
            assertThat(view.local()).as(url).isFalse();
            assertThat(view.warnings()).as(url).anyMatch(w -> w.contains("quittent la machine"));
        }
    }

    @Test
    void describes_task_routing() {
        environment.setProperty("kex.models.enabled", "true");
        environment.setProperty("kex.models.routes.chat[0]", "m1");
        environment.setProperty("kex.models.endpoints.m1.provider", "OPENAI");
        environment.setProperty("kex.models.endpoints.m1.baseUrl", "https://api.openai.com/v1");
        environment.setProperty("kex.models.endpoints.m1.apiKey", "key1");
        environment.setProperty("kex.models.endpoints.m1.model", "gpt-4o");

        LlmView view = service.describe();

        assertThat(view.provider()).isEqualTo("routing");
        assertThat(view.label()).isEqualTo("Routage par tâche");
        assertThat(view.model()).isEqualTo("gpt-4o");
        assertThat(view.routing()).isNotNull();
        assertThat(view.routing().routes()).containsEntry("CHAT", java.util.List.of("m1"));
        assertThat(view.routing().endpoints()).hasSize(1);
        assertThat(service.keyKnownMissing()).isFalse();
    }

    @Test
    void expose_les_reglages_shadow_et_canary_dans_la_vue_routage() {
        environment.setProperty("kex.models.enabled", "true");
        environment.setProperty("kex.models.routes.chat[0]", "primary");
        environment.setProperty("kex.models.routes.sql[0]", "primary");
        environment.setProperty("kex.models.endpoints.primary.provider", "OPENAI");
        environment.setProperty("kex.models.endpoints.primary.baseUrl", "https://api.openai.com/v1");
        environment.setProperty("kex.models.endpoints.primary.apiKey", "key1");
        environment.setProperty("kex.models.endpoints.primary.model", "gpt-4o");
        environment.setProperty("kex.models.endpoints.cand.provider", "VLLM");
        environment.setProperty("kex.models.endpoints.cand.baseUrl", "http://127.0.0.1:8083/v1");
        environment.setProperty("kex.models.endpoints.cand.apiKey", "kex-local");
        environment.setProperty("kex.models.endpoints.cand.model", "gemma-4-e4b-it");
        environment.setProperty("kex.models.shadow.enabled", "true");
        environment.setProperty("kex.models.shadow.endpoint", "cand");
        environment.setProperty("kex.models.shadow.sampleRate", "0.15");
        environment.setProperty("kex.models.shadow.tasks[0]", "SQL");
        environment.setProperty("kex.models.canary.endpoint", "cand");
        environment.setProperty("kex.models.canary.ratio", "0.25");
        environment.setProperty("kex.models.canary.tenants[0]", "ops");
        environment.setProperty("kex.models.canary.tasks[0]", "REASONING");

        LlmView view = service.describe();

        assertThat(view.routing()).isNotNull();
        assertThat(view.routing().shadow()).satisfies(shadow -> {
            assertThat(shadow.enabled()).isTrue();
            assertThat(shadow.endpoint()).isEqualTo("cand");
            assertThat(shadow.sampleRate()).isEqualTo(0.15);
            assertThat(shadow.tasks()).containsExactly("SQL");
        });
        assertThat(view.routing().canary()).satisfies(canary -> {
            assertThat(canary.active()).isTrue();
            assertThat(canary.endpoint()).isEqualTo("cand");
            assertThat(canary.ratio()).isEqualTo(0.25);
            assertThat(canary.tenants()).containsExactly("ops");
            assertThat(canary.tasks()).containsExactly("REASONING");
        });
    }

    @Test
    void retrouve_le_routeur_sous_la_compaction_et_le_budget() {
        // Avec la compaction, BudgetConfig enveloppe le routeur : une recherche par type ne le
        // trouvait plus, et la vue perdait l'état des disjoncteurs sans le dire.
        environment.setProperty("kex.models.enabled", "true");
        environment.setProperty("kex.models.routes.chat[0]", "m1");
        environment.setProperty("kex.models.endpoints.m1.provider", "VLLM");
        environment.setProperty("kex.models.endpoints.m1.baseUrl", "http://127.0.0.1:8000/v1");
        environment.setProperty("kex.models.endpoints.m1.model", "local");
        var props = org.springframework.boot.context.properties.bind.Binder.get(environment)
                .bind("kex.models", LlmRoutingProperties.class).get();
        var registry = io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry.ofDefaults();
        var router = new RoutingChatModel(props, Map.of("m1", org.mockito.Mockito.mock(
                org.springframework.ai.chat.model.ChatModel.class)), registry, null);
        registry.circuitBreaker("kex-model-m1").transitionToOpenState();
        var wrapped = new com.kex.agent.harness.ContextManagingChatModel(
                new BudgetedChatModel(router, () -> null), () -> null);
        assertThat(RoutingChatModel.find(wrapped)).isSameAs(router);

        var beans = new org.springframework.beans.factory.support.StaticListableBeanFactory();
        beans.addBean("chatModel", wrapped);
        var view = new LlmViewService(environment, agentProperties, knowledgeProperties, new LocalModelProperties(""),
                beans.getBeanProvider(org.springframework.ai.chat.model.ChatModel.class)).describe();
        assertThat(view.routing().endpoints().getFirst().circuitState()).isEqualTo("OPEN");
    }

    @Test
    void signale_une_route_dont_les_delais_cumules_depassent_le_plafond_de_l_echange() {
        environment.setProperty("kex.models.enabled", "true");
        environment.setProperty("kex.models.routes.chat[0]", "a");
        environment.setProperty("kex.models.routes.chat[1]", "b");
        environment.setProperty("kex.models.routes.chat[2]", "c");
        for (String name : java.util.List.of("a", "b", "c")) {
            environment.setProperty("kex.models.endpoints." + name + ".provider", "VLLM");
            environment.setProperty("kex.models.endpoints." + name + ".baseUrl", "http://127.0.0.1:8000/v1");
            environment.setProperty("kex.models.endpoints." + name + ".model", name);
        }
        // Trois destinations à 45 s par défaut : 135 s, au-delà des 120 s de l'échange.
        assertThat(service.describe().warnings()).anySatisfy(warning -> assertThat(warning)
                .contains("kex.agent.request-timeout").contains("CHAT (a → b → c : 135s cumulés)"));

        environment.setProperty("kex.models.endpoints.c.timeout", "20s");
        assertThat(service.describe().warnings()).noneSatisfy(warning -> assertThat(warning)
                .contains("kex.agent.request-timeout"));
    }
}
