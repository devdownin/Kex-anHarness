// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.ui;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AuditReportTicketsTest {

    private static final Instant NOW = Instant.parse("2026-12-08T10:00:00Z");

    private static AuditReportProperties properties(String key) {
        return new AuditReportProperties("", "/audit-output", "http://myarchitec:8090/reports/", "",
                Duration.ofMinutes(10), key, null, null);
    }

    private static AuditReportTickets at(Instant instant, String key) {
        return new AuditReportTickets(properties(key), Clock.fixed(instant, ZoneOffset.UTC));
    }

    @Test
    void un_ticket_vaut_pour_son_dossier_jusqu_a_son_echeance() {
        String ticket = at(NOW, "cle").issue("run 1");

        assertThat(at(NOW.plusSeconds(599), "cle").verify(ticket)).isEqualTo(new AuditReportTickets.Valid("run 1"));
        assertThat(at(NOW.plusSeconds(600), "cle").verify(ticket)).isEqualTo(new AuditReportTickets.Expired());
    }

    @Test
    void un_ticket_altere_ou_d_une_autre_cle_ne_vaut_rien() {
        String ticket = at(NOW, "cle").issue("run");
        String[] parts = ticket.split("\\.");
        String elargi = parts[0] + "." + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[0])
                + "." + parts[2];
        String prolonge = (Long.parseLong(parts[0]) + 3600) + "." + parts[1] + "." + parts[2];

        AuditReportTickets tickets = at(NOW, "cle");
        assertThat(tickets.verify(elargi)).as("dossier élargi à la racine").isEqualTo(new AuditReportTickets.Invalid());
        assertThat(tickets.verify(prolonge)).as("échéance repoussée").isEqualTo(new AuditReportTickets.Invalid());
        assertThat(at(NOW, "autre").verify(ticket)).isEqualTo(new AuditReportTickets.Invalid());
        for (String bad : new String[] {null, "", "a.b", "x.y.z", "1.!!.%%", "1.YQ.c2ln.extra", "9".repeat(600)}) {
            assertThat(tickets.verify(bad)).as(String.valueOf(bad)).isEqualTo(new AuditReportTickets.Invalid());
        }
    }

    @Test
    void sans_cle_declaree_chaque_processus_a_la_sienne() {
        AuditReportTickets first = new AuditReportTickets(properties(""));
        AuditReportTickets second = new AuditReportTickets(properties(""));

        String ticket = first.issue("");
        assertThat(first.verify(ticket)).isEqualTo(new AuditReportTickets.Valid(""));
        assertThat(second.verify(ticket)).isEqualTo(new AuditReportTickets.Invalid());
    }
}
