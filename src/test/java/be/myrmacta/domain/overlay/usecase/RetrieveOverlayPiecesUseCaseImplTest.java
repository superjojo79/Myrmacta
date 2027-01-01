package be.myrmacta.domain.overlay.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import be.myrmacta.domain.document.model.DocumentStorageException;
import be.myrmacta.domain.document.port.out.DocumentStoragePort;
import be.myrmacta.domain.dossier.model.AccessContext;
import be.myrmacta.domain.dossier.model.DossierElement;
import be.myrmacta.domain.dossier.model.ElementType;
import be.myrmacta.domain.dossier.port.in.AddDossierElementUseCase;
import be.myrmacta.domain.dossier.port.out.AttachmentScanPort;
import be.myrmacta.domain.dossier.port.out.AttachmentScanResult;
import be.myrmacta.domain.dossier.port.out.DossierElementRepository;
import be.myrmacta.domain.overlay.model.OverlayDeposit;
import be.myrmacta.domain.overlay.model.OverlayPieceRefusedException;
import be.myrmacta.domain.overlay.port.in.RetrieveOverlayPiecesUseCase;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * TODO §200 (D-OVERLAY-PIECES) — reprise des pièces : toutes ou aucune, type ATTACHMENT non classé, validation avant
 * écriture, effacement des objets déjà écrits en cas d'échec, rejeu sans doublon.
 */
class RetrieveOverlayPiecesUseCaseImplTest {

