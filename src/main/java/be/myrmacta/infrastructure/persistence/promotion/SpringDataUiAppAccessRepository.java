package be.myrmacta.infrastructure.persistence.promotion;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface SpringDataUiAppAccessRepository extends JpaRepository<UiAppAccessJpaEntity, UiAppAccessId> {

    @Query("select a.id.groupCode from UiAppAccessJpaEntity a where a.id.tenantId = :tenantId and a.id.appId = :appId")
    List<String> groupsOf(@Param("tenantId") String tenantId, @Param("appId") String appId);

    @Query("select a.id.appId, a.id.groupCode from UiAppAccessJpaEntity a where a.id.tenantId = :tenantId")
    List<Object[]> allOf(@Param("tenantId") String tenantId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("delete from UiAppAccessJpaEntity a where a.id.tenantId = :tenantId and a.id.appId = :appId")
    int deleteOf(@Param("tenantId") String tenantId, @Param("appId") String appId);
}
