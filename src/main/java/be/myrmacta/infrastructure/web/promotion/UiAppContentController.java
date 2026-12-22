package be.myrmacta.infrastructure.web.promotion;

import be.myrmacta.domain.shared.PageQuery;
import be.myrmacta.domain.document.model.DocumentStorageException;
import be.myrmacta.domain.dossier.model.Dossier;
import be.myrmacta.domain.dossier.model.DossierConflictException;
import be.myrmacta.domain.dossier.model.DossierElement;
import be.myrmacta.domain.dossier.model.DossierElementNotFoundException;
import be.myrmacta.domain.dossier.model.DossierElementView;
import be.myrmacta.domain.dossier.model.DossierType;
import be.myrmacta.domain.dossier.model.ElementType;
import be.myrmacta.domain.dossier.model.InvalidDossierElementException;
import be.myrmacta.domain.dossier.model.PieceType;
import be.myrmacta.domain.dossier.port.in.GetDossierElementUseCase;
import be.myrmacta.domain.dossier.port.in.GetDossierTypeUseCase;
import be.myrmacta.domain.dossier.port.in.GetDossierUseCase;
import be.myrmacta.domain.dossier.port.in.GetDossierWorkflowHistoryUseCase;
import be.myrmacta.domain.dossier.port.in.ListDossierElementsUseCase;
import be.myrmacta.domain.user.model.KnownUser;
import be.myrmacta.domain.user.port.out.KnownUserRepository;
import be.myrmacta.domain.workflow.model.WorkflowProcessInstanceMissingException;
import be.myrmacta.domain.workflow.model.WorkflowProcessInstanceNotFoundException;
import be.myrmacta.domain.dossier.model.DossierWorkflowLinkNotFoundException;
import be.myrmacta.domain.workflow.model.ActivityHistoryEntry;
import be.myrmacta.domain.workflow.port.in.GetWorkflowHistoryUseCase;
import be.myrmacta.infrastructure.config.TenantProperties;
import be.myrmacta.infrastructure.web.ListSorts;
import be.myrmacta.infrastructure.web.PageQueryParser;
import be.myrmacta.infrastructure.web.document.DossierElementContentController;
import be.myrmacta.infrastructure.web.dossier.DossierAccessGuard;
import be.myrmacta.infrastructure.web.dossier.DossierElementUploadController;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * Pièces et historique d'un dossier pour une interface applicative (§174). Aucun contrôle nouveau : le périmètre de
 * {@link UiAppApiController} (accès à l'interface, types déclarés), puis les cas d'usage existants. Le dépôt et la lecture d'un
 * fichier sont ceux de {@code /api} (types autorisés, contenu vérifié, antivirus, droits du type, statut du dossier).
 */
@Hidden
@RestController
class UiAppContentController {

    /** Éléments lus au plus par dossier ; au-delà, la réponse le signale ({@code truncated}). */
    static final int MAX_ELEMENTS = 100;

    private final UiAppApiController portal;
    private final GetDossierUseCase dossiers;
    private final GetDossierTypeUseCase types;
    private final ListDossierElementsUseCase elements;
    private final GetDossierElementUseCase element;
    private final GetDossierWorkflowHistoryUseCase workflows;
    private final GetWorkflowHistoryUseCase activities;
    private final KnownUserRepository users;
    private final DossierAccessGuard accessGuard;
    private final DossierElementUploadController upload;
    private final DossierElementContentController content;
    private final TenantProperties tenant;

    UiAppContentController(UiAppApiController portal, GetDossierUseCase dossiers, GetDossierTypeUseCase types,
            ListDossierElementsUseCase elements, GetDossierElementUseCase element, GetDossierWorkflowHistoryUseCase workflows,
            GetWorkflowHistoryUseCase activities, KnownUserRepository users, DossierAccessGuard accessGuard,
            DossierElementUploadController upload, DossierElementContentController content, TenantProperties tenant) {
        this.portal = portal;
        this.dossiers = dossiers;
        this.types = types;
        this.elements = elements;
        this.element = element;
        this.workflows = workflows;
        this.activities = activities;
        this.users = users;
        this.accessGuard = accessGuard;
        this.upload = upload;
        this.content = content;
        this.tenant = tenant;
    }

    record DocumentItem(UUID id, String kind, String label, Instant addedAt, String addedBy, String filename, String contentType,
            Long sizeBytes, String pieceKey) {}

    record PieceTypeItem(String key, String label) {}

    record DocumentsResponse(List<DocumentItem> entries, List<PieceTypeItem> pieceTypes, boolean canEdit, boolean truncated) {}

    record CreatedDocument(DocumentItem document) {}

    record Event(String id, Instant at, String kind, String title, String actor) {}

    record HistoryResponse(List<Event> events, boolean truncated) {}

    /** Le dossier, s'il est lisible par l'utilisateur ET d'un type que l'interface déclare ; sinon le 404 commun. */
    private Dossier declared(UiAppApiController.Scope scope, UUID dossierId) {
        Dossier dossier = dossiers.get(dossierId, scope.actor());
        if (!scope.manifest().dossierTypes().contains(dossier.dossierTypeCode())) {
            throw new be.myrmacta.domain.dossier.model.DossierNotFoundException("dossier");
        }
        return dossier;
    }

    @GetMapping("/app/{id}/api/dossiers/{dossierId}/documents")
    ResponseEntity<?> documents(@PathVariable("id") String id, @PathVariable("dossierId") UUID dossierId, Authentication authentication) {
        return portal.answer(id, authentication, "documents", dossierId, scope -> {
            Dossier dossier = declared(scope, dossierId);
            Latest latest = latestElements(dossierId, scope);
            List<DocumentItem> entries = latest.views().stream().filter(UiAppContentController::isFile)
                    .map(this::item).toList();
            DossierType type = types.getByCode(tenant.id(), dossier.dossierTypeCode(), scope.actor());
            boolean canEdit = !dossier.status().blocksMutation() && editable(dossierId, scope);
            return UiAppApiController.ok(new DocumentsResponse(entries,
                    type.pieceTypes().stream().map(p -> new PieceTypeItem(p.key(), p.label())).toList(), canEdit,
                    latest.truncated()));
        });
    }

    @PostMapping(path = "/app/{id}/api/dossiers/{dossierId}/documents", consumes = "multipart/form-data")
    ResponseEntity<?> deposit(@PathVariable("id") String id, @PathVariable("dossierId") UUID dossierId,
            @RequestParam("file") MultipartFile file, @RequestParam("label") String label,
            @RequestParam(name = "pieceKey", required = false) String pieceKey, Authentication authentication) {
        return portal.answer(id, authentication, "document-upload", dossierId, scope -> {
            if (!portal.writeAllowed(scope)) {
                return UiAppApiController.tooMany();
            }
            declared(scope, dossierId);
            if (label.isBlank() || label.strip().length() > UiAppApiController.MAX_LABEL) {
                throw new IllegalArgumentException("label");
            }
            try {
                DossierElementView saved = upload.upload(dossierId, file, label.strip(), pieceKey, authentication).getBody();
                return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                        .body(new CreatedDocument(item(Objects.requireNonNull(saved))));
            } catch (InvalidDossierElementException e) {
                return ResponseEntity.badRequest().cacheControl(CacheControl.noStore()).build();
            } catch (DossierConflictException e) {
                return ResponseEntity.status(HttpStatus.CONFLICT).cacheControl(CacheControl.noStore()).build();
            }
        });
    }

    @GetMapping("/app/{id}/api/dossiers/{dossierId}/documents/{documentId}/content")
    ResponseEntity<?> read(@PathVariable("id") String id, @PathVariable("dossierId") UUID dossierId,
            @PathVariable("documentId") UUID documentId, Authentication authentication, HttpServletRequest request) {
        return portal.answer(id, authentication, "document-content", dossierId, scope -> {
            declared(scope, dossierId);
            try {
                DossierElement found = element.get(documentId, scope.actor());
                // la pièce d'un AUTRE dossier ne se lit pas par ce chemin, même lisible par ailleurs
                if (!found.dossierId().equals(dossierId) || !isFile(DossierElementView.from(found))) {
                    return UiAppApiController.notFound();
                }
                return content.content(documentId, authentication, request);
            } catch (DossierElementNotFoundException | DocumentStorageException e) {
                // contenu absent du stockage : même 404, sans le détail (il nomme la référence de stockage)
                return UiAppApiController.notFound();
            }
        });
    }

    /**
     * Pièces et notes (droit de lecture du dossier), puis les étapes du processus, seulement pour qui les voit déjà par
     * {@code /api/workflow-links/…/history} (participant ou administrateur). Jamais d'identifiant technique ni d'adresse.
     */
    @GetMapping("/app/{id}/api/dossiers/{dossierId}/history")
    ResponseEntity<?> history(@PathVariable("id") String id, @PathVariable("dossierId") UUID dossierId, Authentication authentication) {
        return portal.answer(id, authentication, "history", dossierId, scope -> {
            declared(scope, dossierId);
            Latest latest = latestElements(dossierId, scope);
            boolean truncated = latest.truncated();
            List<Event> events = new ArrayList<>();
            for (DossierElementView view : latest.views()) {
                if (isFile(view) || view.type() == ElementType.NOTE) {
                    events.add(new Event(view.id().toString(), view.addedAt(), view.type() == ElementType.NOTE ? "note" : "document",
                            view.label(), nameOf(view.addedBy())));
                }
            }
            var link = workflows.latest(dossierId).orElse(null);
            if (link != null) {
                try {
                    var steps = activities.getHistory(link.id(), scope.actor(),
                            PageQueryParser.parse(0, MAX_ELEMENTS, null, ListSorts.WORKFLOW_LINK_HISTORY));
                    truncated |= steps.totalElements() > MAX_ELEMENTS;
                    int n = 0;
                    for (ActivityHistoryEntry step : steps.content()) {
                        n++;
                        if (step.name() != null && !step.name().isBlank()) {
                            // une tâche terminée par quelqu'un est une décision ; le reste, une étape
                            boolean decision = step.assignee() != null && step.endTime() != null;
                            events.add(new Event("step-" + n, decision ? step.endTime() : step.startTime(),
                                    decision ? "decision" : "step", step.name(), nameOf(step.assignee())));
                        }
                    }
                } catch (be.myrmacta.domain.dossier.model.AccessDeniedException | WorkflowProcessInstanceMissingException
                        | WorkflowProcessInstanceNotFoundException | DossierWorkflowLinkNotFoundException e) {
                    // pas participant, ou processus absent du moteur : l'historique se limite à ce que le dossier montre
                }
            }
            events.sort(Comparator.comparing(Event::at));
            return UiAppApiController.ok(new HistoryResponse(events, truncated));
        });
    }

    private record Latest(List<DossierElementView> views, boolean truncated) {}

    /** Les {@value #MAX_ELEMENTS} éléments les plus récents, du plus ancien au plus récent (le cas d'usage liste par date croissante). */
    private Latest latestElements(UUID dossierId, UiAppApiController.Scope scope) {
        var first = elements.list(dossierId, scope.actor(), elementsPage(0));
        if (first.totalElements() <= MAX_ELEMENTS) {
            return new Latest(first.content(), false);
        }
        int last = first.totalPages() - 1;
        List<DossierElementView> views = new ArrayList<>(elements.list(dossierId, scope.actor(), elementsPage(last - 1)).content());
        views.addAll(elements.list(dossierId, scope.actor(), elementsPage(last)).content());
        return new Latest(views.subList(Math.max(0, views.size() - MAX_ELEMENTS), views.size()), true);
    }

    private static PageQuery elementsPage(int page) {
        return PageQueryParser.parse(page, MAX_ELEMENTS, null, ListSorts.DOSSIER_ELEMENTS);
    }

    private static boolean isFile(DossierElementView view) {
        return view.downloadable();
    }

    private boolean editable(UUID dossierId, UiAppApiController.Scope scope) {
        try {
            accessGuard.requireEditable(dossierId, scope.actor());
            return true;
        } catch (be.myrmacta.domain.dossier.model.AccessDeniedException e) {
            return false;
        }
    }

    private DocumentItem item(DossierElementView view) {
        var metadata = view.metadata();
        return new DocumentItem(view.id(), view.type() == ElementType.ATTACHMENT ? "attachment" : "produced", view.label(), view.addedAt(),
                nameOf(view.addedBy()), metadata.get("filename") instanceof String f ? f : null,
                metadata.get("contentType") instanceof String c ? c : "application/pdf",
                metadata.get("sizeBytes") instanceof Number n ? n.longValue() : null,
                metadata.get(PieceType.METADATA_KEY) instanceof String p ? p : null);
    }

    /** Le nom affiché d'un utilisateur connu ; {@code null} pour tout le reste (identifiant, adresse, lien externe, système). */
    private String nameOf(String userId) {
        if (userId == null) {
            return null;
        }
        // faute de nom connu, le nom affiché vaut l'identifiant ou l'adresse : on ne rend ni l'un ni l'autre
        return users.findById(tenant.id(), userId).map(KnownUser::displayName)
                .filter(name -> !name.contains("@") && !name.equals(userId)).orElse(null);
    }
}
