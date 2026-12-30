package be.myrmacta.domain.readiness.usecase;

import be.myrmacta.domain.connector.model.ConnectorInstanceData;
import be.myrmacta.domain.connector.port.out.ConnectorCatalog;
import be.myrmacta.domain.connector.port.out.ConnectorInstanceRepository;
import be.myrmacta.domain.deadline.model.TenantCalendar;
import be.myrmacta.domain.deadline.port.out.TenantCalendarRepository;
import be.myrmacta.domain.document.model.DocumentTemplate;
import be.myrmacta.domain.document.port.out.DocumentTemplateRepository;
import be.myrmacta.domain.document.port.out.TemplateFieldReferences;
import be.myrmacta.domain.dossier.TenantAdminGuard;
import be.myrmacta.domain.dossier.model.AccessContext;
import be.myrmacta.domain.dossier.model.DossierNotFoundException;
import be.myrmacta.domain.dossier.model.DossierPermission;
import be.myrmacta.domain.dossier.model.DossierType;
import be.myrmacta.domain.dossier.model.FieldDefinition;
import be.myrmacta.domain.dossier.model.DossierTypeAclEntry;
import be.myrmacta.domain.dossier.model.DossierTypeGroupAclEntry;
import be.myrmacta.domain.dossier.port.out.DossierTypeAclRepository;
import be.myrmacta.domain.dossier.port.out.DossierTypeGroupAclRepository;
import be.myrmacta.domain.dossier.port.out.DossierTypeRepository;
import be.myrmacta.domain.notification.template.port.out.NotificationTemplateRepository;
import be.myrmacta.domain.readiness.model.ReadinessCheck;
import be.myrmacta.domain.readiness.model.ReadinessFinding;
import be.myrmacta.domain.readiness.model.ReadinessReport;
import be.myrmacta.domain.readiness.port.in.AssessDossierTypeReadinessUseCase;
import be.myrmacta.domain.reporting.model.TenantSlaSettings;
import be.myrmacta.domain.reporting.port.out.TenantSlaSettingsRepository;
import be.myrmacta.domain.user.model.UserGroup;
import be.myrmacta.domain.user.port.in.UserGroupsUseCase;
import be.myrmacta.domain.workflow.model.ProcessActivity;
import be.myrmacta.domain.workflow.model.WorkflowStatusDefinition;
import be.myrmacta.domain.workflow.model.WorkflowTypeConfig;
import be.myrmacta.domain.workflow.palette.BlockParameterUsage;
import be.myrmacta.domain.workflow.palette.port.out.BlockReferenceLookupPort;
import be.myrmacta.domain.workflow.palette.port.out.ReferenceStatus;
import be.myrmacta.domain.workflow.port.out.BpmnDraftRepository;
import be.myrmacta.domain.workflow.port.out.BpmnParserPort;
import be.myrmacta.domain.workflow.port.out.DmnDeploymentPort;
import be.myrmacta.domain.workflow.port.out.DmnDraftRepository;
import be.myrmacta.domain.workflow.port.out.TaskQuestionSchemaRepository;
import be.myrmacta.domain.workflow.port.out.WorkflowDeploymentPort;
import be.myrmacta.domain.workflow.port.out.WorkflowTypeConfigRepository;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * §183 — bilan de mise en service : lit le type, son processus <b>publié</b> et les ressources que ce processus désigne.
 * Rien n'est écrit et aucun état n'est mémorisé : le bilan se recalcule à chaque lecture.
 */
public final class AssessDossierTypeReadinessUseCaseImpl implements AssessDossierTypeReadinessUseCase {

    private static final String USER_QUESTION = "user-question:";
    private static final String DOCUMENT_GENERATION_FORM = "document-generation";
    private static final String VARIABLE = "variable:";
    private static final String WORKING_DAYS = "OUVRABLE";

    /** Ports lus par le bilan, groupés pour garder un constructeur lisible. */
    public record Sources(
            DossierTypeRepository dossierTypes,
            DossierTypeAclRepository personalAccess,
            DossierTypeGroupAclRepository groupAccess,
            UserGroupsUseCase groups,
            WorkflowTypeConfigRepository workflowConfigs,
            WorkflowDeploymentPort deployments,
            BpmnDraftRepository bpmnDrafts,
            BpmnParserPort bpmn,
            BlockReferenceLookupPort references,
            DmnDeploymentPort decisions,
            DmnDraftRepository dmnDrafts,
            TaskQuestionSchemaRepository questionSchemas,
            DocumentTemplateRepository documentTemplates,
            TemplateFieldReferences templateFieldReferences,
            NotificationTemplateRepository notificationTemplates,
            ConnectorInstanceRepository connectors,
            ConnectorCatalog connectorCatalog,
            TenantCalendarRepository calendar,
            TenantSlaSettingsRepository slaSettings) {}

