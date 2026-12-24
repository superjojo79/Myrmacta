package be.myrmacta.infrastructure.web.promotion;

import be.myrmacta.domain.dossier.model.AccessContext;
import be.myrmacta.domain.dossier.model.Dossier;
import be.myrmacta.domain.dossier.model.DossierFigures;
import be.myrmacta.domain.dossier.model.DossierScope;
import be.myrmacta.domain.dossier.model.DossierSort;
import java.math.BigDecimal;
import be.myrmacta.domain.dossier.model.DossierFieldValidationException;
import be.myrmacta.domain.dossier.model.DossierListItem;
import be.myrmacta.domain.dossier.model.DossierNotFoundException;
import be.myrmacta.domain.dossier.model.DossierPage;
import be.myrmacta.domain.dossier.model.DossierRelationView;
import be.myrmacta.domain.dossier.model.DossierType;
import be.myrmacta.domain.dossier.model.FieldDefinition;
import be.myrmacta.domain.dossier.model.SearchDossiersQuery;
import be.myrmacta.domain.dossier.port.in.GetDossierTypeUseCase;
import be.myrmacta.domain.dossier.port.in.GetDossierUseCase;
import be.myrmacta.domain.dossier.port.in.ListDossierRelationsUseCase;
import be.myrmacta.domain.workflow.TaskAssignmentGuard;
import be.myrmacta.domain.workflow.TaskQuestionFormKeys;
import be.myrmacta.domain.workflow.model.MyWorkflowTask;
import be.myrmacta.domain.workflow.model.UnknownTaskQuestionSchemaException;
import be.myrmacta.domain.workflow.model.WorkflowTaskNotFoundException;
import be.myrmacta.application.workflow.ManualStartOrchestrator;
import be.myrmacta.domain.dossier.model.DossierStatus;
import be.myrmacta.domain.dossier.port.in.CreateDossierUseCase;
import be.myrmacta.domain.dossier.port.in.UpdateDossierStatusUseCase;
import be.myrmacta.domain.dossier.port.in.UpdateDossierFieldsUseCase;
import be.myrmacta.domain.dossier.model.DossierConflictException;
import jakarta.servlet.http.HttpServletRequest;
import be.myrmacta.domain.workflow.port.in.ClaimWorkflowTaskUseCase;
import be.myrmacta.domain.workflow.port.in.CompleteTaskUseCase;
import be.myrmacta.domain.workflow.port.in.GetTaskQuestionSchemaForTaskUseCase;
import be.myrmacta.domain.workflow.port.in.GetWorkflowTypeConfigUseCase;
import be.myrmacta.domain.workflow.port.in.ListAssignableUsersUseCase;
import be.myrmacta.domain.workflow.port.in.ListMyTasksUseCase;
import be.myrmacta.domain.workflow.port.in.ReassignTaskToGroupUseCase;
import be.myrmacta.domain.workflow.port.in.ReassignWorkflowTaskUseCase;
import be.myrmacta.domain.workflow.port.out.WorkflowEnginePort;
import be.myrmacta.infrastructure.web.dossier.DossierAccessGuard;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import be.myrmacta.infrastructure.web.ListSorts;
import be.myrmacta.infrastructure.web.PageQueryParser;
import be.myrmacta.domain.dossier.port.in.SearchDossiersUseCase;
import be.myrmacta.domain.promotion.model.UiAppFile;
import be.myrmacta.domain.promotion.model.UiAppViewer;
import be.myrmacta.domain.promotion.port.in.UiAppQueryUseCase;
import be.myrmacta.domain.promotion.port.out.UiCreationKeyStore;
import java.util.regex.Pattern;
import be.myrmacta.domain.user.port.in.UserGroupsUseCase;
import be.myrmacta.infrastructure.config.TenantProperties;
import be.myrmacta.infrastructure.security.SecurityAuditLog;
import be.myrmacta.infrastructure.web.document.SlidingWindowRateLimiter;
import be.myrmacta.infrastructure.web.dossier.AccessContextFactory;
import be.myrmacta.infrastructure.web.dossier.DossierListQueryParser;
import io.swagger.v3.oas.annotations.Hidden;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * API de lecture d'une interface applicative (§170, A3b.2) : {@code GET /app/<id>/api/…}. Une façade fine sur les cas d'usage
 * EXISTANTS (mêmes droits par type de dossier : l'utilisateur ne lit rien qu'il ne puisse lire par {@code /api/dossiers}), bornée par
 * ce que l'interface déclare : seuls les types de dossier de son {@code app.yaml} (<em>dossier-types</em>) sont lisibles, tout autre est un 404.
 *
 * <p>Contrôle d'accès de l'interface (§170) AVANT tout appel : refusé, inconnu, type non déclaré, dossier hors périmètre ou sans droit :
 * le même 404 vide. Lecture seule ; page de 50 au plus, 10 colonnes au plus, champs sensibles jamais renvoyés dans une liste ;
 * débit limité par utilisateur ; audit de chaque appel (opération et résultat, jamais de valeur).
 */
@Hidden
@RestController
class UiAppApiController {

    static final int MAX_PAGE_SIZE = 50;
    static final int MAX_COLUMNS = 10;
    static final int MAX_ASSIGNED_TASKS = 500;
    private static final Pattern STATUS_CODE = Pattern.compile("[^,\\p{Cntrl}]{1,64}");
    static final int MAX_TASKS_PAGE_SIZE = 25;
    static final int RATE_PER_MINUTE = 600;
    private static final int MAX_MANIFESTS = 64;

    private final UiAppQueryUseCase apps;
    private final UserGroupsUseCase groups;
    private final GetDossierTypeUseCase types;
    private final GetDossierUseCase dossiers;
    private final SearchDossiersUseCase search;
    private final ListDossierRelationsUseCase relations;
    private final ListMyTasksUseCase tasks;
    private final be.myrmacta.domain.dossier.port.in.GetDossierWorkflowHistoryUseCase workflows;
    private final GetWorkflowTypeConfigUseCase workflowConfigs;
    private final ListAssignableUsersUseCase assignableUsers;
    private final ReassignWorkflowTaskUseCase reassignTask;
    private final ReassignTaskToGroupUseCase reassignGroup;
    private final UiCreationKeyStore creationKeys;
    private final CreateDossierUseCase createDossier;
    private final UpdateDossierFieldsUseCase updateFields;
    private final UpdateDossierStatusUseCase updateStatus;
    private final ManualStartOrchestrator starter;
    private final ClaimWorkflowTaskUseCase claimTask;
    private final CompleteTaskUseCase completeTask;
    private final WorkflowEnginePort engine;
    private final GetTaskQuestionSchemaForTaskUseCase questionSchemas;
    private final DossierAccessGuard accessGuard;
    private final TransactionTemplate transaction;
    private final SlidingWindowRateLimiter writeLimiter = new SlidingWindowRateLimiter(Clock.systemUTC());
    private final AccessContextFactory accessContextFactory;
    private final TenantProperties tenantProperties;
    private final SlidingWindowRateLimiter rateLimiter = new SlidingWindowRateLimiter(Clock.systemUTC());
    private final ConcurrentHashMap<String, UiAppManifest> manifests = new ConcurrentHashMap<>();

