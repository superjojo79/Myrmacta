package be.myrmacta.infrastructure.persistence.overlay;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface SpringDataOverlayRevocationRepository extends JpaRepository<OverlayRevocationJpaEntity, OverlayRevocationId> {

    @Query("select r.id.value from OverlayRevocationJpaEntity r where r.id.tenantId = :tenantId and r.id.kind = :kind")
    List<String> valuesOf(@Param("tenantId") String tenantId, @Param("kind") String kind);
}
