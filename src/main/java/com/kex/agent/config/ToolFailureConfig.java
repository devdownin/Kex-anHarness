// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.config;

import com.kex.agent.agent.ToolCallRecorder;
import com.kex.agent.harness.UntrustedText;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.DefaultToolDefinition;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.execution.DefaultToolExecutionExceptionProcessor;
import org.springframework.ai.tool.execution.ToolExecutionException;
import org.springframework.ai.tool.execution.ToolExecutionExceptionProcessor;
import org.springframework.ai.tool.resolution.ToolCallbackResolver;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Ce que le modèle lit quand un outil échoue ou n'existe pas. */
@Configuration(proxyBeanMethods = false)
class ToolFailureConfig {

    private static final int MAX_NAME_CHARACTERS = 80;

    /**
     * Le résolveur de repli, consulté quand le modèle nomme un outil absent de la demande. Il ne résout
     * RIEN : il rend un refus que le modèle peut lire. Sans lui, un nom inventé, ou celui d'un outil
     * réservé aux humains et cité par une compétence, interrompait toute la conversation.
     *
     * <p>Ce bean remplace celui de Spring AI, qui connaît tous les outils du contexte : avec
     * {@code spring.ai.tools.resolution.fallback.enabled}, celui-là exécuterait un outil retiré au modèle.
     * Ne jamais supprimer l'un sans l'autre ({@code ToolFailureConfigTest}).
     */
    @Bean
    ToolCallbackResolver refusingToolCallbackResolver() {
        return ToolFailureConfig::refusal;
    }

    /** Une erreur est aussi du texte venu du serveur : même balise de défiance que pour un résultat. */
    @Bean
    ToolExecutionExceptionProcessor untrustedToolExecutionExceptionProcessor() {
        ToolExecutionExceptionProcessor standard = DefaultToolExecutionExceptionProcessor.builder().build();
        return failure -> UntrustedText.wrap(failure.getToolDefinition().name(), standard.process(failure));
    }

    static ToolCallback refusal(String requested) {
        String name = UntrustedText.prefix(requested == null || requested.isBlank() ? "sans nom" : requested,
                MAX_NAME_CHARACTERS);
        ToolDefinition definition = DefaultToolDefinition.builder().name(name)
                .description("Outil indisponible").inputSchema("{\"type\":\"object\"}").build();
        return new ToolCallback() {
            @Override
            public ToolDefinition getToolDefinition() {
                return definition;
            }

            @Override
            public String call(String input) {
                return call(input, null);
            }

            @Override
            public String call(String input, ToolContext context) {
                return ToolCallRecorder.timed(context, name, () -> {
                    throw new ToolExecutionException(definition, new IllegalStateException(
                            "L'outil « " + name + " » n'existe pas ou n'est pas ouvert au modèle (il peut être réservé "
                                    + "à une validation humaine). Rien n'a été exécuté. Ne pas le rappeler : utiliser un "
                                    + "outil de la liste, ou dire à l'utilisateur ce qu'il doit faire lui-même."));
                });
            }
        };
    }
}
