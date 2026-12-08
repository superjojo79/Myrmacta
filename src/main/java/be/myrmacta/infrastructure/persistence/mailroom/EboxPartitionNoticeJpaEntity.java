package be.myrmacta.infrastructure.persistence.mailroom;

import be.myrmacta.domain.mailroom.model.EboxPartitionCheck;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/** TODO §166 (D-EBOX-PARTITION-NOTICE) — dernier contrôle de partitions d'une instance eBox (changeset 057). */
@Entity
@Table(name = "ebox_partition_notice")
class EboxPartitionNoticeJpaEntity {

    @Id
    @Column(name = "connector_instance_id", nullable = false)
    private UUID connectorInstanceId;

    @Column(nullable = false, length = 16)
    private String code;

    @Column(nullable = false, length = 2200)
    private String detail;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected EboxPartitionNoticeJpaEntity() {}

    UUID connectorInstanceId() {
        return connectorInstanceId;
    }

    EboxPartitionCheck toDomain() {
        return new EboxPartitionCheck(code, detail);
    }
}
