package be.myrmacta.domain.dossier.usecase;

import be.myrmacta.domain.dossier.TenantAdminGuard;
import be.myrmacta.domain.dossier.model.AccessContext;
import be.myrmacta.domain.dossier.model.DossierNotFoundException;
import be.myrmacta.domain.dossier.model.DossierPermission;
import be.myrmacta.domain.dossier.model.DossierTypeGroupAclEntry;
import be.myrmacta.domain.dossier.port.in.ManageDossierTypeGroupAccessUseCase;
import be.myrmacta.domain.dossier.port.out.DossierTypeGroupAclRepository;
import be.myrmacta.domain.dossier.port.out.DossierTypeRepository;
import be.myrmacta.domain.user.port.out.UserGroupRepository;
import java.util.List;
import java.util.Objects;

public final class ManageDossierTypeGroupAccessUseCaseImpl implements ManageDossierTypeGroupAccessUseCase {

    private final String tenantId;
    private final DossierTypeRepository types;
    private final DossierTypeGroupAclRepository acl;
    private final UserGroupRepository groups;
    private final TenantAdminGuard tenantAdminGuard;

    public ManageDossierTypeGroupAccessUseCaseImpl(String tenantId, DossierTypeRepository types,
            DossierTypeGroupAclRepository acl, UserGroupRepository groups, TenantAdminGuard tenantAdminGuard) {
        this.tenantId = Objects.requireNonNull(tenantId, "tenantId");
        this.types = Objects.requireNonNull(types, "types");
        this.acl = Objects.requireNonNull(acl, "acl");
        this.groups = Objects.requireNonNull(groups, "groups");
        this.tenantAdminGuard = Objects.requireNonNull(tenantAdminGuard, "tenantAdminGuard");
    }

    @Override
    public List<DossierTypeGroupAclEntry> list(String dossierTypeCode, AccessContext.User actor) {
        tenantAdminGuard.requireTenantAdmin(actor);
        requireType(dossierTypeCode);
        return acl.findByType(tenantId, dossierTypeCode);
    }

    @Override
    public void grant(String dossierTypeCode, String groupCode, DossierPermission permission, AccessContext.User actor) {
        tenantAdminGuard.requireTenantAdmin(actor);
        requireType(dossierTypeCode);
        if (groups.findByCode(tenantId, groupCode).isEmpty()) {
            throw new DossierNotFoundException("User group not found: " + groupCode);
        }
        acl.save(new DossierTypeGroupAclEntry(tenantId, dossierTypeCode, groupCode, permission));
    }

    @Override
    public void revoke(String dossierTypeCode, String groupCode, AccessContext.User actor) {
        tenantAdminGuard.requireTenantAdmin(actor);
        acl.delete(tenantId, dossierTypeCode, groupCode);
    }

    private void requireType(String dossierTypeCode) {
        if (types.findByCode(tenantId, dossierTypeCode).isEmpty()) {
            throw new DossierNotFoundException("Dossier type not found: " + tenantId + "/" + dossierTypeCode);
        }
    }
}
