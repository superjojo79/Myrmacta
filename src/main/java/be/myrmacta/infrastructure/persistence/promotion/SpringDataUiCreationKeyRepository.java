package be.myrmacta.infrastructure.persistence.promotion;

import java.time.Instant;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface SpringDataUiCreationKeyRepository extends JpaRepository<UiCreationKeyJpaEntity, UiCreationKeyId> {

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("delete from UiCreationKeyJpaEntity k where k.tenantId = :tenantId and k.createdAt < :before")
    int deleteExpired(@Param("tenantId") String tenantId, @Param("before") Instant before);
}
