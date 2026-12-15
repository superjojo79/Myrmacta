package be.myrmacta.infrastructure.persistence.promotion;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface SpringDataUiAppRepository extends JpaRepository<UiAppJpaEntity, UiAppId> {

    @Query("select u.sha256 from UiAppJpaEntity u where u.id.tenantId = :tenantId and u.id.appId = :appId and u.version > 0")
    Optional<String> fingerprintOf(@Param("tenantId") String tenantId, @Param("appId") String appId);

    @Query("select u.id.appId, u.version from UiAppJpaEntity u where u.id.tenantId = :tenantId and u.version > 0 order by u.id.appId")
    List<Object[]> versionsOf(@Param("tenantId") String tenantId);

    boolean existsByIdAndVersionGreaterThan(UiAppId id, int version);

    /** La ligne d'une interface, verrouillée jusqu'à la fin de la transaction : deux remplacements se suivent. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from UiAppJpaEntity u where u.id.tenantId = :tenantId and u.id.appId = :appId")
    Optional<UiAppJpaEntity> lockById(@Param("tenantId") String tenantId, @Param("appId") String appId);

    @Query("select u from UiAppJpaEntity u where u.id.tenantId = :tenantId and u.version > 0 order by u.id.appId")
    List<UiAppJpaEntity> listByTenant(@Param("tenantId") String tenantId);

    /** Nombre et taille (octets du document stocké) des interfaces en place, celles de {@code appIds} exclues. */
    @Query(nativeQuery = true, value = "select count(*), coalesce(sum(octet_length(files)), 0) from ui_app "
            + "where tenant_id = :tenantId and app_id not in (:appIds) and version > 0")
    List<Object[]> usageExcluding(@Param("tenantId") String tenantId, @Param("appIds") java.util.Collection<String> appIds);

    /** Crée la ligne (version 0 : « pas d'interface ») si elle manque ; sans effet si elle existe, même créée entre-temps par un autre. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(nativeQuery = true, value = "insert into ui_app (tenant_id, app_id, files, sha256, version, updated_by, updated_at) "
            + "values (:tenantId, :appId, '{}', '', 0, 'system', now()) on conflict (tenant_id, app_id) do nothing")
    int ensureRow(@Param("tenantId") String tenantId, @Param("appId") String appId);
}