    private final String tenantId;
    private final TenantAdminGuard guard;
    private final Sources sources;

    public AssessDossierTypeReadinessUseCaseImpl(String tenantId, TenantAdminGuard guard, Sources sources) {
        this.tenantId = Objects.requireNonNull(tenantId, "tenantId");
        this.guard = Objects.requireNonNull(guard, "guard");
        this.sources = Objects.requireNonNull(sources, "sources");
    }

    @Override
    public ReadinessReport assess(String dossierTypeCode, AccessContext.User actor) {
        guard.requireTenantAdmin(actor);
        DossierType type = sources.dossierTypes().findByCode(tenantId, dossierTypeCode)
                .orElseThrow(() -> new DossierNotFoundException("Dossier type not found: " + tenantId + "/" + dossierTypeCode));
        List<ReadinessFinding> findings = new ArrayList<>();
        if (!type.active()) {
            findings.add(ReadinessFinding.of(ReadinessCheck.TYPE_INACTIVE, type.code()));
        }
        String processKey = type.workflowKey();
        Optional<WorkflowTypeConfig> config = sources.workflowConfigs().findByWorkflowKey(tenantId, processKey);
        if (config.isEmpty()) {
            findings.add(ReadinessFinding.of(ReadinessCheck.WORKFLOW_CONFIG_MISSING, processKey));
        }
        Optional<byte[]> published = sources.deployments().findDeployedXml(tenantId, processKey);
        checkPublication(processKey, published.isPresent(), findings);
        List<ProcessActivity> activities = published.map(sources.bpmn()::extractActivities).orElse(List.of());
        published.ifPresent(xml -> {
            checkReferences(processKey, config, xml, activities, findings);
            checkDecisions(xml, findings);
        });
        activities.forEach(activity -> checkActivity(type, activity, findings));
        checkAccess(type, activities, findings);
        checkAllowedTemplates(type, findings);
        checkInstanceSettings(type, activities, findings);
        return new ReadinessReport(type.code(), processKey, findings);
    }

    private void checkPublication(String processKey, boolean published, List<ReadinessFinding> findings) {
        boolean draft = sources.bpmnDrafts().findByTenantIdAndProcessDefinitionKey(tenantId, processKey).isPresent();
        if (!published) {
            findings.add(ReadinessFinding.of(
                    draft ? ReadinessCheck.PROCESS_DRAFT_PENDING : ReadinessCheck.PROCESS_MISSING, processKey));
        } else if (draft) {
            findings.add(ReadinessFinding.of(ReadinessCheck.PROCESS_DRAFT_NEWER, processKey));
        }
    }

    private void checkReferences(String processKey, Optional<WorkflowTypeConfig> config, byte[] xml,
            List<ProcessActivity> activities, List<ReadinessFinding> findings) {
        Map<String, ProcessActivity> byId = activities.stream()
                .collect(Collectors.toMap(ProcessActivity::id, Function.identity(), (a, b) -> a, LinkedHashMap::new));
        for (BlockParameterUsage usage : sources.bpmn().extractBlockReferences(xml)) {
            ReferenceStatus status = status(processKey, config, usage);
            if (status != ReferenceStatus.ACTIVE) {
                findings.add(new ReadinessFinding(
                        status == ReferenceStatus.INACTIVE
                                ? ReadinessCheck.REFERENCE_INACTIVE : ReadinessCheck.REFERENCE_MISSING,
                        usage.activityId(), nameOf(byId.get(usage.activityId())), label(usage), usage.valueSource()));
            }
        }
    }

    private ReferenceStatus status(String processKey, Optional<WorkflowTypeConfig> config, BlockParameterUsage usage) {
        if ("workflowStatuses".equals(usage.valueSource())) {
            boolean declared = config.map(c -> c.statusDefinitions().stream()
                    .map(WorkflowStatusDefinition::code).anyMatch(usage.value()::equals)).orElse(false);
            return declared ? ReferenceStatus.ACTIVE : ReferenceStatus.MISSING;
        }
        if ("workflowTypes".equals(usage.valueSource()) && usage.value().equals(processKey)) {
            return ReferenceStatus.ACTIVE;
        }
        return sources.references().status(tenantId, usage.valueSource(), usage.value());
    }

