package be.myrmacta.domain.dossier.model;

import java.util.Objects;

/** Droit d'un groupe d'utilisateurs sur un type de dossier : chaque membre en bénéficie. */
public record DossierTypeGroupAclEntry(
        String tenantId,
        String dossierTypeCode,
        String groupCode,
        DossierPermission permission
) {
    public DossierTypeGroupAclEntry {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(dossierTypeCode, "dossierTypeCode");
        Objects.requireNonNull(groupCode, "groupCode");
        Objects.requireNonNull(permission, "permission");
    }
}
