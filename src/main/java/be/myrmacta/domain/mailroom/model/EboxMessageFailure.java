package be.myrmacta.domain.mailroom.model;

import java.time.Instant;
import java.util.Objects;

/**
 * TODO §165 (D-EBOX-FAILURE) — un message eBox que la lecture n'arrive pas à prendre en charge. {@code reason} est un code
 * court ({@code HTTP_403}, nom de classe), jamais le corps du message ni celui de l'exception.
 */
public record EboxMessageFailure(String registryId, String messageId, int failureCount, Instant lastFailureAt, String reason) {

    public EboxMessageFailure {
        Objects.requireNonNull(registryId, "registryId");
        Objects.requireNonNull(messageId, "messageId");
        Objects.requireNonNull(lastFailureAt, "lastFailureAt");
        Objects.requireNonNull(reason, "reason");
        if (failureCount < 1) {
            throw new IllegalArgumentException("failureCount must be at least 1");
        }
    }
}