    /** Une instance de connecteur est désignée par son UUID : le bilan montre son nom. */
    private String label(BlockParameterUsage usage) {
        if (!"connectorInstances".equals(usage.valueSource()) && !"eboxSenders".equals(usage.valueSource())) {
            return usage.value();
        }
        return connector(usage.value()).map(ConnectorInstanceData::name).orElse(usage.value());
    }

    private void checkDecisions(byte[] xml, List<ReadinessFinding> findings) {
        sources.bpmn().extractReferencedDecisionKeys(xml).stream().sorted().forEach(key -> {
            if (sources.decisions().findDeploymentInfo(tenantId, key).isEmpty()) {
                boolean draft = sources.dmnDrafts().findByTenantIdAndDecisionKey(tenantId, key).isPresent();
                findings.add(new ReadinessFinding(
                        draft ? ReadinessCheck.DECISION_DRAFT_PENDING : ReadinessCheck.DECISION_MISSING,
                        null, null, key, "dmnTables"));
            }
        });
    }

    private void checkActivity(DossierType type, ProcessActivity activity, List<ReadinessFinding> findings) {
        if (activity.userTask()) {
            checkUserTask(activity, findings);
            if (DOCUMENT_GENERATION_FORM.equals(activity.formKey())) {
                checkAllowedTemplateFields(type, activity, findings);
            }
            return;
        }
        String connectorId = activity.attribute("connectorInstanceId");
        if (connectorId != null) {
            checkConnector(activity, connectorId, findings);
        }
        String notification = activity.attribute("notificationTemplate");
        // Issue #19 : le déploiement ne vérifie pas l'existence d'un gabarit de notification, le bilan la vérifie ici.
        if (notification != null && checkNotificationTemplate(activity, notification, findings)) {
            Optional<Optional<String>> resolved = sources.notificationTemplates()
                    .findBestActive(tenantId, notification,
                            literal(activity.attribute("notificationVariant")), literal(activity.attribute("notificationLocale")))
                    .map(template -> Optional.ofNullable(template.locale()));
            checkLanguage(activity, "notificationTemplates", notification,
                    activity.attribute("notificationVariant"), activity.attribute("notificationLocale"), resolved, findings);
        }
        String document = activity.attribute("documentType");
        // Un template de document absent ou inactif est déjà signalé parmi les références de brique.
        if (document != null
                && sources.references().status(tenantId, "documentTemplates", document) == ReferenceStatus.ACTIVE) {
            checkDocumentTemplate(type, activity, document, findings);
        }
    }

    private void checkUserTask(ProcessActivity task, List<ReadinessFinding> findings) {
        String formKey = task.formKey();
        if (formKey != null && formKey.startsWith(USER_QUESTION)) {
            String schemaKey = formKey.substring(USER_QUESTION.length());
            if (sources.questionSchemas().findByKey(tenantId, schemaKey).isEmpty()) {
                findings.add(new ReadinessFinding(ReadinessCheck.QUESTION_SCHEMA_MISSING, task.id(), nameOf(task),
                        schemaKey, "questionSchemas"));
            }
        }
        boolean unassigned = (task.assignee() == null || task.assignee().isBlank())
                && task.candidateUsers().isEmpty()
                && task.candidateGroups().isEmpty()
                && task.attribute("portalRecipient") == null;
        if (unassigned) {
            findings.add(new ReadinessFinding(ReadinessCheck.STEP_WITHOUT_ASSIGNEE, task.id(), nameOf(task), null, null));
        }
    }

    private void checkConnector(ProcessActivity activity, String connectorId, List<ReadinessFinding> findings) {
        connector(connectorId).ifPresent(instance -> {
            try {
                sources.connectorCatalog().get(instance.connectorType()).validate(instance.config());
            } catch (RuntimeException invalid) {
                // Le message du connecteur peut reprendre une valeur de configuration : il n'est pas renvoyé.
                findings.add(new ReadinessFinding(ReadinessCheck.CONNECTOR_INCOMPLETE, activity.id(), nameOf(activity),
                        instance.name(), "connectorInstances"));
            }
        });
    }

    private Optional<ConnectorInstanceData> connector(String id) {
        try {
            return sources.connectors().findByIdAndTenantId(UUID.fromString(id), tenantId);
        } catch (IllegalArgumentException notAnId) {
            return Optional.empty();
        }
    }

    private boolean checkNotificationTemplate(
            ProcessActivity activity, String key, List<ReadinessFinding> findings) {
        ReferenceStatus status = sources.references().status(tenantId, "notificationTemplates", key);
        if (status == ReferenceStatus.ACTIVE) {
            return true;
        }
        findings.add(new ReadinessFinding(
                status == ReferenceStatus.INACTIVE
                        ? ReadinessCheck.REFERENCE_INACTIVE : ReadinessCheck.REFERENCE_MISSING,
                activity.id(), nameOf(activity), key, "notificationTemplates"));
        return false;
    }

