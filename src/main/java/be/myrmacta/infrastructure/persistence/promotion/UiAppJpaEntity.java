package be.myrmacta.infrastructure.persistence.promotion;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Table;
import java.time.Instant;

/** Une interface applicative d'un tenant : une ligne par identifiant, remplacée en bloc ({@code files} = JSON chemin -> texte). */
@Entity
@Table(name = "ui_app")
class UiAppJpaEntity {

    @EmbeddedId
    UiAppId id;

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
