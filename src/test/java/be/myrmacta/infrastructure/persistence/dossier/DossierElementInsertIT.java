package be.myrmacta.infrastructure.persistence.dossier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.domain.dossier.model.AccessContext;
import be.myrmacta.domain.dossier.model.Dossier;
import be.myrmacta.domain.dossier.model.DossierConflictException;
import be.myrmacta.domain.dossier.model.DossierElement;
import be.myrmacta.domain.dossier.model.DossierStatus;
import be.myrmacta.domain.dossier.model.DossierType;
import be.myrmacta.domain.dossier.model.ElementType;
import be.myrmacta.domain.dossier.port.in.AddDossierElementUseCase;
import be.myrmacta.domain.dossier.port.out.DossierElementRepository;
import be.myrmacta.domain.dossier.port.out.DossierRepository;
import be.myrmacta.domain.dossier.port.out.DossierTypeRepository;
import be.myrmacta.domain.overlay.model.OverlayPieceId;
import be.myrmacta.support.OidcClientTestConfiguration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * TODO §200 (D-OVERLAY-PIECES) — insertion explicite d'un élément de dossier : la clé primaire refuse un
 * identifiant déjà présent sans écraser la ligne existante, y compris sous deux transactions concurrentes.
 */
@SpringBootTest
@Import(OidcClientTestConfiguration.class)
class DossierElementInsertIT {

    private static final String TENANT = "tenant_dev";

    @Autowired private DossierElementRepository elements;
    @Autowired private AddDossierElementUseCase addElement;
    @Autowired private DossierRepository dossiers;
    @Autowired private DossierTypeRepository types;
    @Autowired private TransactionTemplate transactionTemplate;
    @Autowired private JdbcTemplate jdbcTemplate;

    private static DossierElement element(UUID id, UUID dossierId, String label) {
        return new DossierElement(
                id,
                dossierId,
                TENANT,
                ElementType.ATTACHMENT,
                label,
                TENANT + "/" + label,
                Map.of("filename", label),
                "system",
                Instant.parse("2026-12-31T10:00:00Z"),
                "call");
    }

    private int rows(UUID id) {
        return jdbcTemplate.queryForObject(
                "select count(*) from dossier_element where id = ?", Integer.class, id);
    }

    private String label(UUID id) {
        return jdbcTemplate.queryForObject(
                "select label from dossier_element where id = ?", String.class, id);
    }

    private String storageRef(UUID id) {
        return jdbcTemplate.queryForObject(
                "select storage_ref from dossier_element where id = ?", String.class, id);
    }

    /** Dossier ouvert d'un type declare, comme dans les autres IT de dossier. */
    private Dossier dossier() {
        String typeCode = "ELI_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase();
        types.save(DossierType.inherit(UUID.randomUUID(), TENANT, typeCode, "Type insert", "wf-" + typeCode, true, false, List.of()));
        UUID id = UUID.randomUUID();
        Instant now = Instant.parse("2026-12-31T10:00:00Z");
        return dossiers.save(new Dossier(id, TENANT, "DOS-" + id.toString().substring(0, 8), typeCode,
                "Dossier insert", DossierStatus.OUVERT, Map.of(), null, 1L, "test", now, null, now, null, null, null));
    }

    private static AddDossierElementUseCase.AddCommand command(Dossier dossier, String label, String ref) {
        return new AddDossierElementUseCase.AddCommand(
                dossier.id(), ElementType.ATTACHMENT, label, ref, Map.of("filename", label),
                "system", "call");
    }

    @Test
    void insertingAnExistingIdentifierIsRefusedAndLeavesTheOriginalRowUntouched() {
        UUID id = UUID.randomUUID();
        elements.insert(element(id, UUID.randomUUID(), "original"));

        assertThatThrownBy(() -> elements.insert(element(id, UUID.randomUUID(), "remplacement")))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThat(rows(id)).isEqualTo(1);
        assertThat(label(id)).isEqualTo("original");
    }

    @Test
    void addWithIdOnAnExistingIdentifierIsRefusedByTheUseCaseAndLeavesTheRowUntouched() {
        Dossier dossier = dossier();
        UUID id = OverlayPieceId.derive(
                TENANT, dossier.id(), "process-use-case", "execution-use-case", "call", "overlay", "metadata.json");
        addElement.addWithId(command(dossier, "original.txt", TENANT + "/original.txt"),
                AccessContext.system("test"), id);

        assertThatThrownBy(() -> addElement.addWithId(
                        command(dossier, "remplacement.txt", TENANT + "/remplacement.txt"),
                        AccessContext.system("test"),
                        id))
                .isInstanceOf(DossierConflictException.class)
                .hasMessageContaining(id.toString());

        assertThat(rows(id)).isEqualTo(1);
        assertThat(label(id)).isEqualTo("original.txt");
        assertThat(storageRef(id)).isEqualTo(TENANT + "/original.txt");
    }

    @Test
    void twoConcurrentTransactionsInsertingTheSameDeterministicIdentifierLeaveOneRowAndOneLoser() throws Exception {
        UUID dossierId = UUID.randomUUID();
        UUID id = OverlayPieceId.derive(
                TENANT, dossierId, "process-race", "execution-race", "call", "deposit", "metadata.json");
        assertThat(id).isEqualTo(OverlayPieceId.derive(
                TENANT, dossierId, "process-race", "execution-race", "call", "deposit", "metadata.json"));
        CountDownLatch firstInserted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CompletableFuture<Void> first = CompletableFuture.runAsync(() -> transactionTemplate.executeWithoutResult(tx -> {
            elements.insert(element(id, dossierId, "premier"));
            firstInserted.countDown();
            await(releaseFirst);
        }));
        assertThat(firstInserted.await(30, TimeUnit.SECONDS)).isTrue();

        // Le second insère pendant que le premier n'a pas encore validé : PostgreSQL le fait attendre sur la clé.
        CompletableFuture<Void> second = CompletableFuture.runAsync(
                () -> transactionTemplate.executeWithoutResult(tx -> elements.insert(element(id, dossierId, "second"))));
        Thread.sleep(500);
        assertThat(second).isNotDone();
        releaseFirst.countDown();
        first.get(30, TimeUnit.SECONDS);

        assertThatThrownBy(() -> second.get(30, TimeUnit.SECONDS))
                .hasCauseInstanceOf(DataIntegrityViolationException.class);
        assertThat(rows(id)).isEqualTo(1);
        assertThat(label(id)).isEqualTo("premier");
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(30, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
