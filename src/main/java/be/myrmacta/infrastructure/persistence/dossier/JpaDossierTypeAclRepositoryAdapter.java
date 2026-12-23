package be.myrmacta.infrastructure.persistence.dossier;

import be.myrmacta.domain.dossier.model.DossierTypeAclEntry;
import be.myrmacta.domain.dossier.port.out.DossierTypeAclRepository;
import java.util.List;
import java.util.Optional;
import be.myrmacta.infrastructure.security.AccessRightsAuditLog;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class JpaDossierTypeAclRepositoryAdapter implements DossierTypeAclRepository {

    private final SpringDataDossierTypeAclRepository repository;

    public JpaDossierTypeAclRepositoryAdapter(SpringDataDossierTypeAclRepository repository) {
        this.repository = repository;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<DossierTypeAclEntry> find(String tenantId, String dossierTypeCode, String subjectUserId) {
        return repository
                .findByTenantIdAndDossierTypeCodeAndSubjectUserId(tenantId, dossierTypeCode, subjectUserId)
                .map(DossierTypeAclJpaEntity::toDomain);
    }

    @Override
    @Transactional
    public void save(DossierTypeAclEntry entry) {
        var existing = repository.findByTenantIdAndDossierTypeCodeAndSubjectUserId(
                entry.tenantId(), entry.dossierTypeCode(), entry.subjectUserId());
        AccessRightsAuditLog.typeRight(entry.dossierTypeCode(), "user", entry.subjectUserId(),
                existing.map(found -> found.toDomain().permission()).orElse(null), entry.permission());
        if (existing.isPresent()) {
            existing.get().updatePermission(entry.permission());
            return;
        }
        repository.save(DossierTypeAclJpaEntity.fromDomain(entry));
    }

    @Override
    @Transactional
    public void delete(String tenantId, String dossierTypeCode, String subjectUserId) {
        repository.findByTenantIdAndDossierTypeCodeAndSubjectUserId(tenantId, dossierTypeCode, subjectUserId)
                .ifPresent(found -> AccessRightsAuditLog.typeRight(dossierTypeCode, "user", subjectUserId,
                        found.toDomain().permission(), null));
        repository.deleteByTenantIdAndDossierTypeCodeAndSubjectUserId(tenantId, dossierTypeCode, subjectUserId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<DossierTypeAclEntry> findByType(String tenantId, String dossierTypeCode) {
        return repository.findAllByTenantIdAndDossierTypeCodeOrderBySubjectUserId(tenantId, dossierTypeCode).stream()
                .map(DossierTypeAclJpaEntity::toDomain)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<DossierTypeAclEntry> findBySubject(String tenantId, String subjectUserId) {
        return repository.findAllByTenantIdAndSubjectUserIdOrderByDossierTypeCode(tenantId, subjectUserId).stream()
                .map(DossierTypeAclJpaEntity::toDomain)
                .toList();
    }
}
