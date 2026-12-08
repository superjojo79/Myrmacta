package be.myrmacta.infrastructure.persistence.mailroom;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface SpringDataEboxPartitionNoticeRepository extends JpaRepository<EboxPartitionNoticeJpaEntity, UUID> {

    List<EboxPartitionNoticeJpaEntity> findByConnectorInstanceIdIn(Collection<UUID> connectorInstanceIds);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(nativeQuery = true, value = """
            insert into ebox_partition_notice (connector_instance_id, code, detail, updated_at)
            values (cast(:instanceId as uuid), :code, :detail, now())
            on conflict (connector_instance_id)
            do update set code = excluded.code, detail = excluded.detail, updated_at = now()
            """)
    int upsert(@Param("instanceId") UUID instanceId, @Param("code") String code, @Param("detail") String detail);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from EboxPartitionNoticeJpaEntity n where n.connectorInstanceId = :instanceId")
    int deleteByConnectorInstanceId(@Param("instanceId") UUID instanceId);
}
