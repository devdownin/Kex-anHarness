// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.manifest;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kex.agent.supervision.LocalCycleLock;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Un vrai serveur HTTP qui répond comme le dépôt d'Argos (index JSON de nginx) : ce qui est en jeu
 * est la lecture de cet index et le critère de l'action — un merge publié pendant un arrêt de Kex est
 * rattrapé au redémarrage.
 */
class ManifestCatchUpTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String MTIME_OLD = "Wed, 09 Dec 2026 10:00:00 GMT";
    private static final String MTIME_NEW = "Thu, 10 Dec 2026 09:00:00 GMT";

    private final Map<String, String> files = new ConcurrentHashMap<>();
    private HttpServer server;
    private ManifestRepositoryClient client;
    private final ManifestService service = new ManifestService(new InMemoryManifestStore(), MAPPER,
            Clock.fixed(Instant.parse("2026-12-10T12:00:00Z"), ZoneOffset.UTC));
    private final LocalCycleLock lock = new LocalCycleLock();

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String body = files.get(exchange.getRequestURI().getPath());
            byte[] bytes = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(body == null ? 404 : 200, body == null ? -1 : bytes.length);
            if (body != null) {
                exchange.getResponseBody().write(bytes);
            }
            exchange.close();
        });
        server.start();
        client = new ManifestRepositoryClient("http://127.0.0.1:" + server.getAddress().getPort() + "/",
                Duration.ofSeconds(2), MAPPER);
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private void publish() throws IOException {
        files.put("/manifests/", "[{\"name\":\"order-service\",\"type\":\"directory\",\"mtime\":\"" + MTIME_NEW + "\"},"
                + "{\"name\":\"README\",\"type\":\"file\",\"mtime\":\"" + MTIME_NEW + "\"}]");
        files.put("/manifests/order-service/", "["
                + "{\"name\":\"c1.json\",\"type\":\"file\",\"mtime\":\"" + MTIME_OLD + "\"},"
                + "{\"name\":\"c2.json\",\"type\":\"file\",\"mtime\":\"" + MTIME_NEW + "\"},"
                + "{\"name\":\"c2.json.sigstore.json\",\"type\":\"file\",\"mtime\":\"" + MTIME_NEW + "\"}]");
        files.put("/manifests/order-service/c1.json", ManifestServiceTest.manifest("c1"));
        files.put("/manifests/order-service/c2.json", ManifestServiceTest.manifest("c2", "OrderPlaced"));
    }

    @Test
    void un_merge_publie_pendant_un_arret_est_rattrape_au_redemarrage() throws IOException {
        publish();

        ManifestCatchUp.Report report = new ManifestCatchUp(client, service, lock).run();

        assertThat(report.complete()).isTrue();
        assertThat(report.imported()).isEqualTo(2);
        assertThat(service.current()).singleElement().satisfies(m -> {
            assertThat(m.commit()).isEqualTo("c2");
            assertThat(m.origin()).isEqualTo(ManifestOrigin.CATCH_UP);
            assertThat(m.signature()).isEqualTo("/manifests/order-service/c2.json.sigstore.json");
            assertThat(m.publishedAt()).isEqualTo(Instant.parse("2026-12-10T09:00:00Z"));
        });
    }

    @Test
    void un_second_rattrapage_ne_relit_rien_de_connu() throws IOException {
        publish();
        ManifestCatchUp catchUp = new ManifestCatchUp(client, service, lock);
        catchUp.run();
        files.remove("/manifests/order-service/c1.json");

        ManifestCatchUp.Report again = catchUp.run();

        assertThat(again.imported()).isZero();
        assertThat(again.alreadyKnown()).isEqualTo(2);
        assertThat(again.complete()).isTrue();
    }

    /** Un dépôt injoignable ne prouve pas qu'il n'y avait rien à rattraper. */
    @Test
    void un_depot_injoignable_rend_un_rattrapage_incomplet() {
        ManifestCatchUp.Report report = new ManifestCatchUp(client, service, lock).run();

        assertThat(report.ran()).isTrue();
        assertThat(report.complete()).isFalse();
        assertThat(report.unreadable()).singleElement().asString().startsWith("/manifests/");
    }

    @Test
    void un_manifeste_illisible_ou_falsifie_est_signale_sans_arreter_les_autres() throws IOException {
        publish();
        files.put("/manifests/order-service/c1.json", "{\"schema_version\":\"1.0.0\"}");
        files.remove("/manifests/order-service/c2.json");

        ManifestCatchUp.Report report = new ManifestCatchUp(client, service, lock).run();

        assertThat(report.rejected()).singleElement().asString().contains("c1.json");
        assertThat(report.unreadable()).singleElement().asString().contains("c2.json");
        assertThat(report.complete()).isFalse();
    }

    @Test
    void un_rattrapage_deja_en_cours_ne_repart_pas() {
        lock.acquire();

        ManifestCatchUp.Report report = new ManifestCatchUp(client, service, lock).run();

        assertThat(report.ran()).isFalse();
    }

    @Test
    void le_client_refuse_un_chemin_hors_du_depot() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> client.fetch("http://ailleurs/x.json"))
                .isInstanceOf(IllegalArgumentException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> client.fetch("/manifests/../etc/passwd"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
