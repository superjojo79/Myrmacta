package be.myrmacta.infrastructure.persistence.mailroom;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface SpringDataEboxMessageFailureRepository extends JpaRepository<EboxMessageFailureJpaEntity, UUID> {

    List<EboxMessageFailureJpaEntity> findByTenantIdAndConnectorInstanceIdOrderByFailureCountDescLastFailureAtDesc(
            String tenantId, UUID connectorInstanceId, Pageable pageable);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(nativeQuery = true, value = """
            insert into ebox_message_failure
                (id, tenant_id, connector_instance_id, enterprise_number, registry_id, message_id,
                 failure_count, last_failure_at, last_reason)
            values (cast(:id as uuid), :tenantId, cast(:instanceId as uuid), :enterpriseNumber, :registryId, :messageId,
                    1, cast(:at as timestamptz), :reason)
            on conflict (tenant_id, connector_instance_id, registry_id, message_id)
            do update set failure_count = least(ebox_message_failure.failure_count + 1, 1000000),
                          last_failure_at = cast(:at as timestamptz),
                          last_reason = :reason,
                          enterprise_number = :enterpriseNumber
            """)
    int upsert(
            @Param("id") UUID id,
            @Param("tenantId") String tenantId,
            @Param("instanceId") UUID instanceId,
            @Param("enterpriseNumber") String enterpriseNumber,
            @Param("registryId") String registryId,
            @Param("messageId") String messageId,
            @Param("at") Instant at,
            @Param("reason") String reason);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(nativeQuery = true, value = """
            delete from ebox_message_failure
            where tenant_id = :tenantId and connector_instance_id = cast(:instanceId as uuid)
              and (last_failure_at < cast(:cutoff as timestamptz)
                   or id in (select id from ebox_message_failure
                             where tenant_id = :tenantId and connector_instance_id = cast(:instanceId as uuid)
                             order by last_failure_at desc, id
                             offset :keep))
            """)
    int prune(
            @Param("tenantId") String tenantId,
            @Param("instanceId") UUID instanceId,
            @Param("cutoff") Instant cutoff,
            @Param("keep") int keep);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            delete from EboxMessageFailureJpaEntity f
            where f.tenantId = :tenantId and f.connectorInstanceId = :instanceId
              and f.registryId = :registryId and f.messageId = :messageId
            """)
    int deleteOne(
            @Param("tenantId") String tenantId,
            @Param("instanceId") UUID instanceId,
            @Param("registryId") String registryId,
            @Param("messageId") String messageId);
}
