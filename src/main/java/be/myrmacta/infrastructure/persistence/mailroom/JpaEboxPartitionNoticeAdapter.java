package be.myrmacta.infrastructure.persistence.mailroom;

import be.myrmacta.domain.mailroom.model.EboxPartitionCheck;
import be.myrmacta.domain.mailroom.port.out.EboxPartitionNotices;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** TODO §166 (D-EBOX-PARTITION-NOTICE) et §122 — état du contrôle de partitions, en JPA. La ligne est commise seule. */
@Component
class JpaEboxPartitionNoticeAdapter implements EboxPartitionNotices {

    private final SpringDataEboxPartitionNoticeRepository notices;

    JpaEboxPartitionNoticeAdapter(SpringDataEboxPartitionNoticeRepository notices) {
        this.notices = notices;
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void save(UUID connectorInstanceId, EboxPartitionCheck check) {
        notices.upsert(connectorInstanceId, check.code(), check.detail());
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void clear(UUID connectorInstanceId) {
        notices.deleteByConnectorInstanceId(connectorInstanceId);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<EboxPartitionCheck> find(UUID connectorInstanceId) {
        return notices.findById(connectorInstanceId).map(EboxPartitionNoticeJpaEntity::toDomain);
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, EboxPartitionCheck> findByInstanceIds(Collection<UUID> connectorInstanceIds) {
        if (connectorInstanceIds == null || connectorInstanceIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, EboxPartitionCheck> found = new LinkedHashMap<>();
        for (EboxPartitionNoticeJpaEntity row : notices.findByConnectorInstanceIdIn(connectorInstanceIds)) {
            found.put(row.connectorInstanceId(), row.toDomain());
        }
        return found;
    }
}
