package be.myrmacta.infrastructure.persistence.promotion;

import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** Un groupe autorisé à ouvrir une interface applicative. */
@Entity
@Table(name = "ui_app_access")
class UiAppAccessJpaEntity {

    @EmbeddedId
    UiAppAccessId id;

    protected UiAppAccessJpaEntity() {}

    UiAppAccessJpaEntity(UiAppAccessId id) {
        this.id = id;
    }
}
