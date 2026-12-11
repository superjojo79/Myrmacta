package be.myrmacta.infrastructure.persistence.mailroom;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface SpringDataEboxDossierBindingRepository extends JpaRepository<EboxDossierBindingJpaEntity, UUID> {

    Optional<EboxDossierBindingJpaEntity> findByTenantIdAndDossierId(String tenantId, UUID dossierId);

    @Modifying(flushAutomatically = true)
    @Query(nativeQuery = true, value = """
            insert into ebox_dossier_binding (dossier_id, tenant_id, enterprise_number, registry_id, message_id)
            values (cast(:dossierId as uuid), :tenantId, :enterpriseNumber, :registryId, :messageId)
            on conflict (dossier_id) do nothing
            """)
    int insertIfAbsent(
            @Param("dossierId") UUID dossierId,
            @Param("tenantId") String tenantId,
            @Param("enterpriseNumber") String enterpriseNumber,
            @Param("registryId") String registryId,
            @Param("messageId") String messageId);
}
