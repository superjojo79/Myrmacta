package be.myrmacta.infrastructure.persistence.overlay;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.Instant;

/** Une clé ou une empreinte de module révoquée par l'administration. */
@Entity
@Table(name = "overlay_revocation")
class OverlayRevocationJpaEntity {

    @EmbeddedId
    OverlayRevocationId id;

    @Column(name = "revoked_at", nullable = false)
    Instant revokedAt;

    protected OverlayRevocationJpaEntity() {}

    OverlayRevocationJpaEntity(OverlayRevocationId id, Instant revokedAt) {
        this.id = id;
        this.revokedAt = revokedAt;
    }
}
