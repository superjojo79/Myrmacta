package be.myrmacta.infrastructure.persistence.mailroom;

import be.myrmacta.domain.mailroom.model.EboxMessageFailure;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/** TODO §165 (D-EBOX-FAILURE) — échecs de lecture d'un message eBox (changeset 057). */
@Entity
@Table(name = "ebox_message_failure")
class EboxMessageFailureJpaEntity {

    @Id
    @Column(nullable = false)
    private UUID id;

    @Column(name = "tenant_id", nullable = false, length = 64)
    private String tenantId;

    @Column(name = "connector_instance_id", nullable = false)
    private UUID connectorInstanceId;

    @Column(name = "enterprise_number", nullable = false, length = 10)
    private String enterpriseNumber;

    @Column(name = "registry_id", nullable = false, length = 50)
    private String registryId;

    @Column(name = "message_id", nullable = false, length = 200)
    private String messageId;

    @Column(name = "failure_count", nullable = false)
    private int failureCount;

    @Column(name = "last_failure_at", nullable = false)
    private Instant lastFailureAt;

    @Column(name = "last_reason", nullable = false, length = 40)
    private String reason;

    protected EboxMessageFailureJpaEntity() {}

    EboxMessageFailure toDomain() {
        return new EboxMessageFailure(registryId, messageId, failureCount, lastFailureAt, reason);
    }
}
