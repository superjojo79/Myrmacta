package be.myrmacta.infrastructure.persistence.mailroom;

import static org.assertj.core.api.Assertions.assertThat;

import be.myrmacta.domain.mailroom.model.EboxPartitionCheck;
import be.myrmacta.domain.mailroom.port.out.EboxPartitionNotices;
import be.myrmacta.support.OidcClientTestConfiguration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

/** TODO §166 (D-EBOX-PARTITION-NOTICE) — une ligne par instance, sur PostgreSQL (changeset 058). */
@SpringBootTest
@Import(OidcClientTestConfiguration.class)
class EboxPartitionNoticePersistenceIT {

    private static final String TENANT = "tenant_dev";

    @Autowired private EboxPartitionNotices notices;
    @Autowired private JdbcTemplate jdbc;

    @Test
    void theLatestCheckReplacesThePreviousOne_andLeavesWithTheInstance() {
        UUID instance = instance();
        UUID other = instance();
        assertThat(notices.find(instance)).isEmpty();
        assertThat(notices.findByInstanceIds(List.of())).isEmpty();

        notices.save(instance, new EboxPartitionCheck(EboxPartitionCheck.MISSING, "myrmacta-fantome"));
        notices.save(other, new EboxPartitionCheck(EboxPartitionCheck.FORBIDDEN, ""));
        assertThat(notices.find(instance)).contains(new EboxPartitionCheck(EboxPartitionCheck.MISSING, "myrmacta-fantome"));
        assertThat(notices.findByInstanceIds(List.of(instance, other, UUID.randomUUID())))
                .containsEntry(instance, new EboxPartitionCheck(EboxPartitionCheck.MISSING, "myrmacta-fantome"))
                .containsEntry(other, new EboxPartitionCheck(EboxPartitionCheck.FORBIDDEN, ""))
                .hasSize(2);

        notices.save(instance, new EboxPartitionCheck(EboxPartitionCheck.FORBIDDEN, ""));
        assertThat(notices.find(instance)).contains(new EboxPartitionCheck(EboxPartitionCheck.FORBIDDEN, ""));

        notices.clear(instance);
        assertThat(notices.find(instance)).isEmpty();
        notices.clear(instance);

        jdbc.update("delete from connector_instance where id = ?", other);
        assertThat(notices.find(other)).isEmpty();
    }

    private UUID instance() {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                insert into connector_instance (id, tenant_id, name, connector_type, enabled, config, created_at, updated_at)
                values (?, ?, ?, 'ebox-inbound', false, '{}', now(), now())
                """, id, TENANT, "eBox " + id);
        return id;
    }
}
