package be.myrmacta.infrastructure.persistence.promotion;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** L'interface applicative d'un tenant : une ligne, remplacée en bloc ({@code files} = JSON chemin -> texte). */
@Entity
@Table(name = "ui_app")
class UiAppJpaEntity {

    @Id
    @Column(name = "tenant_id", nullable = false, length = 64)
    String tenantId;

    @Column(name = "files", nullable = false)
    String files;

    @Column(name = "sha256", nullable = false, length = 64)
    String sha256;

    @Column(name = "version", nullable = false)
    int version;

    @Column(name = "updated_by", nullable = false, length = 128)
    String updatedBy;

    @Column(name = "updated_at", nullable = false)
    Instant updatedAt;
}
