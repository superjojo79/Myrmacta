package be.myrmacta.domain.workflow.usecase;

import be.myrmacta.domain.dossier.DossierAccessPolicy;
import be.myrmacta.domain.dossier.DossierFieldRedactor;
import be.myrmacta.domain.dossier.model.AccessContext;
import be.myrmacta.domain.dossier.model.AccessDeniedException;
import be.myrmacta.domain.dossier.model.Dossier;
import be.myrmacta.domain.dossier.model.DossierNotFoundException;
import be.myrmacta.domain.dossier.model.DossierElement;
import be.myrmacta.domain.dossier.model.ElementType;
import be.myrmacta.domain.dossier.model.DossierType;
import be.myrmacta.domain.dossier.model.DossierWorkflowLink;
import be.myrmacta.domain.dossier.model.DossierWorkflowLinkNotFoundException;
import be.myrmacta.domain.dossier.model.FieldDefinition;
import be.myrmacta.domain.dossier.port.in.ListDossierRelationsUseCase;
import be.myrmacta.domain.dossier.port.out.DossierElementRepository;
import be.myrmacta.domain.dossier.port.out.DossierRepository;
import be.myrmacta.domain.dossier.port.out.DossierTypeRepository;
import be.myrmacta.domain.dossier.port.out.DossierWorkflowLinkRepository;
import be.myrmacta.domain.notification.model.NotificationChannel;
import be.myrmacta.domain.notification.model.NotificationEvent;
import be.myrmacta.domain.notification.port.in.SendNotificationUseCase;
import be.myrmacta.domain.shared.PageQuery;
import be.myrmacta.domain.shared.PageResult;
import be.myrmacta.domain.user.model.KnownUser;
import be.myrmacta.domain.user.model.UserGroup;
import be.myrmacta.domain.user.port.in.UserGroupsUseCase;
import be.myrmacta.domain.user.port.out.KnownUserRepository;
import be.myrmacta.domain.workflow.model.ActivityHistoryEntry;
import be.myrmacta.domain.workflow.model.WorkflowDiagramView;
import be.myrmacta.domain.workflow.model.WorkflowLinkDossierView;
import be.myrmacta.domain.workflow.model.WorkflowProcessInstanceMissingException;
import be.myrmacta.domain.workflow.model.WorkflowTaskView;
import be.myrmacta.domain.workflow.port.in.ClaimWorkflowTaskUseCase;
import be.myrmacta.domain.workflow.port.in.GetWorkflowDiagramUseCase;
import be.myrmacta.domain.workflow.port.in.GetWorkflowHistoryUseCase;
import be.myrmacta.domain.workflow.port.in.GetWorkflowLinkDossierUseCase;
import be.myrmacta.domain.workflow.port.in.GetWorkflowTasksUseCase;
import be.myrmacta.domain.workflow.port.in.ListAssignableUsersUseCase;
import be.myrmacta.domain.workflow.port.in.ReassignWorkflowTaskUseCase;
import be.myrmacta.domain.workflow.port.out.WorkflowParticipantPort;
import be.myrmacta.domain.workflow.port.out.WorkflowVisualizationPort;
import java.time.Clock;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

