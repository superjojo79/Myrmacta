package be.myrmacta.infrastructure.persistence.promotion;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import java.time.Instant;
import java.util.UUID;
import org.springframework.data.domain.Persistable;

/** Persistable « neuf » à la construction : l'enregistrement fait un INSERT (la clé primaire départage deux envois), jamais un merge. */
@Entity
@Table(name = "ui_creation_key")
@IdClass(UiCreationKeyId.class)
class UiCreationKeyJpaEntity implements Persistable<UiCreationKeyId> {

    @Id
    @Column(name = "tenant_id", nullable = false, length = 64)
    private String tenantId;

    @Id
    @Column(name = "app_id", nullable = false, length = 64)
    private String appId;

    @Id
    @Column(name = "user_id", nullable = false, length = 255)
    private String userId;

    @Id
    @Column(name = "idempotency_key", nullable = false, length = 128)
    private String idempotencyKey;

    @Column(name = "dossier_type_code", nullable = false, length = 64)
    private String dossierTypeCode;

    @Column(name = "dossier_id")
    private UUID dossierId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Transient
    private boolean fresh;

    protected UiCreationKeyJpaEntity() {
        // JPA
    }

    UiCreationKeyJpaEntity(UiCreationKeyId id, String dossierTypeCode, Instant createdAt) {
        this.tenantId = id.tenantId;
        this.appId = id.appId;
        this.userId = id.userId;
        this.idempotencyKey = id.idempotencyKey;
        this.dossierTypeCode = dossierTypeCode;
        this.createdAt = createdAt;
        this.fresh = true;
    }

    @PostLoad
    @PostPersist
    void persisted() {
        fresh = false;
    }

    @Override
    public UiCreationKeyId getId() {
        return new UiCreationKeyId(tenantId, appId, userId, idempotencyKey);
    }

    @Override
    public boolean isNew() {
        return fresh;
    }

    String dossierTypeCode() {
        return dossierTypeCode;
    }

    UUID dossierId() {
        return dossierId;
    }

    void bind(UUID dossier) {
        this.dossierId = dossier;
    }
}
