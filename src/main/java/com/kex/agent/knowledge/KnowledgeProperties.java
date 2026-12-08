// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.knowledge;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Base de connaissance interrogée avant chaque échange. Éteinte par défaut : elle exige un modèle
 * d'embeddings, donc une infrastructure que l'agent n'impose pas pour démarrer.
 */
@ConfigurationProperties("kex.agent.knowledge")
@Validated
public record KnowledgeProperties(

        @DefaultValue("false") boolean enabled,

        /** Nombre de passages injectés dans le prompt. Au-delà, on paie du contexte pour du bruit. */
        @DefaultValue("4") @Positive int topK,

        /** Seuil de similarité : un passage sans rapport vaut moins que pas de passage du tout. */
        @DefaultValue("0.6") @DecimalMin("0.0") @DecimalMax("1.0") double similarityThreshold,

        /** Fichier de persistance du magasin en mémoire. Vide : la connaissance meurt avec le processus. */
        @DefaultValue("") String storePath,
        @DefaultValue("default") @jakarta.validation.constraints.NotBlank String environment,
        @DefaultValue("P30D") java.time.Duration maxAge,

        /** Taille maximale du texte d'un document, en caractères : l'embedding se paie à l'ingestion. */
        @DefaultValue("20000") @Positive int maxDocumentChars,

        /** Documents par appel d'ingestion. */
        @DefaultValue("50") @Positive int maxDocumentsPerCall,

        /** Entrées de métadonnées par document. */
        @DefaultValue("32") @Positive int maxMetadataEntries,

        /** Taille maximale d'une valeur de métadonnée, en caractères. */
        @DefaultValue("1000") @Positive int maxMetadataValueChars) {
    public KnowledgeProperties(boolean enabled, int topK, double threshold, String path) {
        this(enabled, topK, threshold, path, "default", java.time.Duration.ofDays(30), 20000, 50, 32, 1000);
    }
    @org.springframework.boot.context.properties.bind.ConstructorBinding
    public KnowledgeProperties {
        if (maxAge == null || maxAge.isNegative() || maxAge.isZero()) throw new IllegalArgumentException("Fraîcheur positive requise");
    }
}
