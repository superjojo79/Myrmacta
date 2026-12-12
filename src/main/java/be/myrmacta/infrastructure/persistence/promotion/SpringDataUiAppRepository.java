package be.myrmacta.infrastructure.persistence.promotion;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface SpringDataUiAppRepository extends JpaRepository<UiAppJpaEntity, String> {

    /** La ligne d'un tenant, verrouillée jusqu'à la fin de la transaction : deux remplacements se suivent. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from UiAppJpaEntity u where u.tenantId = :tenantId")
    Optional<UiAppJpaEntity> lockByTenantId(@Param("tenantId") String tenantId);

    /** Crée la ligne (version 0 : « pas d'interface ») si elle manque ; sans effet si elle existe, même créée entre-temps par un autre. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(nativeQuery = true, value = "insert into ui_app (tenant_id, files, sha256, version, updated_by, updated_at) "
            + "values (:tenantId, '{}', '', 0, 'system', now()) on conflict (tenant_id) do nothing")
    int ensureRow(@Param("tenantId") String tenantId);
}
