package be.myrmacta.infrastructure.persistence.promotion;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import java.io.Serializable;
import java.util.Objects;

/** Clé d'un accès : le tenant, l'interface et le code du groupe autorisé. */
@Embeddable
class UiAppAccessId implements Serializable {

    @Column(name = "tenant_id", nullable = false, length = 64)
    String tenantId;

    @Column(name = "app_id", nullable = false, length = 64)
    String appId;

    @Column(name = "group_code", nullable = false, length = 64)
    String groupCode;

    protected UiAppAccessId() {}

    UiAppAccessId(String tenantId, String appId, String groupCode) {
        this.tenantId = tenantId;
        this.appId = appId;
        this.groupCode = groupCode;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof UiAppAccessId other && Objects.equals(tenantId, other.tenantId) && Objects.equals(appId, other.appId)
                && Objects.equals(groupCode, other.groupCode);
    }

    @Override
    public int hashCode() {
        return Objects.hash(tenantId, appId, groupCode);
    }
}
