package be.myrmacta.domain.overlay.usecase;

import be.myrmacta.domain.document.port.out.DocumentStoragePort;
import be.myrmacta.domain.dossier.AttachmentContentSniffer;
import be.myrmacta.domain.dossier.model.AccessContext;
import be.myrmacta.domain.dossier.model.DossierElement;
import be.myrmacta.domain.dossier.model.ElementType;
import be.myrmacta.domain.dossier.port.in.AddDossierElementUseCase;
import be.myrmacta.domain.dossier.port.out.AttachmentScanPort;
import be.myrmacta.domain.dossier.port.out.DossierElementRepository;
import be.myrmacta.domain.overlay.model.OverlayDeposit;
import be.myrmacta.domain.overlay.model.OverlayPieceContentTypes;
import be.myrmacta.domain.overlay.model.OverlayPieceId;
import be.myrmacta.domain.overlay.model.OverlayPieceRefusedException;
import be.myrmacta.domain.overlay.port.in.RetrieveOverlayPiecesUseCase;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * TODO §200 (D-OVERLAY-PIECES) — reprise des pièces d'un appel d'overlay comme éléments {@code ATTACHMENT} du dossier.
 *
 * <p>Tout ou rien : toutes les pièces sont validées en mémoire (dépôt non vide, extension/type repris et autorisé par
 * l'instance, contenu conforme au type, antivirus) avant la moindre écriture. Puis chaque pièce est écrite dans le
 * stockage et ajoutée au dossier sous un identifiant déterministe ({@link OverlayPieceId}) : un rejeu retrouve la
 * pièce existante sans réécrire ni recréer. Si une écriture échoue après d'autres, une compensation best-effort
 * tente d'effacer les objets déjà écrits (et les adaptateurs de stockage les effacent aussi au rollback de la
 * transaction porteuse, Flowable) ; un échec d'effacement laisse un orphelin journalisé par sa référence de stockage
 * et son identifiant dérivé, sans nom ni contenu. Seules les lignes en base sont garanties par la transaction.
 *
 * <p>Le type retenu est {@code ATTACHMENT} : les pièces d'overlay sont des fichiers de type quelconque (le type
 * {@code PRODUCED_DOC} est réservé aux documents générés servis en PDF et notifie les participants). Aucun type de
 * pièce ({@code pieceKey}) n'est posé : une pièce reprise reste non classée tant qu'un utilisateur ne la reclasse pas.
 */
public final class RetrieveOverlayPiecesUseCaseImpl implements RetrieveOverlayPiecesUseCase {

    // JDK System.Logger : le domaine ne dépend d'aucun cadriciel de journalisation (règle ArchUnit)
    private static final System.Logger log = System.getLogger(RetrieveOverlayPiecesUseCaseImpl.class.getName());
    private static final String SYSTEM_REASON = "flowable-delegate";

    private final String tenantId;
    private final Predicate<String> allowedContentType;
    private final DocumentStoragePort storage;
    private final AttachmentScanPort scan;
    private final AddDossierElementUseCase addElement;
    private final DossierElementRepository elements;

    public RetrieveOverlayPiecesUseCaseImpl(
            String tenantId,
            Predicate<String> allowedContentType,
            DocumentStoragePort storage,
            AttachmentScanPort scan,
            AddDossierElementUseCase addElement,
            DossierElementRepository elements) {
        this.tenantId = Objects.requireNonNull(tenantId, "tenantId");
        this.allowedContentType = Objects.requireNonNull(allowedContentType, "allowedContentType");
        this.storage = Objects.requireNonNull(storage, "storage");
        this.scan = Objects.requireNonNull(scan, "scan");
        this.addElement = Objects.requireNonNull(addElement, "addElement");
        this.elements = Objects.requireNonNull(elements, "elements");
    }

    @Override
    public List<DossierElement> retrieve(RetrieveCommand command) {
        Objects.requireNonNull(command, "command");
        if (command.deposits().isEmpty()) {
            return List.of();
        }
        List<Prepared> prepared = new ArrayList<>(command.deposits().size());
        for (OverlayDeposit deposit : command.deposits()) {
            prepared.add(prepare(command, deposit));
        }
        List<DossierElement> result = new ArrayList<>(prepared.size());
        List<StoredObject> stored = new ArrayList<>();
        try {
            for (Prepared piece : prepared) {
                Optional<DossierElement> existing = elements.findByIdAndTenantId(piece.id, tenantId);
                if (existing.isPresent()) {
                    result.add(existing.get());
                    continue;
                }
                String storageRef = storage.store(tenantId, piece.contentType, piece.content);
                stored.add(new StoredObject(storageRef, piece.id));
                result.add(addElement.addWithId(
                        new AddDossierElementUseCase.AddCommand(
                                command.dossierId(),
                                ElementType.ATTACHMENT,
                                piece.depositName,
                                storageRef,
                                piece.metadata,
                                "system",
                                command.activityId()),
                        AccessContext.system(SYSTEM_REASON),
                        piece.id));
            }
            return List.copyOf(result);
        } catch (RuntimeException failure) {
            for (StoredObject object : stored) {
                try {
                    storage.delete(tenantId, object.storageRef());
                } catch (RuntimeException cleanup) {
                    log.log(System.Logger.Level.WARNING,
                            "Overlay piece orphan candidate left in storage (storageRef=" + object.storageRef()
                                    + ", pieceId=" + object.pieceId() + ", cause="
                                    + cleanup.getClass().getSimpleName() + ")");
                    failure.addSuppressed(cleanup);
                }
            }
            throw failure;
        }
    }

    private Prepared prepare(RetrieveCommand command, OverlayDeposit deposit) {
        byte[] content = deposit.content();
        if (content.length == 0) {
            throw new OverlayPieceRefusedException(OverlayPieceRefusedException.Code.EMPTY);
        }
        String contentType = OverlayPieceContentTypes.ofDepositName(deposit.name())
                .orElseThrow(() -> new OverlayPieceRefusedException(
                        OverlayPieceRefusedException.Code.UNSUPPORTED_TYPE));
        if (!allowedContentType.test(contentType)) {
            throw new OverlayPieceRefusedException(OverlayPieceRefusedException.Code.UNSUPPORTED_TYPE);
        }
        if (!AttachmentContentSniffer.matchesDeclaredType(content, contentType)) {
            throw new OverlayPieceRefusedException(OverlayPieceRefusedException.Code.CONTENT_MISMATCH);
        }
        if (!scan.scan(content, contentType).clean()) {
            throw new OverlayPieceRefusedException(OverlayPieceRefusedException.Code.SCAN_REJECTED);
        }
        String sha256 = sha256Hex(content);
        UUID id = OverlayPieceId.derive(
                tenantId,
                command.dossierId(),
                command.processInstanceId(),
                command.executionId(),
                command.activityId(),
                command.overlayId(),
                deposit.name());
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("filename", OverlayPieceContentTypes.filenameOf(deposit.name()));
        metadata.put("contentType", contentType);
        metadata.put("sizeBytes", (long) content.length);
        metadata.put("sha256", sha256);
        metadata.put("overlayId", command.overlayId());
        metadata.put("overlayActivity", command.activityId());
        metadata.put("overlayDeposit", deposit.name());
        return new Prepared(deposit.name(), content, contentType, sha256, id, metadata);
    }

    private static String sha256Hex(byte[] content) {
        try {
            return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private record Prepared(
            String depositName,
            byte[] content,
            String contentType,
            String sha256,
            UUID id,
            Map<String, Object> metadata) {}

    private record StoredObject(String storageRef, UUID pieceId) {}
}