    UiAppApiController(
            UiAppQueryUseCase apps,
            UserGroupsUseCase groups,
            GetDossierTypeUseCase types,
            GetDossierUseCase dossiers,
            SearchDossiersUseCase search,
            ListDossierRelationsUseCase relations,
            ListMyTasksUseCase tasks,
            be.myrmacta.domain.dossier.port.in.GetDossierWorkflowHistoryUseCase workflows,
            GetWorkflowTypeConfigUseCase workflowConfigs,
            ListAssignableUsersUseCase assignableUsers,
            ReassignWorkflowTaskUseCase reassignTask,
            ReassignTaskToGroupUseCase reassignGroup,
            UiCreationKeyStore creationKeys,
            CreateDossierUseCase createDossier,
            UpdateDossierFieldsUseCase updateFields,
            UpdateDossierStatusUseCase updateStatus,
            ManualStartOrchestrator starter,
            ClaimWorkflowTaskUseCase claimTask,
            CompleteTaskUseCase completeTask,
            WorkflowEnginePort engine,
            GetTaskQuestionSchemaForTaskUseCase questionSchemas,
            DossierAccessGuard accessGuard,
            PlatformTransactionManager transactionManager,
            AccessContextFactory accessContextFactory,
            TenantProperties tenantProperties) {
        this.workflowConfigs = workflowConfigs;
        this.assignableUsers = assignableUsers;
        this.reassignTask = reassignTask;
        this.reassignGroup = reassignGroup;
        this.creationKeys = creationKeys;
        this.createDossier = createDossier;
        this.updateFields = updateFields;
        this.updateStatus = updateStatus;
        this.starter = starter;
        this.claimTask = claimTask;
        this.completeTask = completeTask;
        this.engine = engine;
        this.questionSchemas = questionSchemas;
        this.accessGuard = accessGuard;
        this.transaction = new TransactionTemplate(transactionManager);
        this.apps = apps;
        this.groups = groups;
        this.types = types;
        this.dossiers = dossiers;
        this.search = search;
        this.relations = relations;
        this.tasks = tasks;
        this.workflows = workflows;
        this.accessContextFactory = accessContextFactory;
        this.tenantProperties = tenantProperties;
    }

    // ---- réponses ----

    record MeResponse(String id, String name, List<String> roles) {}

    record FieldResponse(String name, String label, String type, boolean required, List<String> options, String group, boolean sensitive,
            String helpText, boolean searchable) {}

    record TypeResponse(String code, String label, List<FieldResponse> fields) {}

    record DossierItem(UUID id, String reference, String label, String dossierTypeCode, String status, Instant createdAt, Instant updatedAt,
            Map<String, Object> fields, String workflowStatus, Long version) {}

    record DossierPageResponse(List<DossierItem> content, int page, int size, long totalElements, int totalPages) {}

    record RelationResponse(UUID id, String type, String direction, UUID dossierId, String reference, String dossierTypeCode, String status) {}

    record TaskItem(String id, String name, UUID dossierId, String dossierReference, String dossierType, boolean claimed, boolean mine,
            Instant createdAt, Double slaRemainingHours, String formKey, String key, String workflowStatus,
            Map<String, Object> dossierFields,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String assigneeName) {}

    record TaskPageResponse(List<TaskItem> content, int page, int size, boolean hasMore) {}

    record GroupResponse(String key, BigDecimal value) {}

    record AggregateResponse(BigDecimal total, List<GroupResponse> groups) {}

    record TaskDetailResponse(String id, UUID dossierId, boolean claimed, boolean mine, List<FieldResponse> form,
            boolean readOnly, boolean canTakeOver, String assigneeName) {}

    // ---- accès ----

    record Scope(UiAppManifest manifest, UiAppViewer viewer, AccessContext.User actor, String appId) {}

    /** Le périmètre de l'interface pour cet utilisateur ; vide : refusé, inconnu, débit dépassé (même 404 pour les deux premiers). */
    private Optional<Scope> scope(String id, Authentication authentication) {
        UiAppViewer viewer = UiAppViewers.of(authentication);
        Optional<UiAppFile> manifestFile = apps.file(id, "app.yaml", viewer);
        if (manifestFile.isEmpty() || viewer.userId() == null) {
            return Optional.empty();
        }
        String key = id + ":" + manifestFile.get().etag();
        UiAppManifest manifest = manifests.get(key);
        if (manifest == null) {
            manifest = UiAppManifest.parse(manifestFile.get().text());
            if (manifests.size() >= MAX_MANIFESTS) {
                manifests.clear();
            }
            manifests.put(key, manifest);
        }
        return Optional.of(new Scope(manifest, viewer, accessContextFactory.user(authentication), id));
    }