    /**
     * Langue de l'étape et champs cités par la version active que l'exécution choisirait : une seule résolution
     * {@code findBestActive} pour les deux contrôles. Une variante ou une langue tirée d'une variable n'est connue qu'à
     * l'exécution : la version ne l'est pas non plus, rien n'est deviné.
     */
    private void checkDocumentTemplate(DossierType type, ProcessActivity activity, String key,
            List<ReadinessFinding> findings) {
        String variant = activity.attribute("documentVariant");
        String locale = activity.attribute("documentLocale");
        Optional<DocumentTemplate> active = sources.documentTemplates()
                .findBestActive(tenantId, key, literal(variant), literal(locale));
        checkLanguage(activity, "documentTemplates", key, variant, locale,
                active.map(template -> Optional.ofNullable(template.locale())), findings);
        // §192 : un champ cité mais absent du type ferait échouer la génération du PDF ; avertissement seulement.
        if (type.allowUnknownFields()) {
            return;
        }
        boolean fromVariable = (variant != null && literal(variant) == null) || (locale != null && literal(locale) == null);
        active.filter(ignored -> !fromVariable)
                .ifPresent(template -> checkTemplateFields(type, activity, key, template, findings));
    }

    /** §192 — un avertissement par champ cité absent du type, dans l'esprit de {@code LANGUAGE_MISSING}. */
    private void checkTemplateFields(DossierType type, ProcessActivity activity, String key, DocumentTemplate template,
            List<ReadinessFinding> findings) {
        Set<String> declared = type.fieldDefinitions().stream()
                .map(FieldDefinition::name).collect(Collectors.toSet());
        for (String name : sources.templateFieldReferences().dossierFieldsIn(template.htmlContent())) {
            if (!declared.contains(name)) {
                findings.add(new ReadinessFinding(ReadinessCheck.TEMPLATE_UNKNOWN_FIELD, activity.id(), nameOf(activity),
                        key + " (dossierFields." + name + ")", "documentTemplates"));
            }
        }
    }

    /**
     * §192 — un formulaire « document-generation » laisse la personne choisir un modèle parmi ceux que le type
     * autorise ({@code type.documentTemplateKeys()}) : la complétion contrôle le choix ({@code DocumentTypeAllowList})
     * mais pas les champs cités. Toutes les versions actives de ces modèles sont contrôlées — le rapport dédoublonne
     * un même champ cité par plusieurs versions.
     */
    private void checkAllowedTemplateFields(DossierType type, ProcessActivity activity, List<ReadinessFinding> findings) {
        if (type.allowUnknownFields() || type.documentTemplateKeys().isEmpty()) {
            return;
        }
        for (DocumentTemplate template : sources.documentTemplates()
                .findActiveByTemplateKeysIn(tenantId, type.documentTemplateKeys())) {
            checkTemplateFields(type, activity, template.templateKey(), template, findings);
        }
    }

    /**
     * La langue et la variante écrites en dur dans l'étape sont contrôlées contre la version active qui serait choisie à
     * l'exécution. Une valeur tirée d'une variable n'est connue qu'à l'exécution : elle est ignorée.
     */
    private void checkLanguage(ProcessActivity activity, String source, String key, String variant, String locale,
            Optional<Optional<String>> resolved, List<ReadinessFinding> findings) {
        String literalVariant = literal(variant);
        String literalLocale = literal(locale);
        boolean unknownAtDesign = (variant != null && literalVariant == null) || (locale != null && literalLocale == null);
        if (resolved.isEmpty()) {
            if (!unknownAtDesign) {
                findings.add(new ReadinessFinding(
                        ReadinessCheck.TEMPLATE_UNRESOLVABLE, activity.id(), nameOf(activity), key, source));
            }
        } else if (literalLocale != null
                && !resolved.get().map(literalLocale::equalsIgnoreCase).orElse(false)) {
            findings.add(new ReadinessFinding(ReadinessCheck.LANGUAGE_MISSING, activity.id(), nameOf(activity),
                    key + " (" + literalLocale + ")", source));
        }
    }

    private static String literal(String value) {
        return value == null || value.startsWith(VARIABLE) ? null : value;
    }

