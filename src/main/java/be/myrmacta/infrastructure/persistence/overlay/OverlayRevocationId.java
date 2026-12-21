package be.myrmacta.infrastructure.persistence.overlay;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import java.io.Serializable;
import java.util.Objects;

/** Clé d'une révocation : le tenant, la nature (KEY ou HASH) et la valeur révoquée. */
@Embeddable
class OverlayRevocationId implements Serializable {

    @Column(name = "tenant_id", nullable = false, length = 64)
    String tenantId;

    @Column(name = "kind", nullable = false, length = 8)
    String kind;

    @Column(name = "revoked_value", nullable = false, length = 64)
    String value;

    protected OverlayRevocationId() {}

    OverlayRevocationId(String tenantId, String kind, String value) {
        this.tenantId = tenantId;
        this.kind = kind;
        this.value = value;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof OverlayRevocationId other && Objects.equals(tenantId, other.tenantId) && Objects.equals(kind, other.kind)
                && Objects.equals(value, other.value);
    }

    @Override
    public int hashCode() {
        return Objects.hash(tenantId, kind, value);
    }
}
