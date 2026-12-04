package be.myrmacta.infrastructure.palette;

import be.myrmacta.domain.connector.model.ConnectorInstanceData;
import be.myrmacta.domain.connector.port.out.ConnectorCatalog;
import be.myrmacta.domain.connector.port.out.ConnectorInstanceRepository;
import be.myrmacta.domain.document.model.DocumentTemplate;
import be.myrmacta.domain.document.model.TemplateStatus;
import be.myrmacta.domain.document.port.out.DocumentTemplateRepository;
import be.myrmacta.domain.dossier.port.out.DossierTypeRepository;
import be.myrmacta.domain.notification.port.out.NotificationWebhookRepository;
import be.myrmacta.domain.notification.template.model.NotificationTemplate;
import be.myrmacta.domain.notification.template.port.out.NotificationTemplateRepository;
import be.myrmacta.domain.shared.PageQuery;
import be.myrmacta.domain.shared.PageResult;
import be.myrmacta.domain.workflow.palette.port.out.BlockReference;
import be.myrmacta.domain.workflow.palette.port.out.BlockReferenceLookupPort;
import be.myrmacta.domain.workflow.palette.port.out.ReferenceStatus;
import be.myrmacta.domain.workflow.model.DecisionTableDeploymentInfo;
import be.myrmacta.domain.workflow.port.out.DmnDeploymentPort;
import be.myrmacta.domain.workflow.port.out.WorkflowTypeConfigRepository;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * TODO §73 — lecture minimale des ressources du tenant référencées par les briques : uniquement {@code value} et
 * {@code label} (jamais configuration, secret ni contenu). Réutilise les dépôts existants.
 */
@Component
class BlockReferenceLookupAdapter implements BlockReferenceLookupPort {

    /**
     * TODO §155 (revue H1, D-EBOX-SEND-BLOCK) — comptes expéditeurs eBox : source propre à la brique « Envoyer en eBox ». Un tel
     * type n'est jamais une cible de « Appeler un connecteur » : la brique générique enverrait sans clé stable, sans variables
     * réservées ni preuve versée au dossier.
     */
    static final String EBOX_SENDERS = "eboxSenders";
    static final String EBOX_SENDER_TYPE = "ebox-outbound";
    private static final java.util.Set<String> BLOCK_ONLY_TYPES = java.util.Set.of(EBOX_SENDER_TYPE);

    private final DocumentTemplateRepository templates;
    private final NotificationTemplateRepository notificationTemplates;
    private final ConnectorInstanceRepository connectors;
    private final ConnectorCatalog connectorCatalog;
    private final NotificationWebhookRepository webhooks;
    private final DossierTypeRepository dossierTypes;
    private final WorkflowTypeConfigRepository workflowTypes;
    private final DmnDeploymentPort dmnDeployments;
    private final be.myrmacta.domain.connector.port.out.ConnectorContractRepository contracts;

    BlockReferenceLookupAdapter(
            DocumentTemplateRepository templates,
            NotificationTemplateRepository notificationTemplates,
            ConnectorInstanceRepository connectors,
            ConnectorCatalog connectorCatalog,
            NotificationWebhookRepository webhooks,
            DossierTypeRepository dossierTypes,
            WorkflowTypeConfigRepository workflowTypes,
            DmnDeploymentPort dmnDeployments,
            be.myrmacta.domain.connector.port.out.ConnectorContractRepository contracts) {
        this.templates = templates;
        this.notificationTemplates = notificationTemplates;
        this.connectors = connectors;
        this.connectorCatalog = connectorCatalog;
        this.webhooks = webhooks;
        this.dossierTypes = dossierTypes;
        this.workflowTypes = workflowTypes;
        this.dmnDeployments = dmnDeployments;
        this.contracts = contracts;
    }

    @Override
    @Transactional(readOnly = true)
    public List<BlockReference> list(String tenantId, String source) {
        return switch (source) {
            case "documentTemplates" -> activeTemplates(tenantId);
            case "notificationTemplates" -> activeNotificationTemplates(tenantId);
            case "connectorInstances" -> connectors.listByTenantId(tenantId).stream()
                    .filter(this::isUsableService)
                    .filter(c -> !BLOCK_ONLY_TYPES.contains(c.connectorType()))
                    .map(c -> new BlockReference(c.id().toString(), c.name()))
                    .toList();
            case EBOX_SENDERS -> connectors.listByTenantId(tenantId).stream()
                    .filter(c -> c.enabled() && EBOX_SENDER_TYPE.equals(c.connectorType()))
                    .map(c -> new BlockReference(c.id().toString(), c.name()))
                    .toList();
            case "notificationWebhooks" -> webhooks.listByTenantId(tenantId).stream()
                    .filter(w -> w.enabled() && w.deletedAt() == null)
                    .map(w -> new BlockReference(w.id().toString(), w.name()))
                    .toList();
            case "dmnTables" -> dmnDeployments.findAllLatestDeployments(tenantId).stream()
                    .sorted(Comparator.comparing(DecisionTableDeploymentInfo::decisionKey))
                    .map(d -> new BlockReference(d.decisionKey(), d.decisionKey() + " (v" + d.version() + ")"))
                    .toList();
            default -> throw new IllegalArgumentException("Unsupported source: " + source);
        };
    }

