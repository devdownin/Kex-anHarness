// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.tools;

import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ToolOutputScrubberTest {

    final ToolOutputScrubber scrubber = new ToolOutputScrubber();

    @Test
    void masque_secrets_et_donnees_personnelles_en_gardant_le_contexte() {
        String raw = """
                {"user":"jeanne.dupont@example.org","password":"Hunter2!x","api_key":"abcd1234"}
                Authorization: Bearer abcdefghijklmnop0123456789
                jdbc url postgres://svc:S3cr3tP4ss@db.internal:5432/orders
                cle sk-or-v1-0123456789abcdefghijklmnop aws AKIAABCDEFGHIJKLMNOP
                jwt eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.dozjgNryP4J3jVmNHl0w5N_XgL0n3I9PlFUP0THsR8U
                carte 4111 1111 1111 1111 iban FR76 3000 6000 0112 3456 7890 189
                -----BEGIN RSA PRIVATE KEY-----
                MIIEowIBAAKCAQEA
                -----END RSA PRIVATE KEY-----
                """;

        ToolOutputScrubber.Result result = scrubber.scrub(raw);

        assertThat(result.scrubbed()).isTrue();
        assertThat(result.text()).doesNotContain("jeanne.dupont", "Hunter2", "abcd1234", "abcdefghijklmnop0123",
                "S3cr3tP4ss", "sk-or-v1", "AKIAABCDEF", "eyJhbGci", "4111 1111", "FR76 3000", "MIIEowIBAAKCAQEA");
        assertThat(result.text()).contains("\"password\":\"[MASQUÉ:secret]\"", "Bearer [MASQUÉ:authorization]",
                "postgres://svc:[MASQUÉ:url_credentials]@db.internal", "[MASQUÉ:private_key]");
        assertThat(result.masked()).containsKeys("email", "secret", "authorization", "url_credentials", "api_key", "jwt",
                "card", "iban", "private_key");
    }

    @Test
    void laisse_intacts_les_nombres_qui_ressemblent_sans_cle_de_controle_valide() {
        String raw = "offset 1234567890123456 partition 3 lag 86530 iban FR76 3000 6000 0112 3456 7890 180";

        ToolOutputScrubber.Result result = scrubber.scrub(raw);

        assertThat(result.text()).isEqualTo(raw);
        assertThat(result.scrubbed()).isFalse();
        assertThat(scrubber.scrub(null).text()).isEmpty();
        assertThat(scrubber.scrub("").masked()).isEmpty();
        assertThat(ToolOutputScrubber.validIban("FR76-3000")).isFalse();
        assertThat(ToolOutputScrubber.validIban("FR76 3000 6000 0112 3456 7890 1*9")).isFalse();
        assertThat(ToolOutputScrubber.luhn("411111111111")).isFalse();
    }

    @Test
    void la_politique_masque_avant_de_tronquer_et_refuse_encore_ce_que_loperateur_interdit() {
        var policy = new ToolInvocationPolicy(new ToolControlProperties(false, 3, 256, 1000, Map.of(),
                List.of("SECRET-[0-9]+")), new ObjectMapper());
        policy.scrubber(scrubber);
        String secret = "password=" + "p".repeat(40);

        String bounded = policy.boundResult("read", "x".repeat(150) + secret + "y".repeat(150));

        // La troncature coupe au milieu de la valeur : sans masquage préalable, un fragment sortirait.
        assertThat(bounded).doesNotContain("pppp").contains("TRUNCATED");
        assertThat(policy.boundResult("read", "contact a@b.fr")).isEqualTo("contact [MASQUÉ:email]");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> policy.boundResult("read", "SECRET-1 a@b.fr"))
                .isInstanceOf(SecurityException.class);
    }
}
