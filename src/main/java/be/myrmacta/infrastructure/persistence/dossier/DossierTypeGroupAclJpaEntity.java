package be.myrmacta.infrastructure.persistence.dossier;

import be.myrmacta.domain.dossier.model.DossierPermission;
import be.myrmacta.domain.dossier.model.DossierTypeGroupAclEntry;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.util.UUID;

@Entity
@Table(
        name = "dossier_type_group_acl",
        uniqueConstraints = @UniqueConstraint(
                name = "uq_dossier_type_group_acl",
                columnNames = {"tenant_id", "dossier_type_code", "group_code"}))
class DossierTypeGroupAclJpaEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(nullable = false)
    private UUID id;

    @Column(name = "tenant_id", nullable = false, length = 64)
    private String tenantId;

    @Column(name = "dossier_type_code", nullable = false, length = 64)
    private String dossierTypeCode;

    @Column(name = "group_code", nullable = false, length = 64)
    private String groupCode;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private DossierPermission permission;

    protected DossierTypeGroupAclJpaEntity() {
        // JPA
    }

    static DossierTypeGroupAclJpaEntity fromDomain(DossierTypeGroupAclEntry entry) {
        DossierTypeGroupAclJpaEntity entity = new DossierTypeGroupAclJpaEntity();
        entity.tenantId = entry.tenantId();
        entity.dossierTypeCode = entry.dossierTypeCode();
        entity.groupCode = entry.groupCode();
        entity.permission = entry.permission();
        return entity;
    }

    void updatePermission(DossierPermission permission) {
        this.permission = permission;
    }

    DossierTypeGroupAclEntry toDomain() {
        return new DossierTypeGroupAclEntry(tenantId, dossierTypeCode, groupCode, permission);
    }
}