    @Override
    @Transactional(readOnly = true)
    public ReferenceStatus status(String tenantId, String source, String value) {
        if (value == null || value.isBlank()) {
            return ReferenceStatus.MISSING;
        }
        return switch (source) {
            case "documentTemplates" -> templateStatus(templates.listByTenantId(tenantId, value));
            case "notificationTemplates" -> notificationTemplateStatus(tenantId, value);
            case "connectorInstances" -> uuid(value)
                    .flatMap(id -> connectors.findByIdAndTenantId(id, tenantId))
                    .filter(this::isServiceType)
                    .filter(c -> !BLOCK_ONLY_TYPES.contains(c.connectorType()))
                    .map(c -> c.enabled() ? ReferenceStatus.ACTIVE : ReferenceStatus.INACTIVE)
                    .orElse(ReferenceStatus.MISSING);
            case "connectorOperations" -> operationStatus(tenantId, value);
            case EBOX_SENDERS -> uuid(value)
                    .flatMap(id -> connectors.findByIdAndTenantId(id, tenantId))
                    .filter(c -> EBOX_SENDER_TYPE.equals(c.connectorType()))
                    .map(c -> c.enabled() ? ReferenceStatus.ACTIVE : ReferenceStatus.INACTIVE)
                    .orElse(ReferenceStatus.MISSING);
            case "notificationWebhooks" -> uuid(value)
                    .flatMap(id -> webhooks.findByIdAndTenantId(id, tenantId))
                    .filter(w -> w.deletedAt() == null)
                    .map(w -> w.enabled() ? ReferenceStatus.ACTIVE : ReferenceStatus.INACTIVE)
                    .orElse(ReferenceStatus.MISSING);
            case "dossierTypes" -> dossierTypes.findByCode(tenantId, value)
                    .map(t -> t.active() ? ReferenceStatus.ACTIVE : ReferenceStatus.INACTIVE)
                    .orElse(ReferenceStatus.MISSING);
            case "workflowTypes" -> present(workflowTypes.findByWorkflowKey(tenantId, value).isPresent());
            case "dmnTables" -> present(dmnDeployments.findDeploymentInfo(tenantId, value).isPresent());
            default -> throw new IllegalArgumentException("Unsupported source: " + source);
        };
    }

    /** Une version active suffit ; un modèle qui n'a que des versions archivées est retiré (absent), pas « inactif ». */
    private static ReferenceStatus templateStatus(List<DocumentTemplate> versions) {
        if (versions.stream().anyMatch(t -> t.status() == TemplateStatus.ACTIVE)) {
            return ReferenceStatus.ACTIVE;
        }
        return versions.stream().anyMatch(t -> t.status() == TemplateStatus.DRAFT)
                ? ReferenceStatus.INACTIVE
                : ReferenceStatus.MISSING;
    }

    /** Issue #19 — une clé de gabarit de notification est active si une de ses combinaisons (variante, langue) l'est. */
    private ReferenceStatus notificationTemplateStatus(String tenantId, String key) {
        List<NotificationTemplate> versions = allNotificationTemplates(tenantId, key);
        if (versions.stream().anyMatch(t -> t.status() == TemplateStatus.ACTIVE)) {
            return ReferenceStatus.ACTIVE;
        }
        return versions.stream().anyMatch(t -> t.status() == TemplateStatus.DRAFT)
                ? ReferenceStatus.INACTIVE
                : ReferenceStatus.MISSING;
    }

    private List<BlockReference> activeNotificationTemplates(String tenantId) {
        Map<String, BlockReference> byKey = new LinkedHashMap<>();
        for (NotificationTemplate t : allNotificationTemplates(tenantId, null)) {
            if (t.status() == TemplateStatus.ACTIVE) {
                byKey.putIfAbsent(t.templateKey(), new BlockReference(t.templateKey(),
                        t.label() == null || t.label().isBlank() ? t.templateKey() : t.label()));
            }
        }
        return List.copyOf(byKey.values());
    }

    private List<NotificationTemplate> allNotificationTemplates(String tenantId, String key) {
        List<NotificationTemplate> all = new java.util.ArrayList<>();
        PageResult<NotificationTemplate> page;
        int index = 0;
        do {
            page = notificationTemplates.pageByTenantId(tenantId, key, PageQuery.of(index++, PageQuery.MAX_SIZE));
            all.addAll(page.content());
        } while (index < page.totalPages());
        return all;
    }

    private static ReferenceStatus present(boolean present) {
        return present ? ReferenceStatus.ACTIVE : ReferenceStatus.MISSING;
    }

    private List<BlockReference> activeTemplates(String tenantId) {
        Map<String, BlockReference> byKey = new LinkedHashMap<>();
        for (DocumentTemplate t : templates.listByTenantId(tenantId, null)) {
            if (t.status() == TemplateStatus.ACTIVE) {
                byKey.putIfAbsent(t.templateKey(), new BlockReference(t.templateKey(),
                        t.label() == null || t.label().isBlank() ? t.templateKey() : t.label()));
            }
        }
        return List.copyOf(byKey.values());
    }

    private boolean isUsableService(ConnectorInstanceData instance) {
        return instance.enabled() && isServiceType(instance);
    }

    private boolean isServiceType(ConnectorInstanceData instance) {
        try {
            return connectorCatalog.get(instance.connectorType()).getCapability().includesService();
        } catch (RuntimeException unknownType) {
            return false;
        }
    }

    private static java.util.Optional<UUID> uuid(String value) {
        try {
            return java.util.Optional.of(UUID.fromString(value));
        } catch (IllegalArgumentException ex) {
            return java.util.Optional.empty();
        }
    }

    /** TODO §158 : {@code <instance>/<opération>} ; l'opération doit exister au contrat actif de l'instance. */
    private ReferenceStatus operationStatus(String tenantId, String value) {
        int slash = value.indexOf('/');
        if (slash < 0) {
            return ReferenceStatus.MISSING;
        }
        return uuid(value.substring(0, slash))
                .flatMap(id -> contracts.findActive(tenantId, id))
                .filter(contract -> contract.operation(value.substring(slash + 1)).isPresent())
                .map(contract -> ReferenceStatus.ACTIVE)
                .orElse(ReferenceStatus.MISSING);
    }
}