    private static final String TENANT = "tenant_dev";
    private static final UUID DOSSIER = UUID.randomUUID();
    private static final String PROCESS = "process-1";
    private static final String EXECUTION = "execution-1";
    private static final String ACTIVITY = "call";
    private static final String OVERLAY = "zip-extract";
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0x01};
    private static final byte[] PDF = "%PDF-1.7\ncorps".getBytes(StandardCharsets.UTF_8);

    private final DocumentStoragePort storage = mock(DocumentStoragePort.class);
    private final AttachmentScanPort scan = mock(AttachmentScanPort.class);
    private final AddDossierElementUseCase addElement = mock(AddDossierElementUseCase.class);
    private final DossierElementRepository elements = mock(DossierElementRepository.class);
    private final Map<UUID, DossierElement> persisted = new HashMap<>();
    private int nextRef;

    private RetrieveOverlayPiecesUseCaseImpl useCase;

    @BeforeEach
    void setUp() {
        persisted.clear();
        useCase = new RetrieveOverlayPiecesUseCaseImpl(
                TENANT,
                Set.of(
                        "application/pdf",
                        "image/png",
                        "image/jpeg",
                        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                        "application/vnd.openxmlformats-officedocument.presentationml.presentation",
                        "text/plain",
                        "application/json")::contains,
                storage,
                scan,
                addElement,
                elements);
        when(scan.scan(any(), anyString())).thenReturn(AttachmentScanResult.ofClean());
        when(storage.store(anyString(), anyString(), any())).thenAnswer(inv -> TENANT + "/ref-" + (++nextRef));
        when(elements.findByIdAndTenantId(any(), eq(TENANT)))
                .thenAnswer(inv -> Optional.ofNullable(persisted.get(inv.getArgument(0))));
        org.mockito.Mockito.doAnswer(inv -> {
            UUID id = inv.getArgument(2);
            AddDossierElementUseCase.AddCommand command = inv.getArgument(0);
            DossierElement element = new DossierElement(
                    id,
                    command.dossierId(),
                    TENANT,
                    command.type(),
                    command.label(),
                    command.storageRef(),
                    command.metadata(),
                    command.addedBy(),
                    Instant.parse("2026-12-31T10:00:00Z"),
                    command.workflowStepId());
            persisted.put(id, element);
            return element;
        }).when(addElement).addWithId(any(), any(), any());
    }

    private static RetrieveOverlayPiecesUseCase.RetrieveCommand command(OverlayDeposit... deposits) {
        return new RetrieveOverlayPiecesUseCase.RetrieveCommand(
                DOSSIER, PROCESS, EXECUTION, ACTIVITY, OVERLAY, List.of(deposits));
    }

    private static OverlayDeposit text(String name, String content) {
        return new OverlayDeposit(name, content.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void retrievesAllPiecesAsUnclassifiedAttachmentsOfTheDossier() {
        when(scan.scan(any(), anyString())).thenReturn(AttachmentScanResult.ofClean());

        List<DossierElement> result = useCase.retrieve(command(
                text("text/note.txt", "bonjour"), new OverlayDeposit("img/photo.png", PNG)));

        assertThat(result).hasSize(2);
        verify(storage).store(TENANT, "text/plain", "bonjour".getBytes(StandardCharsets.UTF_8));
        verify(storage).store(TENANT, "image/png", PNG);
        ArgumentCaptor<AddDossierElementUseCase.AddCommand> commands =
                ArgumentCaptor.forClass(AddDossierElementUseCase.AddCommand.class);
        ArgumentCaptor<AccessContext> contexts = ArgumentCaptor.forClass(AccessContext.class);
        verify(addElement, times(2)).addWithId(commands.capture(), contexts.capture(), any());
        assertThat(contexts.getAllValues()).allSatisfy(ctx -> {
            assertThat(ctx).isInstanceOf(AccessContext.System.class);
            assertThat(((AccessContext.System) ctx).reason()).isEqualTo("flowable-delegate");
        });
        AddDossierElementUseCase.AddCommand note = commands.getAllValues().getFirst();
        assertThat(note.dossierId()).isEqualTo(DOSSIER);
        assertThat(note.type()).isEqualTo(ElementType.ATTACHMENT);
        assertThat(note.label()).isEqualTo("text/note.txt");
        assertThat(note.storageRef()).isEqualTo(TENANT + "/ref-1");
        assertThat(note.addedBy()).isEqualTo("system");
        assertThat(note.workflowStepId()).isEqualTo(ACTIVITY);
        assertThat(note.metadata())
                .containsEntry("filename", "note.txt")
                .containsEntry("contentType", "text/plain")
                .containsEntry("sizeBytes", 7L)
                .containsEntry("overlayId", OVERLAY)
                .containsEntry("overlayActivity", ACTIVITY)
                .containsEntry("overlayDeposit", "text/note.txt")
                .doesNotContainKey("pieceKey");
        assertThat(String.valueOf(note.metadata().get("sha256"))).hasSize(64).matches("[0-9a-f]{64}");
        AddDossierElementUseCase.AddCommand photo = commands.getAllValues().get(1);
        assertThat(photo.label()).isEqualTo("img/photo.png");
        assertThat(photo.metadata()).containsEntry("filename", "photo.png").containsEntry("contentType", "image/png");
    }

    @Test
    void anyUnsupportedExtensionRefusesTheWholeCallBeforeAnyWrite() {
        assertThatThrownBy(() -> useCase.retrieve(command(
                text("text/note.txt", "bonjour"), new OverlayDeposit("blob.bin", new byte[] {1, 2}))))
                .isInstanceOfSatisfying(OverlayPieceRefusedException.class,
                        e -> assertThat(e.code()).isEqualTo(OverlayPieceRefusedException.Code.UNSUPPORTED_TYPE));
        verify(storage, never()).store(anyString(), anyString(), any());
        verify(addElement, never()).addWithId(any(), any(), any());
    }

    @Test
    void aTypeTheInstanceDoesNotAllowIsRefusedEvenWithAKnownExtension() {
        RetrieveOverlayPiecesUseCaseImpl textOnly = new RetrieveOverlayPiecesUseCaseImpl(
                TENANT, Set.of("text/plain")::contains, storage, scan, addElement, elements);

        assertThatThrownBy(() -> textOnly.retrieve(command(new OverlayDeposit("img/photo.png", PNG))))
                .isInstanceOfSatisfying(OverlayPieceRefusedException.class,
                        e -> assertThat(e.code()).isEqualTo(OverlayPieceRefusedException.Code.UNSUPPORTED_TYPE));
        verify(storage, never()).store(anyString(), anyString(), any());
    }

    @Test
    void contentThatDoesNotMatchItsDeclaredTypeIsRefused() {
        assertThatThrownBy(() -> useCase.retrieve(command(new OverlayDeposit("faux.pdf", "pas un pdf".getBytes(StandardCharsets.UTF_8)))))
                .isInstanceOfSatisfying(OverlayPieceRefusedException.class,
                        e -> assertThat(e.code()).isEqualTo(OverlayPieceRefusedException.Code.CONTENT_MISMATCH));
        verify(storage, never()).store(anyString(), anyString(), any());
    }

    @Test
    void aBinaryRenamedAsJsonIsRefusedByTheHostRetrieval() {
        byte[] binary = {(byte) 0x89, 'P', 'N', 'G', 0x00, 0x01, 0x02};

        assertThatThrownBy(() -> useCase.retrieve(command(new OverlayDeposit("metadata.json", binary))))
                .isInstanceOfSatisfying(OverlayPieceRefusedException.class,
                        e -> assertThat(e.code()).isEqualTo(OverlayPieceRefusedException.Code.CONTENT_MISMATCH));
        verify(storage, never()).store(anyString(), anyString(), any());
        verify(addElement, never()).addWithId(any(), any(), any());
    }

    @Test
    void jsonMetadataIsAcceptedAsAnAttachment() {
        List<DossierElement> result = useCase.retrieve(command(
                new OverlayDeposit("metadata.json", " {\"ok\":true} ".getBytes(StandardCharsets.UTF_8))));

        assertThat(result).hasSize(1);
        assertThat(result.getFirst().metadata()).containsEntry("contentType", "application/json");
        verify(storage).store(TENANT, "application/json", " {\"ok\":true} ".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void aPieceRefusedByTheScanPortIsRefusedWithoutLeakingItsNameOrContent() {
        when(scan.scan(any(), anyString())).thenReturn(AttachmentScanResult.ofInfected("EICAR"));

        assertThatThrownBy(() -> useCase.retrieve(command(text("secret-piece.txt", "contenu-confidentiel"))))
                .isInstanceOfSatisfying(OverlayPieceRefusedException.class,
                        e -> assertThat(e.code()).isEqualTo(OverlayPieceRefusedException.Code.SCAN_REJECTED))
                .hasMessageNotContaining("secret-piece").hasMessageNotContaining("contenu-confidentiel");
        verify(storage, never()).store(anyString(), anyString(), any());
    }

    @Test
    void anEmptyDepositIsRefused() {
        assertThatThrownBy(() -> useCase.retrieve(command(new OverlayDeposit("text/vide.txt", new byte[0]))))
                .isInstanceOfSatisfying(OverlayPieceRefusedException.class,
                        e -> assertThat(e.code()).isEqualTo(OverlayPieceRefusedException.Code.EMPTY));
        verify(storage, never()).store(anyString(), anyString(), any());
    }

    @Test
    void aStorageFailureOnTheSecondPieceErasesTheFirst() {
        when(storage.store(eq(TENANT), eq("image/png"), any()))
                .thenThrow(new DocumentStorageException("disque plein", new RuntimeException("io")));

        assertThatThrownBy(() -> useCase.retrieve(command(text("text/note.txt", "bonjour"), new OverlayDeposit("img/photo.png", PNG))))
                .isInstanceOf(DocumentStorageException.class);
        verify(storage).delete(TENANT, TENANT + "/ref-1");
        verify(addElement, times(1)).addWithId(any(), any(), any());
    }

    @Test
    void anElementWriteFailureOnTheSecondPieceErasesEveryStoredObject() {
        org.mockito.Mockito.doAnswer(inv -> {
            UUID id = inv.getArgument(2);
            AddDossierElementUseCase.AddCommand command = inv.getArgument(0);
            if (command.label().equals("img/photo.png")) {
                throw new IllegalStateException("base indisponible");
            }
            DossierElement element = new DossierElement(id, command.dossierId(), TENANT, command.type(),
                    command.label(), command.storageRef(), command.metadata(), command.addedBy(),
                    Instant.parse("2026-12-31T10:00:00Z"), command.workflowStepId());
            persisted.put(id, element);
            return element;
        }).when(addElement).addWithId(any(), any(), any());

        assertThatThrownBy(() -> useCase.retrieve(command(text("text/note.txt", "bonjour"), new OverlayDeposit("img/photo.png", PNG))))
                .isInstanceOf(IllegalStateException.class);
        verify(storage).delete(TENANT, TENANT + "/ref-1");
        verify(storage).delete(TENANT, TENANT + "/ref-2");
    }

    @Test
    void aCleanupFailureIsSuppressedLoggedByReferenceWithoutNameOrContentAndNeverHidesTheOriginalFailure() {
        java.util.logging.Logger logger =
                java.util.logging.Logger.getLogger(RetrieveOverlayPiecesUseCaseImpl.class.getName());
        java.util.logging.Level previousLevel = logger.getLevel();
        logger.setLevel(java.util.logging.Level.ALL);
        java.util.List<java.util.logging.LogRecord> logs = new java.util.ArrayList<>();
        java.util.logging.Handler handler = new java.util.logging.Handler() {
            @Override
            public void publish(java.util.logging.LogRecord record) {
                logs.add(record);
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
        handler.setLevel(java.util.logging.Level.ALL);
        logger.addHandler(handler);
        try {
            when(storage.store(eq(TENANT), eq("image/png"), any()))
                    .thenThrow(new DocumentStorageException("disque plein", new RuntimeException("io")));
            org.mockito.Mockito.doThrow(new DocumentStorageException("effacement impossible", new RuntimeException("io")))
                    .when(storage).delete(TENANT, TENANT + "/ref-1");

            assertThatThrownBy(() -> useCase.retrieve(command(
                            text("text/secret-note.txt", "contenu-confidentiel"), new OverlayDeposit("img/photo.png", PNG))))
                    .isInstanceOf(DocumentStorageException.class)
                    .satisfies(e -> assertThat(e.getSuppressed()).hasSize(1));

            assertThat(logs).anySatisfy(record -> {
                assertThat(record.getMessage())
                        .contains("tenant_dev/ref-1")
                        .contains("pieceId=")
                        .doesNotContain("secret-note")
                        .doesNotContain("contenu-confidentiel");
                assertThat(record.getThrown()).isNull();
            });
        } finally {
            logger.removeHandler(handler);
            logger.setLevel(previousLevel);
        }
    }

    @Test
    void replayingTheSameCallAddsNoDuplicateAndWritesNothingAgain() {
        RetrieveOverlayPiecesUseCase.RetrieveCommand command =
                command(text("text/note.txt", "bonjour"), new OverlayDeposit("img/photo.png", PNG));

        List<DossierElement> first = useCase.retrieve(command);
        List<DossierElement> second = useCase.retrieve(command);

        assertThat(second).extracting(DossierElement::id).containsExactlyElementsOf(first.stream().map(DossierElement::id).toList());
        verify(storage, times(1)).store(TENANT, "text/plain", "bonjour".getBytes(StandardCharsets.UTF_8));
        verify(storage, times(1)).store(TENANT, "image/png", PNG);
        verify(addElement, times(2)).addWithId(any(), any(), any());
        assertThat(persisted).hasSize(2);
    }

    @Test
    void aReplayOnlyAddsThePiecesThatWereNotYetThere() {
        useCase.retrieve(command(text("text/note.txt", "bonjour")));

        List<DossierElement> result = useCase.retrieve(command(text("text/note.txt", "bonjour"), new OverlayDeposit("img/photo.png", PNG)));

        verify(storage, times(1)).store(TENANT, "text/plain", "bonjour".getBytes(StandardCharsets.UTF_8));
        verify(storage, times(1)).store(TENANT, "image/png", PNG);
        verify(addElement, times(2)).addWithId(any(), any(), any());
        assertThat(result).hasSize(2);
    }

    @Test
    void anotherActivityOrProcessInstanceWithTheSameContentGetsItsOwnPieces() {
        useCase.retrieve(command(text("text/note.txt", "bonjour")));
        useCase.retrieve(new RetrieveOverlayPiecesUseCase.RetrieveCommand(
                DOSSIER, PROCESS, EXECUTION, "other-activity", OVERLAY, List.of(text("text/note.txt", "bonjour"))));
        useCase.retrieve(new RetrieveOverlayPiecesUseCase.RetrieveCommand(
                DOSSIER, "other-process", EXECUTION, ACTIVITY, OVERLAY, List.of(text("text/note.txt", "bonjour"))));

        verify(storage, times(3)).store(TENANT, "text/plain", "bonjour".getBytes(StandardCharsets.UTF_8));
        verify(addElement, times(3)).addWithId(any(), any(), any());
        assertThat(persisted).hasSize(3);
    }
}
