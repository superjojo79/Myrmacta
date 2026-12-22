package be.myrmacta.infrastructure.persistence.mailroom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.domain.mailroom.model.EboxDossierBinding;
import be.myrmacta.domain.mailroom.model.EboxTakenMessage;
import be.myrmacta.domain.mailroom.port.out.EboxReadJournal;
import be.myrmacta.support.OidcClientTestConfiguration;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

/** TODO §150 (D-EBOX-JOURNAL, D-EBOX-WINDOW) — journal par eBox et curseur par instance, sur PostgreSQL (changeset 053). */
@SpringBootTest
@Import(OidcClientTestConfiguration.class)
class EboxReadJournalPersistenceIT {

    private static final String TENANT = "tenant_dev";

    @Autowired private EboxReadJournal journal;
    @Autowired private JdbcTemplate jdbc;

    @Test
    void aMessageIsTakenOncePerEbox_whateverTheInstance() {
        String bce = "0" + (100_000_000 + (int) (Math.random() * 899_999_999));
        String id = "m-" + UUID.randomUUID();
        assertThat(journal.recordTaken(taken(bce, "socsec_v3", id, UUID.randomUUID()))).isTrue();
        assertThat(journal.recordTaken(taken(bce, "socsec_v3", id, UUID.randomUUID()))).isFalse();

        assertThat(journal.recordTaken(taken(bce, "minfin_v3", id, UUID.randomUUID()))).isTrue();
        assertThat(journal.recordTaken(taken("1" + bce.substring(1), "socsec_v3", id, UUID.randomUUID()))).isTrue();

        assertThat(journal.alreadyTaken(TENANT, bce, "socsec_v3", List.of(id, "absent"))).containsExactly(id);
        assertThat(journal.alreadyTaken(TENANT, bce, "autre", List.of(id))).isEmpty();
    }

    @Test
    void anEntryGivesThePartitionItWasReadFrom() {
        String bce = "0" + (100_000_000 + (int) (Math.random() * 899_999_999));
        String id = "m-" + UUID.randomUUID();
        UUID instance = UUID.randomUUID();
        journal.recordTaken(taken(bce, "socsec_v3", id, instance));

        assertThat(journal.taken(TENANT, bce, "socsec_v3", id)).get()
                .satisfies(entry -> {
                    assertThat(entry.partition()).isEqualTo("myrmacta");
                    assertThat(entry.connectorInstanceId()).isEqualTo(instance);
                });
        assertThat(journal.taken(TENANT, bce, "autre", id)).isEmpty();
        assertThat(journal.taken("autre_tenant", bce, "socsec_v3", id)).isEmpty();
    }

    @Test
    void theLookupIsBatchedBeyondOnePage() {
        String bce = "0" + (100_000_000 + (int) (Math.random() * 899_999_999));
        List<String> ids = IntStream.range(0, 450).mapToObj(i -> "m-" + i + "-" + UUID.randomUUID()).toList();
        ids.forEach(id -> journal.recordTaken(taken(bce, "socsec_v3", id, UUID.randomUUID())));

        assertThat(journal.alreadyTaken(TENANT, bce, "socsec_v3", ids)).hasSize(450);
    }

    @Test
    void theCursorNeverMovesBack_andGoesWithItsInstance() {
        UUID instance = instance();
        assertThat(journal.readUntil(instance, "socsec_v3", "myrmacta")).isEmpty();

        journal.advance(instance, "socsec_v3", "myrmacta", LocalDate.of(2026, 11, 20));
        journal.advance(instance, "socsec_v3", "myrmacta", LocalDate.of(2026, 11, 18));
        assertThat(journal.readUntil(instance, "socsec_v3", "myrmacta")).contains(LocalDate.of(2026, 11, 20));
        assertThat(journal.readUntil(instance, "socsec_v3", "rh")).isEmpty();

        jdbc.update("delete from connector_instance where id = ?", instance);
        assertThat(journal.readUntil(instance, "socsec_v3", "myrmacta")).isEmpty();
    }

