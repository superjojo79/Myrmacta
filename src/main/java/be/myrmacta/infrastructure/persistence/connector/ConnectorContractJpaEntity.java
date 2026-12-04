package be.myrmacta.infrastructure.persistence.connector;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/** TODO §158 : une révision du contrat d'une instance ; le contenu est un texte JSON ({@code schemas}, {@code operations}). */
@Entity
@Table(name = "connector_contract")
class ConnectorContractJpaEntity {

    @Id
    @Column(name = "id", nullable = false)
    private UUID id;

    @Column(name = "tenant_id", nullable = false, length = 64)
    private String tenantId;

    @Column(name = "instance_id", nullable = false)
    private UUID instanceId;

    @Column(name = "revision", nullable = false)
    private int revision;

    @Column(name = "active", nullable = false)
    private boolean active;

    @Column(name = "content", nullable = false, columnDefinition = "text")
    private String content;

    @Column(name = "sha256", nullable = false, length = 64)
    private String sha256;

    @Column(name = "operation_count", nullable = false)
    private int operationCount;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "created_by", nullable = false, length = 255)
    private String createdBy;

    protected ConnectorContractJpaEntity() {}

    ConnectorContractJpaEntity(
            UUID id,
            String tenantId,
            UUID instanceId,
            int revision,
            boolean active,
            String content,
            String sha256,
            int operationCount,
            Instant createdAt,
            String createdBy) {
        this.id = id;
        this.tenantId = tenantId;
        this.instanceId = instanceId;
        this.revision = revision;
        this.active = active;
        this.content = content;
        this.sha256 = sha256;
        this.operationCount = operationCount;
        this.createdAt = createdAt;
        this.createdBy = createdBy;
    }

    UUID instanceId() { return instanceId; }
    String tenantId() { return tenantId; }
    int revision() { return revision; }
    boolean active() { return active; }
    String content() { return content; }
    String sha256() { return sha256; }
    Instant createdAt() { return createdAt; }
    String createdBy() { return createdBy; }

    void deactivate() {
        this.active = false;
    }
}
