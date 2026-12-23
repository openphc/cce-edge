package org.openphc.cce.edge.sygnal.outbox;

import java.time.OffsetDateTime;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * A row of {@code sygnal_outbox}: one flag to one receiver (sygnal-exchange.md section 4).
 *
 * @param payload the whole {@code sygnal/deviation/flag} message. The sender sets its
 *                {@code context.receiverUri}; its {@code messageId} never changes, retries included
 */
public record OutboxRow(
        UUID id,
        UUID deviationId,
        String participantId,
        String receiverId,
        JsonNode payload,
        Status status,
        FailureReason failureReason,
        int attempts,
        OffsetDateTime nextAttemptAt,
        Integer lastStatusCode,
        OffsetDateTime createdAt,
        OffsetDateTime sentAt) {

    public enum Status {
        PENDING, SENT, FAILED
    }

    /** Why a {@code FAILED} row failed. A {@code FAILED} row is final. */
    public enum FailureReason {
        /** The receiver has no live record in the network's registry. Nothing was sent. */
        NOT_REGISTERED,
        /** The receiver's side refused the flag: a 4xx other than 408 or 429, or a 2xx carrying a Nack. */
        REFUSED,
        /** No attempt succeeded within {@code cce.edge.outbox.maxAttempts}. */
        GAVE_UP
    }
}
