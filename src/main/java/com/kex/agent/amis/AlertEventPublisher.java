// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors
package com.kex.agent.amis;

import com.kex.agent.amis.AmisModels.OutboxRecord;

/**
 * Abstraction transport de l'Outbox AMIS (§12.1) : implémentée en mode PostgreSQL/in-process par
 * défaut ou sur Kafka (opt-in via {@link KafkaAlertEventPublisher}).
 */
public interface AlertEventPublisher {

    record PublishResult(boolean delivered, boolean retryable, String error) {
        public static PublishResult ok() {
            return new PublishResult(true, false, null);
        }

        public static PublishResult retryableError(String error) {
            return new PublishResult(false, true, error);
        }

        public static PublishResult permanentError(String error) {
            return new PublishResult(false, false, error);
        }
    }

    PublishResult publish(OutboxRecord record);
}
