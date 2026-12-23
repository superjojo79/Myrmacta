package be.myrmacta.infrastructure.persistence.dossier;

import be.myrmacta.domain.dossier.model.DossierTypeGroupAclEntry;
import be.myrmacta.domain.dossier.port.out.DossierTypeGroupAclRepository;
import java.util.List;
import java.util.Set;
import be.myrmacta.infrastructure.security.AccessRightsAuditLog;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
class JpaDossierTypeGroupAclRepositoryAdapter implements DossierTypeGroupAclRepository {

    private final SpringDataDossierTypeGroupAclRepository repository;

    JpaDossierTypeGroupAclRepositoryAdapter(SpringDataDossierTypeGroupAclRepository repository) {
        this.repository = repository;
    }

    @Override
    @Transactional(readOnly = true)
    public List<DossierTypeGroupAclEntry> findByType(String tenantId, String dossierTypeCode) {
        return repository.findAllByTenantIdAndDossierTypeCodeOrderByGroupCode(tenantId, dossierTypeCode).stream()
                .map(DossierTypeGroupAclJpaEntity::toDomain)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<DossierTypeGroupAclEntry> findByGroups(String tenantId, Set<String> groupCodes) {
        return repository.findAllByTenantIdAndGroupCodeIn(tenantId, groupCodes).stream()
                .map(DossierTypeGroupAclJpaEntity::toDomain)
                .toList();
    }

    @Override
    @Transactional
    public void save(DossierTypeGroupAclEntry entry) {
        var existing = repository.findByTenantIdAndDossierTypeCodeAndGroupCode(
                entry.tenantId(), entry.dossierTypeCode(), entry.groupCode());
        AccessRightsAuditLog.typeRight(entry.dossierTypeCode(), "group", entry.groupCode(),
                existing.map(found -> found.toDomain().permission()).orElse(null), entry.permission());
        if (existing.isPresent()) {
            existing.get().updatePermission(entry.permission());
            return;
        }
        repository.save(DossierTypeGroupAclJpaEntity.fromDomain(entry));
    }

    @Override
    @Transactional
    public void delete(String tenantId, String dossierTypeCode, String groupCode) {
        repository.findByTenantIdAndDossierTypeCodeAndGroupCode(tenantId, dossierTypeCode, groupCode)
                .ifPresent(found -> AccessRightsAuditLog.typeRight(dossierTypeCode, "group", groupCode,
                        found.toDomain().permission(), null));
        repository.deleteByTenantIdAndDossierTypeCodeAndGroupCode(tenantId, dossierTypeCode, groupCode);
    }
}