    static ResponseEntity<Void> notFound() {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).cacheControl(CacheControl.noStore()).build();
    }

    ResponseEntity<?> answer(String id, Authentication authentication, String operation, UUID dossierId,
            java.util.function.Function<Scope, ResponseEntity<?>> handler) {
        UiAppViewer who = UiAppViewers.of(authentication);
        // le débit d'abord, sur le sujet connecté : un sondage (interface inconnue, hors groupe) est limité comme le reste
        if (who.userId() != null && !rateLimiter.tryConsume(who.userId(), RATE_PER_MINUTE)) {
            SecurityAuditLog.uiAppApi(who.userId(), id, operation, "429", dossierId);
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).header("Retry-After", "10").cacheControl(CacheControl.noStore()).build();
        }
        Optional<Scope> scope = scope(id, authentication);
        if (scope.isEmpty()) {
            SecurityAuditLog.uiAppApi(who.userId(), id, operation, "404", dossierId);
            return notFound();
        }
        ResponseEntity<?> response;
        try {
            response = handler.apply(scope.get());
        } catch (DossierNotFoundException | WorkflowTaskNotFoundException | be.myrmacta.domain.dossier.model.AccessDeniedException e) {
            response = notFound();
        } catch (IllegalArgumentException e) {
            response = ResponseEntity.status(HttpStatus.BAD_REQUEST).cacheControl(CacheControl.noStore()).build();
        } catch (be.myrmacta.domain.document.model.DocumentStepFailedException
                | be.myrmacta.domain.notification.model.NotificationValidationException e) {
            // une étape du processus n'a pas pu s'exécuter : rien n'est écrit, et le détail reste côté administration
            response = ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY).cacheControl(CacheControl.noStore()).build();
        }
        SecurityAuditLog.uiAppApi(who.userId(), id, operation, String.valueOf(response.getStatusCode().value()), dossierId);
        return response;
    }

    static <T> ResponseEntity<T> ok(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    // ---- endpoints ----

    @GetMapping("/app/{id}/api/me")
    ResponseEntity<?> me(@PathVariable("id") String id, Authentication authentication) {
        return answer(id, authentication, "me", null, scope -> {
            Set<String> memberOf = groups.groupsOf(scope.viewer().userId());
            TreeSet<String> roles = new TreeSet<>();
            for (Map.Entry<String, Set<String>> role : scope.manifest().roles().entrySet()) {
                if (scope.viewer().admin() || role.getValue().stream().anyMatch(memberOf::contains)) {
                    roles.add(role.getKey());
                }
            }
            String name = authentication.getPrincipal() instanceof OidcUser user && user.getFullName() != null ? user.getFullName() : "";
            return ok(new MeResponse(scope.viewer().userId(), name, List.copyOf(roles)));
        });
    }

    @GetMapping("/app/{id}/api/dossier-types/{code}")
    ResponseEntity<?> dossierType(@PathVariable("id") String id, @PathVariable("code") String code, Authentication authentication) {
        return answer(id, authentication, "dossier-type", null, scope -> {
            if (!scope.manifest().dossierTypes().contains(code)) {
                return notFound();
            }
            DossierType type = types.getByCode(tenantProperties.id(), code, scope.actor());
            return ok(new TypeResponse(type.code(), type.label(), type.fieldDefinitions().stream().map(UiAppApiController::field).toList()));
        });
    }

    private static FieldResponse field(FieldDefinition d) {
        return new FieldResponse(d.name(), d.label(), d.type().name(), d.required(), d.options(), d.group(), d.isSensitive(), d.helpText(),
                d.isSearchable() && !d.isSensitive());
    }

    @GetMapping("/app/{id}/api/dossiers")
    ResponseEntity<?> list(
            @PathVariable("id") String id,
            @RequestParam(name = "type", required = false) String type,
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "reference", required = false) String reference,
            @RequestParam(name = "page", required = false) Integer page,
            @RequestParam(name = "size", required = false) Integer size,
            @RequestParam(name = "columns", required = false) String columns,
            @RequestParam(name = "anyStatus", required = false) String anyStatus,
            @RequestParam(name = "mine", required = false) Boolean mine,
            @RequestParam(name = "sort", required = false) String sort,
            @io.swagger.v3.oas.annotations.Parameter(hidden = true) @RequestParam Map<String, String> allParams,
            Authentication authentication) {
        return answer(id, authentication, "dossiers", null, scope -> {
            if (type == null || !scope.manifest().dossierTypes().contains(type)) {
                return notFound();
            }
            int pageSize = size == null ? 20 : size;
            if (pageSize < 1 || pageSize > MAX_PAGE_SIZE) {
                throw new IllegalArgumentException("size");
            }
            SearchDossiersQuery base = DossierListQueryParser.parse(page, pageSize, null, status, type, reference);
            SearchDossiersQuery query = SearchDossiersQuery.of(base.status(), base.dossierTypeCode(), base.referencePrefix(), base.page(),
                    base.size(), DossierListQueryParser.parseFieldConditions(allParams))
                    .within(restriction(anyStatus, mine, scope.actor()))
                    .sortedBy(sort == null ? null : DossierSort.parse(sort));
            List<String> wanted = columns(columns);
            DossierType dossierType;
            try {
                dossierType = wanted.isEmpty() ? null : types.getByCode(tenantProperties.id(), type, scope.actor());
            } catch (be.myrmacta.domain.dossier.model.AccessDeniedException e) {
                return ok(new DossierPageResponse(List.of(), query.page(), query.size(), 0, 0));
            }
            if (dossierType != null) {
                for (String name : wanted) {
                    if (dossierType.fieldDefinitions().stream().noneMatch(d -> d.name().equals(name))) {
                        throw new IllegalArgumentException("columns");
                    }
                }
            }
            DossierPage result = search.search(tenantProperties.id(), query, scope.actor());
            List<DossierItem> items = new ArrayList<>();
            for (DossierListItem item : result.content()) {
                try {
                    items.add(item(item, wanted, dossierType, scope.actor()));
                } catch (DossierNotFoundException e) {
                    // purgé entre la recherche et la lecture : la ligne disparaît, pas la page
                }
            }
            return ok(new DossierPageResponse(items, result.page(), result.size(), result.totalElements(), result.totalPages()));
        });
    }

    /**
     * §178 — un indicateur ou les groupes d'un graphique, sur les dossiers d'un type déclaré : mêmes droits, mêmes filtres que la liste.
     * {@code aggregate} vaut {@code count} ou {@code sum} (avec {@code field}, un nombre) ; {@code groupBy} : un champ SELECT, booléen
     * ou date. Jamais un champ sensible.
     */
    @GetMapping("/app/{id}/api/aggregates")
    ResponseEntity<?> aggregates(
            @PathVariable("id") String id,
            @RequestParam(name = "type", required = false) String type,
            @RequestParam(name = "aggregate", required = false) String aggregate,
            @RequestParam(name = "field", required = false) String field,
            @RequestParam(name = "groupBy", required = false) String groupBy,
            @RequestParam(name = "anyStatus", required = false) String anyStatus,
            @RequestParam(name = "mine", required = false) Boolean mine,
            @io.swagger.v3.oas.annotations.Parameter(hidden = true) @RequestParam Map<String, String> allParams,
            Authentication authentication) {
        return answer(id, authentication, "aggregates", null, scope -> {
            if (type == null || !scope.manifest().dossierTypes().contains(type)) {
                return notFound();
            }
            boolean sum = "sum".equals(aggregate);
            if (!sum && !"count".equals(aggregate) || sum && (field == null || field.isBlank())) {
                throw new IllegalArgumentException("aggregate");
            }
            SearchDossiersQuery query = SearchDossiersQuery.of(null, type, null, 0, 1, DossierListQueryParser.parseFieldConditions(allParams))
                    .within(restriction(anyStatus, mine, scope.actor()));
            DossierFigures figures = search.aggregate(tenantProperties.id(), query,
                    groupBy == null || groupBy.isBlank() ? null : groupBy, sum ? field : null, scope.actor());
            return ok(new AggregateResponse(figures.total(),
                    figures.groups().stream().map(g -> new GroupResponse(g.key(), g.value())).toList()));
        });
    }

    /** « L'un de ces statuts » et « mes dossiers » (créés par moi, ou dont une tâche m'est assignée). */
    private DossierScope restriction(String anyStatus, Boolean mine, AccessContext.User actor) {
        Set<String> statuses = new java.util.LinkedHashSet<>();
        if (anyStatus != null) {
            for (String status : anyStatus.split(",", -1)) {
                if (!STATUS_CODE.matcher(status).matches()) {
                    throw new IllegalArgumentException("anyStatus");
                }
                statuses.add(status);
            }
        }
        DossierScope.Mine own = null;
        if (Boolean.TRUE.equals(mine)) {
            List<String> assigned = engine.findDossierIdsByAssignee(actor.userId(), MAX_ASSIGNED_TASKS)
                    .orElseThrow(() -> new IllegalArgumentException("mine"));
            Set<UUID> ids = new java.util.HashSet<>();
            for (String dossierId : assigned) {
                try {
                    ids.add(UUID.fromString(dossierId));
                } catch (IllegalArgumentException e) {
                    // variable de processus qui ne désigne pas un dossier
                }
            }
            own = new DossierScope.Mine(actor.userId(), ids);
        }
        return new DossierScope(statuses, own);
    }

    /** Les colonnes demandées : 10 au plus, des noms de champ ; vide si rien n'est demandé. */
    private static List<String> columns(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        String[] parts = raw.split(",", -1);
        if (parts.length > MAX_COLUMNS) {
            throw new IllegalArgumentException("columns");
        }
        List<String> result = new ArrayList<>();
        for (String part : parts) {
            String name = part.strip();
            if (name.isEmpty() || result.contains(name)) {
                throw new IllegalArgumentException("columns");
            }
            result.add(name);
        }
        return result;
    }

    private DossierItem item(DossierListItem item, List<String> wanted, DossierType type, AccessContext.User actor) {
        Map<String, Object> fields = new LinkedHashMap<>();
        if (!wanted.isEmpty()) {
            Dossier dossier = dossiers.get(item.id(), actor);
            for (String name : wanted) {
                FieldDefinition definition = type.fieldDefinitions().stream().filter(d -> d.name().equals(name)).findFirst()
                        .orElseThrow(() -> new IllegalArgumentException("columns"));
                if (!definition.isSensitive() && dossier.fields().containsKey(name)) {
                    fields.put(name, dossier.fields().get(name));
                }
            }
        }
        return new DossierItem(item.id(), item.reference(), item.label(), item.dossierTypeCode(), item.status().name(), item.createdAt(),
                item.updatedAt(), fields,
                workflows.latest(item.id()).map(be.myrmacta.domain.dossier.model.DossierWorkflowLink::status).orElse(null), null);
    }

    @GetMapping("/app/{id}/api/dossiers/{dossierId}")
    ResponseEntity<?> dossier(@PathVariable("id") String id, @PathVariable("dossierId") UUID dossierId, Authentication authentication) {
        return answer(id, authentication, "dossier", dossierId, scope -> {
            Dossier dossier = dossiers.get(dossierId, scope.actor());
            if (!scope.manifest().dossierTypes().contains(dossier.dossierTypeCode())) {
                return notFound();
            }
            // seulement les champs que le type déclare (une clé orpheline d'un ancien schéma n'est pas renvoyée) ; les sensibles sont
            // masqués par le cas d'usage pour tout autre qu'un administrateur, comme par /api/dossiers/{id}
            DossierType type = types.getByCode(tenantProperties.id(), dossier.dossierTypeCode(), scope.actor());
            Map<String, Object> fields = new LinkedHashMap<>();
            for (FieldDefinition definition : type.fieldDefinitions()) {
                if (dossier.fields().containsKey(definition.name())) {
                    fields.put(definition.name(), dossier.fields().get(definition.name()));
                }
            }
            return ok(new DossierItem(dossier.id(), dossier.reference(), dossier.label(), dossier.dossierTypeCode(), dossier.status().name(),
                    dossier.createdAt(), dossier.updatedAt() != null ? dossier.updatedAt() : dossier.createdAt(), fields,
                    workflows.latest(dossier.id()).map(be.myrmacta.domain.dossier.model.DossierWorkflowLink::status).orElse(null), dossier.version()));
        });
    }

    @GetMapping("/app/{id}/api/dossiers/{dossierId}/relations")
    ResponseEntity<?> dossierRelations(@PathVariable("id") String id, @PathVariable("dossierId") UUID dossierId, Authentication authentication) {
        return answer(id, authentication, "relations", dossierId, scope -> {
            Dossier dossier = dossiers.get(dossierId, scope.actor());
            if (!scope.manifest().dossierTypes().contains(dossier.dossierTypeCode())) {
                return notFound();
            }
            List<RelationResponse> result = new ArrayList<>();
            for (DossierRelationView view : relations.list(dossierId, scope.actor())) {
                DossierListItem related = view.relatedDossier();
                if (scope.manifest().dossierTypes().contains(related.dossierTypeCode())) {
                    result.add(new RelationResponse(view.id(), view.type().name(), view.direction().name(), related.id(), related.reference(),
                            related.dossierTypeCode(), related.status().name()));
                }
            }
            return ok(result);
        });
    }

    /**
     * Les tâches de l'utilisateur (les siennes et les tâches libres de ses groupes, comme {@code /api/workflow-tasks/mine}), limitées
     * aux dossiers des types que l'interface déclare. Le filtre s'applique après la pagination : une page peut être creuse, voire vide,
     * sans être la dernière ; le client continue tant que {@code hasMore}. Aucun total n'est renvoyé (il compterait les tâches hors
     * périmètre). Page de 25 au plus : chaque ligne coûte la lecture du dossier par le cas d'usage, puis une seconde ici.
     */
    @GetMapping("/app/{id}/api/tasks")
    ResponseEntity<?> tasks(
            @PathVariable("id") String id,
            @RequestParam(name = "page", required = false) Integer page,
            @RequestParam(name = "size", required = false) Integer size,
            Authentication authentication) {
        return answer(id, authentication, "tasks", null,
                scope -> taskPage(scope, page, size, false));
    }

    /**
     * §179 — les tâches de l'équipe d'un responsable de groupe (§177), prises ou libres, bornées comme {@code /tasks}. Qui ne répond
     * d'aucun groupe reçoit une liste vide. Seule cette liste nomme la personne qui tient une tâche.
     */
    @GetMapping("/app/{id}/api/team-tasks")
    ResponseEntity<?> teamTasks(
            @PathVariable("id") String id,
            @RequestParam(name = "page", required = false) Integer page,
            @RequestParam(name = "size", required = false) Integer size,
            Authentication authentication) {
        return answer(id, authentication, "team-tasks", null, scope -> taskPage(scope, page, size, true));
    }

    /** Le nom affiché d'une personne ; faute de nom connu il vaut son adresse e-mail : on rend alors l'identifiant. */
    private static String publicName(String userId, String displayName) {
        return displayName == null || displayName.contains("@") ? userId : displayName;
    }

    /** La personne qui tient une tâche ; jamais une adresse e-mail, même quand l'identifiant en a la forme : alors aucun nom. */
    private static String holderName(Map<String, String> names, String userId) {
        String name = names.getOrDefault(userId, userId);
        return name.contains("@") ? null : name;
    }

    private Map<String, String> directoryNames() {
        Map<String, String> names = new java.util.HashMap<>();
        groups.directory().forEach(user -> names.put(user.userId(), publicName(user.userId(), user.displayName())));
        return names;
    }

    private ResponseEntity<?> taskPage(Scope scope, Integer page, Integer size, boolean team) {
        int pageSize = size == null ? 20 : size;
        if (pageSize < 1 || pageSize > MAX_TASKS_PAGE_SIZE) {
            throw new IllegalArgumentException("size");
        }
        var query = PageQueryParser.parse(page, pageSize, null, ListSorts.MY_WORKFLOW_TASKS);
        var result = team ? tasks.listTeam(scope.actor(), query) : tasks.listMine(scope.actor(), query);
        Map<String, String> names = team && !result.content().isEmpty() ? directoryNames() : Map.of();
        List<TaskItem> items = new ArrayList<>();
        Map<String, DossierType> typesByCode = new java.util.HashMap<>();
        for (MyWorkflowTask task : result.content()) {
            try {
                Dossier dossier = dossiers.get(task.dossierId(), scope.actor());
                if (!scope.manifest().dossierTypes().contains(dossier.dossierTypeCode())) {
                    continue;
                }
                DossierType type = typesByCode.get(dossier.dossierTypeCode());
                if (type == null) {
                    type = types.getByCode(tenantProperties.id(), dossier.dossierTypeCode(), scope.actor());
                    typesByCode.put(dossier.dossierTypeCode(), type);
                }
                // comme dans les listes : jamais un champ sensible, quel que soit le rôle
                Map<String, Object> dossierFields = new LinkedHashMap<>();
                for (FieldDefinition definition : type.fieldDefinitions()) {
                    if (!definition.isSensitive() && dossier.fields().containsKey(definition.name())) {
                        dossierFields.put(definition.name(), dossier.fields().get(definition.name()));
                    }
                }
                items.add(new TaskItem(task.taskId(), task.name(), task.dossierId(), task.dossierReference(), dossier.dossierTypeCode(),
                        task.assigneeId() != null, scope.actor().userId().equals(task.assigneeId()), task.createdAt(), task.slaRemainingHours(), task.formKey(),
                        task.taskDefinitionKey(), task.workflowStatus(), dossierFields,
                        team && task.assigneeId() != null ? holderName(names, task.assigneeId()) : null));
            } catch (DossierNotFoundException | be.myrmacta.domain.dossier.model.AccessDeniedException e) {
                // la tâche d'un dossier que l'utilisateur ne peut pas lire n'est pas montrée
            }
        }
        return ok(new TaskPageResponse(items, result.page(), result.size(), result.page() + 1 < result.totalPages()));
    }

    /**
     * Ce qu'il faut pour terminer une tâche : son dossier et les champs de son schéma de question. Mêmes conditions que la clôture
     * (type déclaré, droit d'édition du dossier, tâche libre ou assignée à l'utilisateur, administrateurs exceptés) ; sinon le même
     * 404. {@code form} est vide pour une tâche sans formulaire et {@code null} pour un formulaire que cette façade ne sait pas
     * décrire ; aucune valeur saisie n'est renvoyée.
     *
     * <p>§179 — le responsable d'un groupe de la tâche (§177) qui peut modifier le dossier ouvre aussi la tâche prise par un
     * collègue, en lecture seule : sans formulaire ({@code readOnly}), avec le nom de la personne et {@code canTakeOver} s'il
     * peut se la confier. La clôture, elle, reste refusée.
     */
    @GetMapping("/app/{id}/api/tasks/{taskId}")
    ResponseEntity<?> task(@PathVariable("id") String id, @PathVariable("taskId") String taskId, Authentication authentication) {
        return answer(id, authentication, "task", null, scope -> {
            Dossier dossier = declaredDossierOf(scope, taskId);
            SecurityAuditLog.uiAppApi(scope.viewer().userId(), id, "task-target", "attempt", dossier.id());
            accessGuard.requireEditable(dossier.id(), scope.actor());
            String assignee = engine.findAssigneeByTaskId(taskId).orElse(null);
            try {
                TaskAssignmentGuard.assertActorMayAct(assignee, scope.actor());
            } catch (be.myrmacta.domain.dossier.model.AccessDeniedException refused) {
                if (!tasks.supervises(scope.actor(), taskId)) {
                    throw refused;
                }
                return ok(supervised(scope, dossier, taskId, assignee));
            }
            String formKey = engine.findFormKeyByTaskId(taskId).orElse(null);
            List<FieldResponse> form = formKey == null || formKey.isBlank() ? List.of() : null;
            Optional<String> schemaKey = TaskQuestionFormKeys.schemaKeyOf(formKey);
            if (schemaKey.isPresent()) {
                try {
                    form = questionSchemas.getForTask(taskId, schemaKey.get(), scope.actor()).fields().stream()
                            .map(UiAppApiController::field).toList();
                } catch (UnknownTaskQuestionSchemaException e) {
                    return unprocessable();
                }
            }
            return ok(new TaskDetailResponse(taskId, dossier.id(), assignee != null && !assignee.isBlank(),
                    scope.actor().userId().equals(assignee), form, false, false, null));
        });
    }

    private TaskDetailResponse supervised(Scope scope, Dossier dossier, String taskId, String assignee) {
        SecurityAuditLog.uiAppApi(scope.viewer().userId(), scope.appId(), "task-supervised-read", "attempt", dossier.id());
        // le droit sur le dossier est déjà vérifié : il reste à être membre d'un des groupes supervisés de la tâche (§177)
        return new TaskDetailResponse(taskId, dossier.id(), true, false, List.of(), true, tasks.canTakeOver(scope.actor(), taskId),
                holderName(directoryNames(), assignee));
    }

    static final int WRITE_RATE_PER_MINUTE = 60;
    static final int MAX_VARIABLES = 100;

    record CompleteRequest(Map<String, Object> variables) {}

    /** Le dossier d'une tâche, à condition que son type soit déclaré par l'interface ; sinon 404 (même réponse qu'une tâche inconnue). */
    private Dossier declaredDossierOf(Scope scope, String taskId) {
        String processInstanceId = engine.findProcessInstanceIdByTaskId(taskId)
                .orElseThrow(() -> new WorkflowTaskNotFoundException("task"));
        String dossierId = engine.findDossierIdVariable(processInstanceId).orElseThrow(() -> new WorkflowTaskNotFoundException("task"));
        UUID parsed;
        try {
            parsed = UUID.fromString(dossierId);
        } catch (IllegalArgumentException e) {
            throw new WorkflowTaskNotFoundException("task");
        }
        Dossier dossier = dossiers.get(parsed, scope.actor());
        if (!scope.manifest().dossierTypes().contains(dossier.dossierTypeCode())) {
            throw new WorkflowTaskNotFoundException("task");
        }
        return dossier;
    }

    boolean writeAllowed(Scope scope) {
        return writeLimiter.tryConsume(scope.viewer().userId(), WRITE_RATE_PER_MINUTE);
    }

    static ResponseEntity<Void> tooMany() {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).header("Retry-After", "10").cacheControl(CacheControl.noStore()).build();
    }

    static final int MAX_LABEL = 200;
    private static final Pattern IDEMPOTENCY_KEY = Pattern.compile("[A-Za-z0-9._:-]{8,128}");

    record CreateDossierRequest(String type, String label, Map<String, Object> fields) {}

    record FieldErrorResponse(String field, String code) {}

    record ValidationResponse(List<FieldErrorResponse> errors) {}

    record CreatedResponse(UUID id, String reference, String status, String workflowStatus) {}

    /**
     * Création atomique d'un dossier (A3c.2) : créer, ouvrir, démarrer le processus du type, en un seul appel. Le démarrage du moteur
     * n'est pas transactionnel avec le reste (réservation puis confirmation, par conception) : si une étape échoue après la création,
     * le dossier est clos (jamais laissé ouvert sans processus) et l'appel échoue. Les droits sont ceux de {@code /api/dossiers}
     * (ACL du type) ; le type doit être déclaré par l'interface ; le libellé, s'il manque, est celui du type.
     *
     * <p>En-tête {@code Idempotency-Key} obligatoire (8 à 128 caractères) : un renvoi avec la même clé rend le dossier déjà créé (200)
     * sans rien créer ; envoi encore en cours : 409 ; même clé pour un autre type : 422. Un échec qui ne laisse rien rend la clé.
     */
    @PostMapping("/app/{id}/api/dossiers")
    ResponseEntity<?> create(@PathVariable("id") String id,
            @RequestBody(required = false) CreateDossierRequest request,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey, Authentication authentication) {
        return answer(id, authentication, "dossier-create", null, scope -> {
            if (!writeAllowed(scope)) {
                return tooMany();
            }
            if (request == null || request.type() == null || !scope.manifest().dossierTypes().contains(request.type())) {
                return notFound();
            }
            Map<String, Object> fields = request.fields() == null ? Map.of() : request.fields();
            if (fields.size() > MAX_VARIABLES) {
                throw new IllegalArgumentException("fields");
            }
            if (idempotencyKey == null || !IDEMPOTENCY_KEY.matcher(idempotencyKey).matches()) {
                throw new IllegalArgumentException("Idempotency-Key");
            }
            DossierType type = types.getByCode(tenantProperties.id(), request.type(), scope.actor());
            String label = request.label() == null || request.label().isBlank() ? type.label() : request.label().strip();
            if (label.length() > MAX_LABEL) {
                throw new IllegalArgumentException("label");
            }
            // vérifié avant de créer : un type sans processus configuré ne doit pas laisser de dossier clos à chaque essai
            var config = workflowConfigs.getByKey(type.workflowKey()).orElse(null);
            // si le démarrage passe lui-même le dossier à OUVERT, on démarre depuis le brouillon (OUVERT vers OUVERT est refusé)
            boolean openFirst = config != null && !(config.onStartDossierStatus() == DossierStatus.OUVERT
                    && config.allowsDossierStatus(DossierStatus.DRAFT));
            if (config == null || !config.allowsDossierStatus(openFirst ? DossierStatus.OUVERT : DossierStatus.DRAFT)) {
                return unprocessable();
            }
            var key = new UiCreationKeyStore.Key(tenantProperties.id(), id, scope.viewer().userId(), idempotencyKey);
            var reservation = creationKeys.reserve(key, type.code());
            switch (reservation.state()) {
                case DONE -> {
                    return replay(scope, reservation.dossierId());
                }
                case IN_PROGRESS -> {
                    return ResponseEntity.status(HttpStatus.CONFLICT).header("Retry-After", "2").cacheControl(CacheControl.noStore())
                            .build();
                }
                case MISMATCH -> {
                    return unprocessable();
                }
                case RESERVED -> {
                    // cette requête crée
                }
            }
            Dossier dossier;
            try {
                dossier = createDossier.create(new CreateDossierUseCase.CreateDossierCommand(tenantProperties.id(), type.code(), label,
                        fields, scope.actor().userId()), scope.actor());
            } catch (DossierFieldValidationException e) {
                creationKeys.release(key);
                return invalid(e);
            } catch (RuntimeException e) {
                creationKeys.release(key);
                throw e;
            }
            // attaché tout de suite : une interruption après ce point ne fait pas créer un second dossier au renvoi
            creationKeys.bind(key, dossier.id());
            SecurityAuditLog.uiAppApi(scope.viewer().userId(), id, "dossier-create-target", "attempt", dossier.id());
            try {
                if (openFirst) {
                    updateStatus.update(new UpdateDossierStatusUseCase.UpdateDossierStatusCommand(dossier.id(), DossierStatus.OUVERT,
                            scope.actor().userId(), null), scope.actor());
                }
                var started = starter.start(dossier.id(), type.workflowKey(), Map.of(), "portal-" + UUID.randomUUID(),
                        scope.actor().userId());
                SecurityAuditLog.uiAppApi(scope.viewer().userId(), id, "dossier-create-target", "created", dossier.id());
                String status = dossiers.get(dossier.id(), scope.actor()).status().name();
                return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                        .body(new CreatedResponse(dossier.id(), dossier.reference(), status, started.link().status()));
            } catch (RuntimeException failure) {
                if (closeUnlessRunning(scope, id, dossier.id(), failure)) {
                    creationKeys.release(key);
                }
                return unprocessable();
            }
        });
    }

    /** Renvoi d'une création déjà faite : le dossier existant, relu avec les droits de l'utilisateur. */
    private ResponseEntity<?> replay(Scope scope, UUID dossierId) {
        Dossier dossier = dossiers.get(dossierId, scope.actor());
        return ok(new CreatedResponse(dossier.id(), dossier.reference(), dossier.status().name(),
                workflows.latest(dossier.id()).map(be.myrmacta.domain.dossier.model.DossierWorkflowLink::status).orElse(null)));
    }

    private static ResponseEntity<Void> unprocessable() {
        return ResponseEntity.status(HttpStatus.UNPROCESSABLE_CONTENT).cacheControl(CacheControl.noStore()).build();
    }

    /**
     * Compensation d'un démarrage raté. Un lien de processus encore vivant (moteur démarré, confirmation échouée) interdit la clôture :
     * le dossier reste en l'état pour l'administrateur. Un brouillon ne se clôt pas (transition refusée) : il reste, et le journal le dit.
     * Aucun détail n'est renvoyé au client. Vrai si le dossier a été clos : la clé d'idempotence peut être rendue.
     */
    private boolean closeUnlessRunning(Scope scope, String appId, UUID dossierId, RuntimeException failure) {
        String outcome = "left-running";
        if (workflows.latest(dossierId).filter(link -> link.endedAt() == null).isEmpty()) {
            try {
                updateStatus.update(new UpdateDossierStatusUseCase.UpdateDossierStatusCommand(dossierId, DossierStatus.CLOTURE,
                        scope.actor().userId(), null), scope.actor());
                outcome = "closed";
            } catch (RuntimeException closing) {
                failure.addSuppressed(closing);
                outcome = "left-open";
            }
        }
        SecurityAuditLog.uiAppApi(scope.viewer().userId(), appId, "dossier-create-target", outcome, dossierId);
        LoggerFactory.getLogger(UiAppApiController.class).warn("portal dossier start failed ({}): {}", outcome, dossierId, failure);
        return "closed".equals(outcome);
    }

    record UpdateFieldsRequest(Map<String, Object> fields, Long expectedVersion) {}

    record UpdatedResponse(UUID id, long version) {}

    /**
     * Modification des champs (A3c.2) : même cas d'usage que {@code PATCH /api/dossiers/{id}/fields} (droit d'édition, statut,
     * règles du type, champs pilotés par le processus refusés), borné aux types de l'interface. La version lue est obligatoire :
     * pas d'écrasement silencieux (409).
     */
    @PatchMapping("/app/{id}/api/dossiers/{dossierId}")
    ResponseEntity<?> update(@PathVariable("id") String id, @PathVariable("dossierId") UUID dossierId,
            @RequestBody(required = false) UpdateFieldsRequest request, HttpServletRequest httpRequest, Authentication authentication) {
        return answer(id, authentication, "dossier-update", dossierId, scope -> {
            if (!writeAllowed(scope)) {
                return tooMany();
            }
            Dossier dossier = dossiers.get(dossierId, scope.actor());
            if (!scope.manifest().dossierTypes().contains(dossier.dossierTypeCode())) {
                return notFound();
            }
            if (request == null || request.fields() == null || request.fields().isEmpty() || request.fields().size() > MAX_VARIABLES
                    || request.expectedVersion() == null) {
                throw new IllegalArgumentException("fields");
            }
            try {
                var result = updateFields.update(new UpdateDossierFieldsUseCase.UpdateDossierFieldsCommand(dossierId, request.fields(),
                        scope.actor().userId(), request.expectedVersion()), scope.actor());
                for (String field : result.sensitiveFieldsChanged()) {
                    SecurityAuditLog.sensitiveFieldChanged(httpRequest, authentication, dossierId, field);
                }
                return ok(new UpdatedResponse(dossierId, result.dossier().version()));
            } catch (DossierFieldValidationException e) {
                return invalid(e);
            } catch (DossierConflictException e) {
                return ResponseEntity.status(HttpStatus.CONFLICT).cacheControl(CacheControl.noStore()).build();
            }
        });
    }

    private static ResponseEntity<ValidationResponse> invalid(DossierFieldValidationException e) {
        // le champ et le code seulement (comme pour les connecteurs) : jamais la valeur saisie
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore()).body(new ValidationResponse(
                e.errors().stream().map(error -> new FieldErrorResponse(error.field(), error.code())).toList()));
    }

    /** « M'assigner » : les mêmes droits que {@code /api/workflow-links/…/claim}, bornés aux dossiers des types de l'interface. */
    @PostMapping("/app/{id}/api/tasks/{taskId}/claim")
    ResponseEntity<?> claim(@PathVariable("id") String id, @PathVariable("taskId") String taskId, Authentication authentication) {
        return answer(id, authentication, "task-claim", null, scope -> {
            if (!writeAllowed(scope)) {
                return tooMany();
            }
            Dossier dossier = declaredDossierOf(scope, taskId);
            SecurityAuditLog.uiAppApi(scope.viewer().userId(), id, "task-claim-target", "attempt", dossier.id());
            UUID linkId = workflows.latest(dossier.id()).map(be.myrmacta.domain.dossier.model.DossierWorkflowLink::id)
                    .orElseThrow(() -> new WorkflowTaskNotFoundException("task"));
            transaction.executeWithoutResult(status -> claimTask.claim(linkId, taskId, scope.actor()));
            return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
        });
    }

    /** Terminer une tâche : même cas d'usage que {@code /api/workflow-tasks/{id}/complete} (droits d'édition, schéma de question). */
    @PostMapping("/app/{id}/api/tasks/{taskId}/complete")
    ResponseEntity<?> complete(@PathVariable("id") String id, @PathVariable("taskId") String taskId,
            @RequestBody(required = false) CompleteRequest request, Authentication authentication) {
        return answer(id, authentication, "task-complete", null, scope -> {
            if (!writeAllowed(scope)) {
                return tooMany();
            }
            Map<String, Object> variables = request == null || request.variables() == null ? Map.of() : request.variables();
            if (variables.size() > MAX_VARIABLES) {
                throw new IllegalArgumentException("variables");
            }
            Dossier dossier = declaredDossierOf(scope, taskId);
            SecurityAuditLog.uiAppApi(scope.viewer().userId(), id, "task-complete-target", "attempt", dossier.id());
            accessGuard.requireEditable(dossier.id(), scope.actor());
            transaction.executeWithoutResult(status -> completeTask.complete(taskId, dossier.id().toString(), variables, scope.actor()));
            return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
        });
    }

    record AssigneeRequest(String assigneeId) {}

    record GroupRequest(String groupCode) {}

    record AssignableUser(String userId, String displayName) {}

    record AssignableGroup(String code, String label) {}

    /** Le lien de processus du dossier d'une tâche, après les mêmes contrôles que la prise et la clôture. */
    private UUID linkOfTask(Scope scope, String taskId) {
        Dossier dossier = declaredDossierOf(scope, taskId);
        SecurityAuditLog.uiAppApi(scope.viewer().userId(), scope.appId(), "task-reassign-target", "attempt", dossier.id());
        return workflows.latest(dossier.id()).map(be.myrmacta.domain.dossier.model.DossierWorkflowLink::id)
                .orElseThrow(() -> new WorkflowTaskNotFoundException("task"));
    }

    /** Les personnes à qui la tâche peut être réaffectée : droits du cas d'usage (administrateurs, responsable du groupe de la tâche §177), sans adresse e-mail. */
    @GetMapping("/app/{id}/api/tasks/{taskId}/assignable-users")
    ResponseEntity<?> assignable(@PathVariable("id") String id, @PathVariable("taskId") String taskId, Authentication authentication) {
        return answer(id, authentication, "task-assignable", null, scope -> ok(assignableUsers
                .listAssignableUsers(linkOfTask(scope, taskId), taskId, scope.actor()).stream()
                .map(user -> new AssignableUser(user.userId(), publicName(user.userId(), user.displayName())))
                .toList()));
    }

    /** Les groupes que l'interface nomme dans ses rôles : les seules destinations proposées (jamais l'annuaire des groupes). */
    @GetMapping("/app/{id}/api/groups")
    ResponseEntity<?> assignableGroups(@PathVariable("id") String id, Authentication authentication) {
        return answer(id, authentication, "groups", null, scope -> {
            Set<String> codes = scope.manifest().roles().values().stream().flatMap(Set::stream).collect(java.util.stream.Collectors.toSet());
            return ok(groups.list().stream().filter(group -> codes.contains(group.code()))
                    .map(group -> new AssignableGroup(group.code(), group.label())).toList());
        });
    }

    @PostMapping("/app/{id}/api/tasks/{taskId}/reassign")
    ResponseEntity<?> reassign(@PathVariable("id") String id, @PathVariable("taskId") String taskId,
            @RequestBody(required = false) AssigneeRequest request, Authentication authentication) {
        return answer(id, authentication, "task-reassign", null, scope -> {
            if (!writeAllowed(scope)) {
                return tooMany();
            }
            UUID linkId = linkOfTask(scope, taskId);
            if (request == null || request.assigneeId() == null || request.assigneeId().isBlank()) {
                throw new IllegalArgumentException("assigneeId");
            }
            transaction.executeWithoutResult(status -> reassignTask.reassign(linkId, taskId, request.assigneeId(), scope.actor()));
            // après succès : la cible a été acceptée par le cas d'usage
            SecurityAuditLog.uiAppReassigned(scope.viewer().userId(), id, "user", request.assigneeId());
            return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
        });
    }

    /** Vers un des groupes de l'interface seulement. */
    @PostMapping("/app/{id}/api/tasks/{taskId}/reassign-group")
    ResponseEntity<?> reassignToGroup(@PathVariable("id") String id, @PathVariable("taskId") String taskId,
            @RequestBody(required = false) GroupRequest request, Authentication authentication) {
        return answer(id, authentication, "task-reassign-group", null, scope -> {
            if (!writeAllowed(scope)) {
                return tooMany();
            }
            UUID linkId = linkOfTask(scope, taskId);
            if (request == null || request.groupCode() == null
                    || scope.manifest().roles().values().stream().noneMatch(codes -> codes.contains(request.groupCode()))) {
                throw new IllegalArgumentException("groupCode");
            }
            transaction.executeWithoutResult(status -> reassignGroup.reassign(linkId, taskId, request.groupCode(), scope.actor()));
            SecurityAuditLog.uiAppReassigned(scope.viewer().userId(), id, "group", request.groupCode());
            return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
        });
    }

    /** Toute autre route sous l'API : 404 vide (jamais la coquille HTML). */
    @GetMapping({"/app/{id}/api", "/app/{id}/api/", "/app/{id}/api/{*rest}"})
    ResponseEntity<Void> unknownRoute() {
        return notFound();
    }

    /** Trop de lectures d'interfaces en cours : refusé après l'attente maximale, à réessayer. */
    @ExceptionHandler(be.myrmacta.domain.promotion.model.UiAppBusyException.class)
    ResponseEntity<Void> busy() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).header("Retry-After", "2").cacheControl(CacheControl.noStore()).build();
    }

    /** Un identifiant de dossier mal formé : même 404 vide. */
    @ExceptionHandler(org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class)
    ResponseEntity<Void> badArgument() {
        return notFound();
    }
}
