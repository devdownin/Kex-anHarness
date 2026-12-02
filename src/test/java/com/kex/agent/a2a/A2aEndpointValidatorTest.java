// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.a2a;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class A2aEndpointValidatorTest {

    private static A2aEndpointValidator validator(boolean allowPrivate, List<String> allowedHosts,
                                                  A2aEndpointValidator.HostResolver resolver) {
        var props = new A2aClientProperties("kex", Duration.ofSeconds(10), 65536, 1,
                allowPrivate, allowedHosts, ".kex/a2a.enc", "");
        return new A2aEndpointValidator(props, resolver);
    }

    @Test
    void accepte_https_public_et_refuse_http_identifiants_et_fragments() throws Exception {
        InetAddress publicIp = InetAddress.getByAddress("agent.example.com",
                new byte[] { 93, (byte) 184, (byte) 216, 34 });
        var v = validator(false, List.of(), host -> new InetAddress[] { publicIp });

        assertThat(v.validate("https://agent.example.com/a2a")).hasHost("agent.example.com");

        assertThatThrownBy(() -> v.validate("http://agent.example.com/a2a"))
                .isInstanceOf(A2aSecurityException.class).hasMessageContaining("HTTPS");
        assertThatThrownBy(() -> v.validate("https://user:pass@agent.example.com/a2a"))
                .isInstanceOf(A2aSecurityException.class).hasMessageContaining("identifiants");
        assertThatThrownBy(() -> v.validate("https://agent.example.com/a2a#frag"))
                .isInstanceOf(A2aSecurityException.class).hasMessageContaining("fragments");
        assertThatThrownBy(() -> v.validate(" "))
                .isInstanceOf(A2aSecurityException.class);
    }

    @Test
    void bloque_ssrf_loopback_prive_metadonnees_cgnat_et_ula_ipv6() throws Exception {
        List<byte[]> forbidden = List.of(
                new byte[] { 127, 0, 0, 1 },
                new byte[] { 10, 0, 0, 5 },
                new byte[] { (byte) 172, 16, 0, 1 },
                new byte[] { (byte) 192, (byte) 168, 1, 10 },
                new byte[] { (byte) 169, (byte) 254, (byte) 169, (byte) 254 },
                new byte[] { 100, 64, 0, 1 },
                new byte[] { 0, 0, 0, 0 },
                new byte[] { (byte) 0xfc, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1 });

        for (byte[] raw : forbidden) {
            InetAddress addr = InetAddress.getByAddress("evil.example", raw);
            var v = validator(false, List.of(), host -> new InetAddress[] { addr });
            assertThatThrownBy(() -> v.validate("https://evil.example/a2a"))
                    .isInstanceOf(A2aSecurityException.class)
                    .hasMessageContaining("SSRF");
        }
    }

    @Test
    void refuse_resolution_dns_echouee_et_autorise_hotes_internes_explicitement_listes() {
        var failing = validator(false, List.of(), host -> { throw new UnknownHostException(host); });
        assertThatThrownBy(() -> failing.validate("https://unknown.invalid/a2a"))
                .isInstanceOf(A2aSecurityException.class).hasMessageContaining("DNS");

        var allowlisted = validator(false, List.of("kex-forecast.internal"),
                host -> { throw new AssertionError("DNS non requis pour un hôte explicitement autorisé"); });
        assertThat(allowlisted.validate("http://kex-forecast.internal:8081")).hasPort(8081);

        // Réseau privé ouvert : la résolution a lieu, mais seulement pour écarter le lien local
        // et les métadonnées du nuage (A2aHardeningFollowUpTest) ; le loopback passe.
        var privateAllowed = validator(true, List.of(),
                host -> new java.net.InetAddress[] { java.net.InetAddress.getLoopbackAddress() });
        assertThat(privateAllowed.validate("http://127.0.0.1:8082")).hasHost("127.0.0.1");
    }
}
