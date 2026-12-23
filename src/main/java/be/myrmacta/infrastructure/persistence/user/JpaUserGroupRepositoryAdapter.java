package be.myrmacta.infrastructure.persistence.user;

import be.myrmacta.domain.dossier.port.out.DossierTypeGroupAclRepository;
import be.myrmacta.domain.user.model.UserGroup;
import be.myrmacta.domain.user.port.out.UserGroupRepository;
import be.myrmacta.infrastructure.security.AccessRightsAuditLog;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** TODO §114 — {@link UserGroupRepository} sur les tables {@code user_group} et {@code user_group_member}. */
@Component
class JpaUserGroupRepositoryAdapter implements UserGroupRepository {

    private final SpringDataUserGroupRepository repository;

    private final DossierTypeGroupAclRepository typeRights;

    JpaUserGroupRepositoryAdapter(SpringDataUserGroupRepository repository, DossierTypeGroupAclRepository typeRights) {
        this.repository = repository;
        this.typeRights = typeRights;
    }

    @Override
    @Transactional(readOnly = true)
    public List<UserGroup> findAll(String tenantId) {
        return repository.findByTenantIdOrderByCodeAsc(tenantId).stream().map(UserGroupJpaEntity::toDomain).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<UserGroup> findByCode(String tenantId, String code) {
        return repository.findByTenantIdAndCode(tenantId, code).map(UserGroupJpaEntity::toDomain);
    }

    @Override
    @Transactional
    public void save(UserGroup group) {
        Optional<UserGroupJpaEntity> existing = repository.findByTenantIdAndCode(group.tenantId(), group.code());
        AccessRightsAuditLog.group(existing.map(UserGroupJpaEntity::toDomain).orElse(null), group);
        existing.ifPresentOrElse(
                found -> found.refresh(group),
                () -> repository.saveAndFlush(UserGroupJpaEntity.create(group)));
    }

    @Override
    @Transactional
    public boolean delete(String tenantId, String code) {
        Optional<UserGroupJpaEntity> existing = repository.findByTenantIdAndCode(tenantId, code);
        existing.ifPresent(found -> {
            // les droits du groupe partent en cascade : les lire avant de supprimer
            typeRights.findByGroups(tenantId, Set.of(code)).forEach(right -> AccessRightsAuditLog.typeRight(
                    right.dossierTypeCode(), "group", code, right.permission(), null));
            AccessRightsAuditLog.group(found.toDomain(), null);
            repository.delete(found);
        });
        return existing.isPresent();
    }
}
