package be.myrmacta.infrastructure.persistence.promotion;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import java.io.Serializable;
import java.util.Objects;

/** Clé d'une interface applicative : le tenant et l'identifiant déclaré par son {@code app.yaml}. */
@Embeddable
class UiAppId implements Serializable {

    @Column(name = "tenant_id", nullable = false, length = 64)
    String tenantId;

    @Column(name = "app_id", nullable = false, length = 64)
    String appId;

    protected UiAppId() {}

    UiAppId(String tenantId, String appId) {
        this.tenantId = tenantId;
        this.appId = appId;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof UiAppId other && Objects.equals(tenantId, other.tenantId) && Objects.equals(appId, other.appId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(tenantId, appId);
    }
}