    @Test
    void aTakenMessageIsBoundToItsDossierAndCopiedToTheBusinessDossier() {
        String bce = "0" + (100_000_000 + (int) (Math.random() * 899_999_999));
        String id = "m-" + UUID.randomUUID();
        UUID mail = UUID.randomUUID();
        UUID business = UUID.randomUUID();
        assertThat(journal.recordTaken(new EboxTakenMessage(TENANT, bce, "socsec_v3", id, "myrmacta", UUID.randomUUID(),
                Instant.parse("2026-11-20T09:00:00Z"), mail))).isTrue();

        assertThat(journal.bindingOf(TENANT, mail)).get().extracting(EboxDossierBinding::messageId).isEqualTo(id);
        assertThat(journal.bindingOf("autre", mail)).isEmpty();
        assertThat(journal.taken(TENANT, bce, "socsec_v3", id)).get().extracting(EboxTakenMessage::dossierId).isEqualTo(mail);

        journal.copyBinding(TENANT, mail, business);
        journal.copyBinding(TENANT, mail, business);
        assertThat(journal.bindingOf(TENANT, business)).get().extracting(EboxDossierBinding::messageId).isEqualTo(id);
        journal.copyBinding(TENANT, UUID.randomUUID(), UUID.randomUUID());
    }

    @Test
    void aDossierAlreadyBoundToAnotherMessageIsNeverRebound() {
        String bce = "0" + (100_000_000 + (int) (Math.random() * 899_999_999));
        String first = "m-" + UUID.randomUUID();
        String second = "m-" + UUID.randomUUID();
        UUID business = UUID.randomUUID();
        UUID mail = UUID.randomUUID();
        journal.recordTaken(bound(bce, first, business));
        journal.recordTaken(bound(bce, second, mail));

        assertThatThrownBy(() -> journal.copyBinding(TENANT, mail, business)).isInstanceOf(IllegalStateException.class);
        String third = "m-" + UUID.randomUUID();
        assertThatThrownBy(() -> journal.recordTaken(bound(bce, third, business))).isInstanceOf(IllegalStateException.class);

        assertThat(journal.bindingOf(TENANT, business)).get().extracting(EboxDossierBinding::messageId).isEqualTo(first);
        assertThat(journal.taken(TENANT, bce, "socsec_v3", third)).isEmpty();
    }

    @Test
    void failuresAreKeptNinetyDaysAndCappedPerInstance() {
        UUID connector = instance();
        UUID other = instance();
        Instant now = Instant.parse("2026-11-20T09:00:00Z");
        journal.recordFailure(TENANT, other, "0212345678", "socsec_v3", "other", "HTTP_403", now.minus(Duration.ofDays(200)));
        journal.recordFailure(TENANT, connector, "0212345678", "socsec_v3", "stale", "HTTP_403", now.minus(Duration.ofDays(91)));

        for (int i = 0; i <= JpaEboxReadJournalAdapter.MAX_STORED_FAILURES; i++) {
            journal.recordFailure(TENANT, connector, "0212345678", "socsec_v3", "m-" + i, "HTTP_403", now.plusSeconds(i));
        }

        assertThat(jdbc.queryForList("select message_id from ebox_message_failure where connector_instance_id = ?",
                        String.class, connector))
                .hasSize(JpaEboxReadJournalAdapter.MAX_STORED_FAILURES)
                .doesNotContain("stale", "m-0")
                .contains("m-1", "m-" + JpaEboxReadJournalAdapter.MAX_STORED_FAILURES);
        assertThat(journal.failures(TENANT, other, 50)).hasSize(1);
    }

    private static EboxTakenMessage bound(String bce, String id, UUID dossier) {
        return new EboxTakenMessage(TENANT, bce, "socsec_v3", id, "myrmacta", UUID.randomUUID(),
                Instant.parse("2026-11-20T09:00:00Z"), dossier);
    }

    @Test
    void failuresAreCountedPerMessageThenCleared() {
        UUID connector = instance();
        Instant first = Instant.parse("2026-11-20T09:00:00Z");
        journal.recordFailure(TENANT, connector, "0212345678", "socsec_v3", "m-1", "HTTP_403", first);
        journal.recordFailure(TENANT, connector, "0212345678", "socsec_v3", "m-1", "notes: secret", first.plusSeconds(60));

        assertThat(journal.failures(TENANT, connector, 100)).singleElement().satisfies(failure -> {
            assertThat(failure.failureCount()).isEqualTo(2);
            assertThat(failure.reason()).isEqualTo("FAILURE");
            assertThat(failure.messageId()).isEqualTo("m-1");
            assertThat(failure.registryId()).isEqualTo("socsec_v3");
        });
        assertThat(journal.failures("autre", connector, 50)).isEmpty();

        journal.clearFailure(TENANT, connector, "socsec_v3", "m-1");
        assertThat(journal.failures(TENANT, connector, 50)).isEmpty();
    }

    private static EboxTakenMessage taken(String bce, String registry, String id, UUID instance) {
        return new EboxTakenMessage(TENANT, bce, registry, id, "myrmacta", instance, Instant.parse("2026-11-20T09:00:00Z"), null);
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