    private void checkAccess(DossierType type, List<ProcessActivity> activities, List<ReadinessFinding> findings) {
        List<DossierTypeAclEntry> personal = sources.personalAccess().findByType(tenantId, type.code());
        List<DossierTypeGroupAclEntry> byGroup = sources.groupAccess().findByType(tenantId, type.code());
        Set<String> personalEditors = personal.stream()
                .filter(e -> e.permission().implies(DossierPermission.EDIT))
                .map(DossierTypeAclEntry::subjectUserId)
                .collect(Collectors.toSet());
        Set<String> editorGroups = byGroup.stream()
                .filter(e -> e.permission().implies(DossierPermission.EDIT))
                .map(DossierTypeGroupAclEntry::groupCode)
                .collect(Collectors.toSet());
        if (personalEditors.isEmpty() && editorGroups.isEmpty()) {
            findings.add(ReadinessFinding.of(ReadinessCheck.NO_ACCESS, type.code()));
        }

        Map<String, UserGroup> groups = sources.groups().list().stream()
                .collect(Collectors.toMap(UserGroup::code, Function.identity()));
        Map<String, ProcessActivity> handledBy = new LinkedHashMap<>();
        Map<String, ProcessActivity> sortedBy = new LinkedHashMap<>();
        for (ProcessActivity activity : activities) {
            activity.candidateGroups().forEach(code -> handledBy.putIfAbsent(code.strip(), activity));
            String sorting = activity.attribute("groupeTri");
            if (sorting != null) {
                sortedBy.putIfAbsent(sorting, activity);
            }
        }
        Set<String> referenced = new java.util.LinkedHashSet<>(handledBy.keySet());
        referenced.addAll(sortedBy.keySet());
        editorGroups.stream().sorted().forEach(referenced::add);

        for (String code : referenced) {
            ProcessActivity step = handledBy.getOrDefault(code, sortedBy.get(code));
            UserGroup group = groups.get(code);
            if (group == null) {
                findings.add(groupFinding(ReadinessCheck.GROUP_MISSING, step, code));
                continue;
            }
            Set<String> members = sources.groups().membersOf(code);
            if (members.isEmpty()) {
                findings.add(groupFinding(group.idpGroup() == null
                        ? ReadinessCheck.GROUP_EMPTY : ReadinessCheck.GROUP_NO_KNOWN_MEMBER, step, code));
            }
            if (handledBy.containsKey(code) && !editorGroups.contains(code)) {
                long able = members.stream().filter(personalEditors::contains).count();
                if (able == 0) {
                    findings.add(groupFinding(ReadinessCheck.GROUP_WITHOUT_ACCESS, step, code));
                } else if (able < members.size()) {
                    findings.add(groupFinding(ReadinessCheck.GROUP_PARTIAL_ACCESS, step, code));
                }
            }
        }
    }

    private static ReadinessFinding groupFinding(ReadinessCheck check, ProcessActivity step, String code) {
        return new ReadinessFinding(
                check, step == null ? null : step.id(), step == null ? null : nameOf(step), code, "userGroups");
    }

    private void checkAllowedTemplates(DossierType type, List<ReadinessFinding> findings) {
        for (String key : type.documentTemplateKeys()) {
            if (sources.references().status(tenantId, "documentTemplates", key) != ReferenceStatus.ACTIVE) {
                findings.add(new ReadinessFinding(
                        ReadinessCheck.ALLOWED_TEMPLATE_NOT_ACTIVE, null, null, key, "documentTemplates"));
            }
        }
    }

    private void checkInstanceSettings(
            DossierType type, List<ProcessActivity> activities, List<ReadinessFinding> findings) {
        boolean workingDays = activities.stream().anyMatch(a -> WORKING_DAYS.equals(a.attribute("delaiOuvrable"))
                || WORKING_DAYS.equals(a.attribute("rappelOuvrable")));
        if (workingDays && sources.calendar().find(tenantId)
                .map(TenantCalendarRepository.StoredTenantCalendar::calendar)
                .orElseGet(TenantCalendar::defaults)
                .effectiveClosedDays().isEmpty()) {
            findings.add(ReadinessFinding.of(ReadinessCheck.CALENDAR_WITHOUT_HOLIDAYS, null));
        }
        if (type.slaTargetHours() != null && !sources.slaSettings().findByTenantId(tenantId)
                .map(TenantSlaSettings::alertingEnabled).orElse(false)) {
            findings.add(ReadinessFinding.of(ReadinessCheck.SLA_ALERTS_OFF, type.code()));
        }
    }

    private static String nameOf(ProcessActivity activity) {
        if (activity == null) {
            return null;
        }
        return activity.name() == null || activity.name().isBlank() ? activity.id() : activity.name();
    }
}
