// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.amis;

import java.net.URI;
import java.time.Instant;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Réception des webhooks AMIS ({@code POST /api/v1/ingestion/webhooks/{endpointId}}, §6 & §14.2).
 * Retourne {@code 202 Accepted} uniquement après persistance durable, ou une réponse RFC 9457
 * ({@code application/problem+json}) avec {@code correlationId} et {@code errorCode}.
 */
@RestController
@RequestMapping("/api/v1/ingestion/webhooks")
@ConditionalOnProperty(prefix = "kex.agent.amis", name = "enabled", havingValue = "true")
public final class AmisWebhookController {

    public record AcceptedReceipt(
            String notificationId,
            Instant receivedAt,
            int truncatedBySender,
            int overflowCount) {}

    private final WebhookIngestionService ingestion;

    public AmisWebhookController(WebhookIngestionService ingestion) {
        this.ingestion = ingestion;
    }

    @PostMapping("/{endpointId}")
    public ResponseEntity<?> receive(
            @PathVariable String endpointId,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = "X-Argos-Timestamp", required = false) String hmacTimestamp,
            @RequestHeader(value = "X-Argos-Signature", required = false) String hmacSignature,
            @RequestHeader(value = HttpHeaders.CONTENT_TYPE, required = false) String contentType,
            @RequestHeader(value = HttpHeaders.CONTENT_ENCODING, required = false) String contentEncoding,
            @RequestBody(required = false) byte[] rawBody,
            HttpServletRequest servletRequest) {

        WebhookIngestionService.IngestionOutcome outcome = ingestion.ingest(
                new WebhookIngestionService.InboundRequest(
                        endpointId,
                        authorization,
                        hmacTimestamp,
                        hmacSignature,
                        contentType,
                        contentEncoding,
                        servletRequest == null ? null : servletRequest.getRemoteAddr(),
                        rawBody == null ? new byte[0] : rawBody));

        if (outcome.accepted()) {
            return ResponseEntity.status(HttpStatus.ACCEPTED)
                    .body(new AcceptedReceipt(outcome.notificationId(), outcome.receivedAt(),
                            outcome.truncatedBySender(), outcome.overflowCount()));
        }

        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.valueOf(outcome.httpStatus()), outcome.detail());
        problem.setType(URI.create("urn:argos:amis:error:" + outcome.errorCode().toLowerCase()));
        problem.setProperty("errorCode", outcome.errorCode());
        problem.setProperty("correlationId", UUID.randomUUID().toString());

        ResponseEntity.BodyBuilder builder = ResponseEntity.status(outcome.httpStatus())
                .contentType(MediaType.APPLICATION_PROBLEM_JSON);
        if (outcome.retryAfterSeconds() != null) {
            builder.header(HttpHeaders.RETRY_AFTER, String.valueOf(outcome.retryAfterSeconds()));
        }
        return builder.body(problem);
    }
}
