package be.myrmacta.infrastructure.persistence.dossier;

import be.myrmacta.domain.dossier.model.DossierTypeGroupAclEntry;
import be.myrmacta.domain.dossier.port.out.DossierTypeGroupAclRepository;
import java.util.List;
import java.util.Set;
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
        repository.findByTenantIdAndDossierTypeCodeAndGroupCode(
                        entry.tenantId(), entry.dossierTypeCode(), entry.groupCode())
                .ifPresentOrElse(
                        existing -> existing.updatePermission(entry.permission()),
                        () -> repository.save(DossierTypeGroupAclJpaEntity.fromDomain(entry)));
    }

    @Override
    @Transactional
    public void delete(String tenantId, String dossierTypeCode, String groupCode) {
        repository.deleteByTenantIdAndDossierTypeCodeAndGroupCode(tenantId, dossierTypeCode, groupCode);
    }
}
