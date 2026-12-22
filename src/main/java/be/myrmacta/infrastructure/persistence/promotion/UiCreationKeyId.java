package be.myrmacta.infrastructure.persistence.promotion;

import java.io.Serializable;
import java.util.Objects;

final class UiCreationKeyId implements Serializable {

    String tenantId;
    String appId;
    String userId;
    String idempotencyKey;

    UiCreationKeyId() {}

    UiCreationKeyId(String tenantId, String appId, String userId, String idempotencyKey) {
        this.tenantId = tenantId;
        this.appId = appId;
        this.userId = userId;
        this.idempotencyKey = idempotencyKey;
    }

    @Override
    public boolean equals(Object o) {
        return this == o || o instanceof UiCreationKeyId that && Objects.equals(tenantId, that.tenantId)
                && Objects.equals(appId, that.appId) && Objects.equals(userId, that.userId)
                && Objects.equals(idempotencyKey, that.idempotencyKey);
    }

    @Override
    public int hashCode() {
        return Objects.hash(tenantId, appId, userId, idempotencyKey);
    }
}