public final class WorkflowLinkVisualizationUseCaseImpl implements
        GetWorkflowDiagramUseCase,
        GetWorkflowHistoryUseCase,
        GetWorkflowTasksUseCase,
        GetWorkflowLinkDossierUseCase,
        ReassignWorkflowTaskUseCase,
        ClaimWorkflowTaskUseCase,
        ListAssignableUsersUseCase {

    private final String tenantId;
    private final DossierWorkflowLinkRepository linkRepository;
    private final DossierRepository dossierRepository;
    private final DossierTypeRepository dossierTypeRepository;
    private final DossierElementRepository elementRepository;
    private final ListDossierRelationsUseCase listDossierRelationsUseCase;
    private final WorkflowVisualizationPort visualizationPort;
    private final WorkflowParticipantPort participantPort;
    private final DossierAccessPolicy dossierAccessPolicy;
    private final SendNotificationUseCase sendNotificationUseCase;
    private final KnownUserRepository knownUserRepository;
    private final UserGroupsUseCase userGroups;
    private final Clock clock;

    public WorkflowLinkVisualizationUseCaseImpl(
            String tenantId,
            DossierWorkflowLinkRepository linkRepository,
            DossierRepository dossierRepository,
            DossierTypeRepository dossierTypeRepository,
            DossierElementRepository elementRepository,
            ListDossierRelationsUseCase listDossierRelationsUseCase,
            WorkflowVisualizationPort visualizationPort,
            WorkflowParticipantPort participantPort,
            DossierAccessPolicy dossierAccessPolicy,
            SendNotificationUseCase sendNotificationUseCase,
            KnownUserRepository knownUserRepository,
            UserGroupsUseCase userGroups,
            Clock clock) {
        this.tenantId = Objects.requireNonNull(tenantId, "tenantId");
        this.linkRepository = Objects.requireNonNull(linkRepository, "linkRepository");
        this.dossierRepository = Objects.requireNonNull(dossierRepository, "dossierRepository");
        this.dossierTypeRepository = Objects.requireNonNull(dossierTypeRepository, "dossierTypeRepository");
        this.elementRepository = Objects.requireNonNull(elementRepository, "elementRepository");
        this.listDossierRelationsUseCase =
                Objects.requireNonNull(listDossierRelationsUseCase, "listDossierRelationsUseCase");
        this.visualizationPort = Objects.requireNonNull(visualizationPort, "visualizationPort");
        this.participantPort = Objects.requireNonNull(participantPort, "participantPort");
        this.dossierAccessPolicy = Objects.requireNonNull(dossierAccessPolicy, "dossierAccessPolicy");
        this.sendNotificationUseCase = Objects.requireNonNull(sendNotificationUseCase, "sendNotificationUseCase");
        this.knownUserRepository = Objects.requireNonNull(knownUserRepository, "knownUserRepository");
        this.userGroups = Objects.requireNonNull(userGroups, "userGroups");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public WorkflowDiagramView getDiagram(UUID linkId, AccessContext.User actor) {
        DossierWorkflowLink link = requireReadableLink(linkId, actor);
        return visualizationPort.getDiagram(requireProcessInstance(link), tenantId);
    }

    @Override
    public PageResult<ActivityHistoryEntry> getHistory(UUID linkId, AccessContext.User actor, PageQuery query) {
        DossierWorkflowLink link = requireReadableLink(linkId, actor);
        return visualizationPort.getHistory(requireProcessInstance(link), tenantId, query);
    }

    @Override
    public PageResult<WorkflowTaskView> getTasks(UUID linkId, AccessContext.User actor, PageQuery query) {
        // D-ASSIGN-CLAIM : un éditeur du dossier voit les tâches même sans y avoir encore participé,
        // sinon il ne pourrait jamais prendre une tâche libre. Diagramme et historique restent
        // réservés aux participants.
        DossierWorkflowLink link = loadTenantLink(linkId);
        if (!isAdmin(actor)
                && !participantPort.findParticipantUserIds(link).contains(actor.userId())
                && !canEditLinkedDossier(link, actor)) {
            throw new AccessDeniedException("User is not a workflow participant nor a dossier editor");
        }
        PageResult<WorkflowTaskView> page = visualizationPort.listActiveTasks(requireProcessInstance(link), tenantId, query);
        return markReassignable(page, link, actor);
    }

    private PageResult<WorkflowTaskView> markReassignable(PageResult<WorkflowTaskView> page, DossierWorkflowLink link,
            AccessContext.User actor) {
        boolean admin = isAdmin(actor);
        Set<String> mine = admin ? Set.of() : responsibleGroups(actor.userId());
        if (!admin && (mine.isEmpty() || !canEditLinkedDossier(link, actor))) {
            return page;
        }
        return new PageResult<>(page.content().stream()
                .map(task -> task.withReassignable(admin || task.candidateGroups().stream().anyMatch(mine::contains)))
                .toList(), page.page(), page.size(), page.totalElements(), page.totalPages());
    }

    @Override
    public WorkflowLinkDossierView getDossier(UUID linkId, AccessContext.User actor) {
        DossierWorkflowLink link = requireReadableLink(linkId, actor);
        Dossier dossier = dossierRepository.findById(link.dossierId())
                .filter(candidate -> tenantId.equals(candidate.tenantId()))
                .orElseThrow(() -> new DossierNotFoundException("Dossier not found: " + link.dossierId()));
        dossierAccessPolicy.assertCanView(dossier, actor);
        var elements = elementRepository.findByDossierIdOrderByAddedAtAsc(link.dossierId());
        var relations = listDossierRelationsUseCase.list(link.dossierId(), actor);
        return new WorkflowLinkDossierView(redactSensitiveFields(dossier, actor), elements, relations);
    }

    private Dossier redactSensitiveFields(Dossier dossier, AccessContext.User actor) {
        List<FieldDefinition> fieldDefinitions = dossierTypeRepository
                .findByCode(dossier.tenantId(), dossier.dossierTypeCode())
                .map(DossierType::fieldDefinitions)
                .orElseGet(List::of);
        return DossierFieldRedactor.redact(dossier, fieldDefinitions, actor);
    }

    @Override
    public void reassign(UUID linkId, String taskId, String assigneeId, AccessContext.User actor) {
        boolean admin = isAdmin(actor);
        Set<String> mine = admin ? Set.of() : requireResponsible(actor);
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("taskId is required");
        }
        if (assigneeId == null || assigneeId.isBlank()) {
            throw new IllegalArgumentException("assigneeId is required");
        }
        DossierWorkflowLink link = loadTenantLink(linkId);
        Delegation delegation = admin ? null : delegation(link, taskId, mine, actor);
        String processInstanceId = requireProcessInstance(link);
        if (admin) {
            // Guard against typos: assigneeId must be a recognized participant or configured observer,
            // or a user of the local directory (D-ASSIGN-DIR) who can edit the dossier — assigning a
            // task to someone who could not complete it would only strand it.
            if (!participantPort.findParticipantUserIds(link).contains(assigneeId)
                    && !isAssignableKnownUser(link, assigneeId)) {
                throw new IllegalArgumentException(
                        "assigneeId is neither a participant of this workflow nor a known user who can edit the dossier: "
                                + assigneeId);
            }
        } else if (!delegation.members().contains(assigneeId) || !isAssignableKnownUser(link, assigneeId)) {
            throw new IllegalArgumentException("assigneeId is not a member of your group who can edit the dossier");
        }
        visualizationPort.reassignTask(processInstanceId, taskId, assigneeId, tenantId);
        // M5 (TODO §66), transactional semantics fixed per F4 (Phase 10 adversarial review): not
        // wrapped in try/catch — unlike WorkflowStateEventListener (an async engine-event reaction
        // outside the request), this runs inside the synchronous admin request, and
        // WorkflowLinkVisualizationController#reassign is now @Transactional so a send() failure
        // rolls back the reassignTask(...) call above together with it (Flowable's TaskService
        // participates in the ambient Spring transaction) instead of leaving the reassignment
        // committed while the caller sees a 500. Propagating the failure here (rather than
        // swallowing it) is consistent with every other write use case in this bounded context
        // (domain must not depend on org.slf4j — ArchUnit — so silent swallow-without-logging is
        // not an option here the way it is in an infrastructure listener).
        // Known overlap, not a bug: Flowable's taskService.setAssignee (called by
        // visualizationPort.reassignTask) also fires TASK_ASSIGNED, which
        // WorkflowStateEventListener already turns into a generic WORKFLOW_STATE_CHANGED
        // broadcast to *all* participants — the new assignee receives both that broadcast and
        // this targeted TASK_REASSIGNED. Left as-is (documented, not silently accepted).
        sendNotificationUseCase.send(
                new NotificationEvent(
                        List.of(NotificationChannel.BROWSER),
                        null,
                        null,
                        null,
                        assigneeId,
                        null,
                        Map.of(
                                "type", "TASK_REASSIGNED",
                                "title", "Tâche réassignée",
                                "body", "Une tâche du workflow vous a été réassignée.",
                                "linkId", link.id().toString(),
                                "dossierId", link.dossierId().toString(),
                                "taskId", taskId)),
                tenantId);
        if (delegation != null) {
            traceDelegation(link, delegation.task(), assigneeId, actor);
        }
    }

    /** §177 — un non-administrateur confie la tâche : la trace reste dans le dossier. */
    private void traceDelegation(DossierWorkflowLink link, WorkflowTaskView task, String assigneeId, AccessContext.User actor) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("event", "TASK_PERSON_REASSIGNED");
        metadata.put("taskId", task.taskId());
        // une tâche BPMN peut ne pas avoir de nom : les métadonnées n'acceptent pas de valeur nulle
        String taskName = task.name() == null || task.name().isBlank() ? task.taskDefinitionKey() : task.name();
        metadata.put("taskName", taskName);
        if (task.assignee() != null) {
            metadata.put("fromAssignee", task.assignee());
        }
        metadata.put("toAssignee", assigneeId);
        String name = knownUserRepository.findById(tenantId, assigneeId).map(user -> safeName(user)).orElse(assigneeId);
        elementRepository.save(new DossierElement(UUID.randomUUID(), link.dossierId(), tenantId, ElementType.NOTE,
                "Tâche « " + taskName + " » confiée à " + name, null, metadata, actor.userId(), clock.instant(), null));
    }

    /** Faute de nom connu, le nom affiché vaut l'adresse e-mail : on rend alors l'identifiant. */
    private static String safeName(KnownUser user) {
        return user.displayName() == null || user.displayName().contains("@") ? user.userId() : user.displayName();
    }

    /** La tâche et les personnes à qui un responsable peut la confier. */
    private record Delegation(WorkflowTaskView task, Set<String> members) {}

    /** Refus avant toute lecture de la tâche pour qui n'est responsable d'aucun groupe. */
    private Set<String> requireResponsible(AccessContext.User actor) {
        Set<String> mine = responsibleGroups(actor.userId());
        if (mine.isEmpty()) {
            throw new AccessDeniedException("Workflow task reassignment requires an administrator or a group responsible");
        }
        return mine;
    }

    private Delegation delegation(DossierWorkflowLink link, String taskId, Set<String> mine, AccessContext.User actor) {
        dossierAccessPolicy.assertCanEdit(loadLinkedDossier(link), actor);
        WorkflowTaskView task = visualizationPort.activeTask(requireProcessInstance(link), taskId, tenantId);
        List<String> groups = task.candidateGroups().stream().filter(mine::contains).toList();
        if (groups.isEmpty()) {
            throw new AccessDeniedException("This task does not belong to a group you are responsible for");
        }
        Set<String> members = new HashSet<>();
        groups.forEach(group -> members.addAll(userGroups.membersOf(group)));
        return new Delegation(task, members);
    }

    private Set<String> responsibleGroups(String userId) {
        return userGroups.list().stream()
                .filter(group -> group.responsibleIds().contains(userId))
                .map(UserGroup::code)
                .collect(Collectors.toSet());
    }

    @Override
    public void claim(UUID linkId, String taskId, AccessContext.User actor) {
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("taskId is required");
        }
        DossierWorkflowLink link = loadTenantLink(linkId);
        String processInstanceId = requireProcessInstance(link);
        dossierAccessPolicy.assertCanEdit(loadLinkedDossier(link), actor);
        // Pas de notification : l'acteur s'assigne lui-même.
        visualizationPort.claimTask(processInstanceId, taskId, actor.userId(), tenantId);
    }

    @Override
    public List<KnownUser> listAssignableUsers(UUID linkId, String taskId, AccessContext.User actor) {
        if (isAdmin(actor)) {
            Dossier dossier = loadLinkedDossier(loadTenantLink(linkId));
            return knownUserRepository.findAll(tenantId).stream()
                    .filter(user -> canEdit(dossier, user))
                    .toList();
        }
        Set<String> mine = requireResponsible(actor);
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("taskId is required");
        }
        DossierWorkflowLink link = loadTenantLink(linkId);
        Set<String> members = delegation(link, taskId, mine, actor).members();
        Dossier dossier = loadLinkedDossier(link);
        return knownUserRepository.findAll(tenantId).stream()
                .filter(user -> members.contains(user.userId()) && canEdit(dossier, user))
                .map(user -> new KnownUser(user.tenantId(), user.userId(), safeName(user), null, user.roles(), user.idpGroups(),
                        user.lastLoginAt()))
                .toList();
    }

    private boolean isAssignableKnownUser(DossierWorkflowLink link, String userId) {
        return knownUserRepository.findById(tenantId, userId)
                .filter(user -> canEdit(loadLinkedDossier(link), user))
                .isPresent();
    }

    private boolean canEdit(Dossier dossier, KnownUser user) {
        return dossierAccessPolicy.canEdit(dossier, AccessContext.user(user.userId(), user.roles()));
    }

    private boolean canEditLinkedDossier(DossierWorkflowLink link, AccessContext.User actor) {
        return dossierRepository.findById(link.dossierId())
                .filter(dossier -> tenantId.equals(dossier.tenantId()))
                .map(dossier -> dossierAccessPolicy.canEdit(dossier, actor))
                .orElse(false);
    }

    private Dossier loadLinkedDossier(DossierWorkflowLink link) {
        return dossierRepository.findById(link.dossierId())
                .filter(dossier -> tenantId.equals(dossier.tenantId()))
                .orElseThrow(() -> new DossierNotFoundException("Dossier not found: " + link.dossierId()));
    }

    private DossierWorkflowLink requireReadableLink(UUID linkId, AccessContext.User actor) {
        DossierWorkflowLink link = loadTenantLink(linkId);
        if (!isAdmin(actor) && !participantPort.findParticipantUserIds(link).contains(actor.userId())) {
            throw new AccessDeniedException("User is not a workflow participant");
        }
        return link;
    }

    private DossierWorkflowLink loadTenantLink(UUID linkId) {
        return linkRepository.findById(linkId)
                .filter(link -> tenantId.equals(link.tenantId()))
                .orElseThrow(() -> new DossierWorkflowLinkNotFoundException("Workflow link not found: " + linkId));
    }

    private static boolean isAdmin(AccessContext.User actor) {
        return actor.hasRole("TENANT_ADMIN") || actor.hasRole("WORKFLOW_ADMIN");
    }

    private static String requireProcessInstance(DossierWorkflowLink link) {
        if (link.processInstanceId() == null || link.processInstanceId().isBlank()) {
            throw new WorkflowProcessInstanceMissingException(
                    "Workflow link has no process instance: " + link.id());
        }
        return link.processInstanceId();
    }
}
