// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import java.util.List;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AuditReportLinksTest {

    private static AuditReportLinks links(String base) {
        return new AuditReportLinks(new AuditReportProperties(base, "/audit-output"));
    }

    @Test
    void un_chemin_du_dossier_publie_devient_un_lien_encode() {
        var row = links("https://audit.example/reports").row("Rapport", "/audit-output/projet a/rapport été.docx");

        assertThat(row.get("href")).isEqualTo("https://audit.example/reports/projet%20a/rapport%20%C3%A9t%C3%A9.docx");
        assertThat(row.get("file")).isEqualTo("projet a/rapport été.docx");
    }

    @Test
    void un_chemin_qui_sort_du_dossier_ou_remonte_n_a_pas_de_lien() {
        AuditReportLinks links = links("http://localhost:8090/reports/");

        for (String path : List.of("/etc/passwd", "/audit-output/../etc/passwd", "/audit-output/a//b",
                "/audit-output/./x", "C:\\audit\\x.docx", "")) {
            assertThat(links.row("x", path).get("href")).as(path).isNull();
        }
        assertThat(links.row("x", "/etc/passwd").get("access")).isEqualTo("hors du dossier publié par Argos Architect");
        // Un chemin déjà relatif au dossier publié reste ouvrable.
        assertThat(links.row("x", "evidence/x.png").get("href")).isEqualTo("http://localhost:8090/reports/evidence/x.png");
    }

    @Test
    void seule_une_adresse_http_ou_https_est_une_base() {
        assertThat(links("javascript:alert(1)").configured()).isFalse();
        assertThat(links("file:///audit-output").configured()).isFalse();
        assertThat(links("pas une adresse").configured()).isFalse();
        assertThat(links("").configured()).isFalse();
        assertThat(links("http://localhost:8090/reports").configured()).isTrue();
        assertThat(links("javascript:alert(1)").row("x", "/audit-output/a.html").get("href")).isNull();
    }

    @Test
    void le_dossier_publie_par_defaut_est_celui_de_l_image() {
        assertThat(new AuditReportProperties(null, null).outputRoot()).isEqualTo("/audit-output");
        assertThat(new AuditReportProperties(" http://h/reports/ ", "/out").baseUrl()).isEqualTo("http://h/reports/");
    }

    @Test
    void le_relais_l_emporte_et_signe_le_dossier_du_fichier() {
        AuditReportProperties properties = new AuditReportProperties("https://audit.example/reports", "/audit-output",
                "http://myarchitec:8090/reports/", "jeton", null, "cle", null, null);
        AuditReportTickets tickets = new AuditReportTickets(properties);
        AuditReportLinks links = new AuditReportLinks(properties, tickets);

        String href = (String) links.row("Portail", "/audit-output/run 1/audit-dashboard.html").get("href");

        assertThat(href).startsWith(AuditReportLinks.RELAY_PATH).endsWith("/run%201/audit-dashboard.html")
                .doesNotContain("jeton");
        String ticket = href.substring(AuditReportLinks.RELAY_PATH.length(), href.indexOf('/', AuditReportLinks.RELAY_PATH.length()));
        assertThat(tickets.verify(ticket)).isEqualTo(new AuditReportTickets.Valid("run 1"));
        // À la racine du dossier publié, le ticket couvre la racine.
        String root = (String) links.row("x", "/audit-output/index.html").get("href");
        String rootTicket = root.substring(AuditReportLinks.RELAY_PATH.length(), root.lastIndexOf('/'));
        assertThat(tickets.verify(rootTicket)).isEqualTo(new AuditReportTickets.Valid(""));
        assertThat(links.configured()).isTrue();
    }

    @Test
    void une_adresse_amont_qui_n_est_pas_http_ne_fait_pas_de_relais() {
        AuditReportLinks links = new AuditReportLinks(new AuditReportProperties("", "/audit-output",
                "file:///etc/", "", null, "", null, null));

        assertThat(links.configured()).isFalse();
        assertThat(links.row("x", "/audit-output/a.html").get("href")).isNull();
    }
}
