// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.manifest;

import java.io.IOException;
import java.io.InputStream;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * L'empreinte doit être celle que MyArchitect calcule, à l'octet près : sinon chaque manifeste
 * exporté serait refusé. Les deux vecteurs viennent de {@code manifest_hash.py} — l'exemple d'Argos
 * et une variante qui en exerce les pièges (ordre des tableaux, NFD, chaîne non ASCII, petit nombre).
 */
class ManifestHashTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    static ObjectNode fixture(String name) throws IOException {
        try (InputStream in = ManifestHashTest.class.getResourceAsStream("/argos/" + name)) {
            return (ObjectNode) MAPPER.readTree(in);
        }
    }

    @Test
    void l_exemple_d_argos_redonne_l_empreinte_de_myarchitect() throws IOException {
        ObjectNode manifest = fixture("supervision-manifest.json");

        assertThat(ManifestHash.contentHash(manifest)).isEqualTo(manifest.get("content_hash").asText())
                .isEqualTo("sha256:5f4ac75d2a652467086046f14829b991fe5609af133d24c76b45dc36d56cf8a6");
    }

    @Test
    void la_variante_aux_pieges_redonne_aussi_l_empreinte_de_myarchitect() throws IOException {
        ObjectNode manifest = fixture("supervision-manifest-quirks.json");

        assertThat(ManifestHash.contentHash(manifest))
                .isEqualTo("sha256:017b64881a56ea59b68dbb814d2f5ddf1cf69f0a441f1d03e3431f09465b5f5f");
    }

    @Test
    void tous_les_vecteurs_canoniques_d_argos_donnent_la_meme_empreinte() throws IOException {
        ObjectNode vectorsDoc = fixture("manifest-hash-vectors.json");
        JsonNode vectors = vectorsDoc.get("vectors");
        assertThat(vectors).isNotNull();
        assertThat(vectors.size()).isGreaterThanOrEqualTo(3);
        for (JsonNode entry : vectors) {
            String id = entry.get("id").asText();
            String expected = entry.get("expected_content_hash").asText();
            assertThat(ManifestHash.contentHash(entry.get("manifest")))
                    .as("Vecteur canonique Argos %s", id)
                    .isEqualTo(expected);
        }
    }

    @Test
    void l_ordre_des_tableaux_et_les_citations_ne_changent_pas_l_empreinte() throws IOException {
        ObjectNode manifest = fixture("supervision-manifest.json");
        String before = ManifestHash.contentHash(manifest);

        ArrayNode nfrs = (ArrayNode) manifest.get("nfrs");
        JsonNode first = nfrs.remove(0);
        nfrs.add(first);
        ((ObjectNode) manifest.at("/kafka/produces/0")).put("source", "Ailleurs.java:7");
        ((ObjectNode) manifest.get("source")).put("commit", "autre-commit");
        ((ObjectNode) manifest.get("component")).put("owner", "autre-equipe");

        assertThat(ManifestHash.contentHash(manifest)).isEqualTo(before);
    }

    @Test
    void un_renommage_change_l_empreinte() throws IOException {
        ObjectNode manifest = fixture("supervision-manifest.json");
        String before = ManifestHash.contentHash(manifest);

        ((ObjectNode) manifest.get("component")).put("component_id", "order-api");

        assertThat(ManifestHash.contentHash(manifest)).isNotEqualTo(before);
    }

    @ParameterizedTest
    @CsvSource({"2000,2000", "0.8,0.8", "1e21,1e+21", "1e-7,1e-7", "0.000001,0.000001",
            "123456789012345680000,123456789012345680000", "-0.5,-0.5", "1.5e300,1.5e+300", "5e-324,5e-324",
            "0,0", "100.0,100", "0.1,0.1", "0.3,0.3", "1e-6,0.000001", "9007199254740993,9007199254740992"})
    void les_nombres_s_ecrivent_comme_en_ecmascript(double value, String expected) {
        assertThat(ManifestHash.esNumber(value)).isEqualTo(expected);
    }

    @Test
    void les_chaines_s_echappent_comme_json_dumps() throws IOException {
        JsonNode value = MAPPER.readTree("{\"b\":\"a\\\"\\\\\\n\\u0001é\",\"a\":[true,null]}");

        assertThat(ManifestHash.canonicalize(value)).isEqualTo("{\"a\":[true,null],\"b\":\"a\\\"\\\\\\n\\u0001é\"}");
    }
}
