// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.amis;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Tests end-to-end MockMvc sur le vrai contexte Spring Security : RBAC AMIS (§14–§15), lecture
 * brute réservée à {@code RAW_PAYLOAD_READER}, réception webhook {@code 202} et erreurs RFC 9457.
 */
@SpringBootTest(properties = {
        "kex.agent.amis.enabled=true",
        "kex.agent.api-keys.viewer-a=tok-viewer-a",
        "kex.agent.api-key-roles.viewer-a=MONITORING_VIEWER",
        "kex.agent.api-key-tenants.viewer-a=tenant-a",
        "kex.agent.api-keys.admin-a=tok-admin-a",
        "kex.agent.api-key-roles.admin-a=MONITORING_ADMIN",
        "kex.agent.api-key-tenants.admin-a=tenant-a",
        "kex.agent.api-keys.raw-a=tok-raw-a",
        "kex.agent.api-key-roles.raw-a=RAW_PAYLOAD_READER",
        "kex.agent.api-key-tenants.raw-a=tenant-a",
        "kex.agent.api-keys.op-a=tok-op-a",
        "kex.agent.api-key-roles.op-a=MONITORING_OPERATOR",
        "kex.agent.api-key-tenants.op-a=tenant-a",
        "kex.agent.api-keys.svc-a=tok-svc-a",
        "kex.agent.api-key-roles.svc-a=MONITORING_SERVICE",
        "kex.agent.api-key-tenants.svc-a=tenant-a",
        "kex.agent.api-keys.viewer-b=tok-viewer-b",
        "kex.agent.api-key-roles.viewer-b=MONITORING_VIEWER",
        "kex.agent.api-key-tenants.viewer-b=tenant-b"
})
@AutoConfigureMockMvc
class AmisSecurityAndMvcTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper mapper;

    @Test
    void rbac_isolation_webhook_202_et_lecture_brute_reservee_raw_payload_reader() throws Exception {
        String createBody = """
                {
                  "sourceKey": "am-mvc",
                  "name": "Alertmanager MVC",
                  "type": "ALERTMANAGER",
                  "environment": "PRODUCTION"
                }""";

        // MONITORING_VIEWER ne peut pas créer une source -> 403
        mvc.perform(post("/api/v1/monitoring/sources")
                        .header("Authorization", "Bearer tok-viewer-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody))
                .andExpect(status().isForbidden());

        // MONITORING_ADMIN crée la source -> 201 + endpoint opaque + secret émis
        String createdJson = mvc.perform(post("/api/v1/monitoring/sources")
                        .header("Authorization", "Bearer tok-admin-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        JsonNode created = mapper.readTree(createdJson);
        String endpointId = created.path("source").path("webhookEndpointId").asText();
        String webhookSecret = created.path("issuedWebhookSecret").asText();
        assertThat(endpointId).hasSizeGreaterThanOrEqualTo(32);

        // Webhook avec mauvais token -> 401 RFC 9457
        mvc.perform(post("/api/v1/ingestion/webhooks/" + endpointId)
                        .header("Authorization", "Bearer invalid")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));

        // Webhook valide Alertmanager v4 -> 202 Accepted
        String alertPayload = """
                {"version":"4","status":"firing","receiver":"ops","alerts":[
                  {"status":"firing","labels":{"alertname":"MvcLag","severity":"critical"},
                   "startsAt":"2026-12-27T05:00:00Z","endsAt":"0001-01-01T00:00:00Z"}]}""";
        String receiptJson = mvc.perform(post("/api/v1/ingestion/webhooks/" + endpointId)
                        .header("Authorization", "Bearer " + webhookSecret)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(alertPayload))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.notificationId").isNotEmpty())
                .andReturn().getResponse().getContentAsString();
        String notifId = mapper.readTree(receiptJson).path("notificationId").asText();

        // MONITORING_VIEWER du tenant-a voit l'alerte et la santé, mais tenant-b ne voit rien
        mvc.perform(get("/api/v1/monitoring/alerts")
                        .header("Authorization", "Bearer tok-viewer-a"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].alertName").value("MvcLag"));

        mvc.perform(get("/api/v1/monitoring/alerts")
                        .header("Authorization", "Bearer tok-viewer-b"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));

        // Lecture du payload brut refusée à MONITORING_VIEWER et même MONITORING_ADMIN -> 403
        mvc.perform(get("/api/v1/ingestion/notifications/" + notifId + "/payload")
                        .header("Authorization", "Bearer tok-admin-a"))
                .andExpect(status().isForbidden());

        // Autorisée uniquement à RAW_PAYLOAD_READER -> 200
        mvc.perform(get("/api/v1/ingestion/notifications/" + notifId + "/payload")
                        .header("Authorization", "Bearer tok-raw-a"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value("4"));

        // Santé AMIS
        mvc.perform(get("/api/v1/monitoring/health")
                        .header("Authorization", "Bearer tok-viewer-a"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalSources").value(1));
    }

    @Test
    void rbac_et_gardes_lot3_query_reconcile_et_facade_enf() throws Exception {
        // Crée une source Prometheus HTTPS (validation SSRF passe sur hôte public)
        String promBody = """
                {
                  "sourceKey": "prom-mvc",
                  "name": "Prometheus MVC",
                  "type": "PROMETHEUS",
                  "baseUrl": "https://93.184.216.34",
                  "environment": "PRODUCTION"
                }""";
        String promJson = mvc.perform(post("/api/v1/monitoring/sources")
                        .header("Authorization", "Bearer tok-admin-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(promBody))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String promId = mapper.readTree(promJson).path("source").path("id").asText();

        // MONITORING_VIEWER interdit sur /query et /reconcile et /requirements/evaluate -> 403
        mvc.perform(post("/api/v1/monitoring/sources/" + promId + "/query")
                        .header("Authorization", "Bearer tok-viewer-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"promql\":\"up{job=\\\"a\\\"}\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/monitoring/sources/" + promId + "/reconcile")
                        .header("Authorization", "Bearer tok-viewer-a"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/monitoring/requirements/evaluate")
                        .header("Authorization", "Bearer tok-viewer-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"requests\":[]}"))
                .andExpect(status().isForbidden());

        // MONITORING_OPERATOR bloqué par PromqlGuard sur {__name__=~".+"} -> 400 RFC 9457 PROMQL_REJECTED
        mvc.perform(post("/api/v1/monitoring/sources/" + promId + "/query")
                        .header("Authorization", "Bearer tok-op-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"promql\":\"{__name__=~\\\".+\\\"}\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("PROMQL_REJECTED"));

        // MONITORING_SERVICE autorisé sur /requirements/evaluate -> REJECTED_BY_GUARD sur métrique hors vocabulaire
        mvc.perform(post("/api/v1/monitoring/requirements/evaluate")
                        .header("Authorization", "Bearer tok-svc-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"requests":[{
                                  "requirementQueryId":"q-1",
                                  "sourceKey":"prom-mvc",
                                  "componentId":"orders",
                                  "metric":"free_promql",
                                  "unit":"%",
                                  "aggregation":"avg",
                                  "window":"5m"
                                }]}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].outcome").value("REJECTED_BY_GUARD"));
    }
}
