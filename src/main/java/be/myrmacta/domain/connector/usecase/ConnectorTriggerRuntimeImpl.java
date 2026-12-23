package be.myrmacta.domain.connector.usecase;

import be.myrmacta.domain.connector.model.ConnectorDefinition;
import be.myrmacta.domain.connector.model.ConnectorInstanceData;
import be.myrmacta.domain.connector.model.ConnectorValidationException;
import be.myrmacta.domain.connector.model.PollingTriggerConnector;
import be.myrmacta.domain.connector.model.TriggerConnector;
import be.myrmacta.domain.connector.model.TriggerDossierLabel;
import be.myrmacta.domain.connector.model.UnerasedAttachmentException;
import be.myrmacta.domain.connector.model.WorkflowTriggerEvent;
import be.myrmacta.domain.connector.port.in.AttachInboundFilesUseCase;
import be.myrmacta.domain.connector.port.in.ConnectorTriggerRuntime;
import be.myrmacta.domain.connector.port.out.ConnectorCatalog;
import be.myrmacta.domain.dossier.model.AccessContext;
import be.myrmacta.domain.dossier.model.Dossier;
import be.myrmacta.domain.dossier.port.in.CreateDossierUseCase;
import be.myrmacta.domain.dossier.port.in.GetDossierUseCase;
import be.myrmacta.domain.mailroom.model.MailIndexEntry;
import be.myrmacta.domain.mailroom.port.out.MailMessageIndex;
import be.myrmacta.domain.reporting.UnitOfWork;
import be.myrmacta.domain.workflow.model.TriggerOutboxPayload;
import be.myrmacta.domain.workflow.port.out.OutboxRepository;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

public final class ConnectorTriggerRuntimeImpl implements ConnectorTriggerRuntime {

    private final ConnectorCatalog catalog;
    private final CreateDossierUseCase createDossier;
    private final GetDossierUseCase getDossier;
    private final OutboxRepository outboxRepository;
    private final AttachInboundFilesUseCase attachInboundFiles;
    private final MailMessageIndex mailIndex;
    private final Clock clock;
    private final UnitOfWork unitOfWork;

    /** Sans rattachement de pièces jointes : un événement qui en porte est refusé (jamais ignoré en silence). */
    public ConnectorTriggerRuntimeImpl(
            ConnectorCatalog catalog,
            CreateDossierUseCase createDossier,
            GetDossierUseCase getDossier,
            OutboxRepository outboxRepository) {
        this(catalog, createDossier, getDossier, outboxRepository, null, null, Clock.systemUTC());
    }

    public ConnectorTriggerRuntimeImpl(
            ConnectorCatalog catalog,
            CreateDossierUseCase createDossier,
            GetDossierUseCase getDossier,
            OutboxRepository outboxRepository,
            AttachInboundFilesUseCase attachInboundFiles) {
        this(catalog, createDossier, getDossier, outboxRepository, attachInboundFiles, null, Clock.systemUTC());
    }

    /** TODO §113 (D-MAILROOM-INDEX) — avec l'index des fils : un e-mail qui crée un courrier y est inscrit. */
    public ConnectorTriggerRuntimeImpl(
            ConnectorCatalog catalog,
            CreateDossierUseCase createDossier,
            GetDossierUseCase getDossier,
            OutboxRepository outboxRepository,
            AttachInboundFilesUseCase attachInboundFiles,
            MailMessageIndex mailIndex,
            Clock clock) {
        this(catalog, createDossier, getDossier, outboxRepository, attachInboundFiles, mailIndex, clock, Runnable::run);
    }

    /** TODO §186 (D-TRIGGER-TX) — chaque événement est traité dans une unité de travail : tout est écrit, ou rien. */
    public ConnectorTriggerRuntimeImpl(
            ConnectorCatalog catalog,
            CreateDossierUseCase createDossier,
            GetDossierUseCase getDossier,
            OutboxRepository outboxRepository,
            AttachInboundFilesUseCase attachInboundFiles,
            MailMessageIndex mailIndex,
            Clock clock,
            UnitOfWork unitOfWork) {
        this.catalog = catalog;
        this.createDossier = createDossier;
        this.getDossier = getDossier;
        this.outboxRepository = outboxRepository;
        this.attachInboundFiles = attachInboundFiles;
        this.mailIndex = mailIndex;
        this.clock = clock;
        this.unitOfWork = Objects.requireNonNull(unitOfWork, "unitOfWork");
    }

    @Override
    public void onIncomingEvent(ConnectorInstanceData instance, Object rawPayload) {
        Objects.requireNonNull(instance, "instance");
        ConnectorDefinition definition = catalog.get(instance.connectorType());
        if (!(definition instanceof TriggerConnector trigger)) {
            throw new ConnectorValidationException(
                    "Connector type does not support TRIGGER: " + instance.connectorType());
        }

        if (trigger instanceof PollingTriggerConnector polling) {
            // Source interrogée : chaque événement est enregistré AVANT que le message ne soit rangé ou acquitté (revue D3c/D3d, H2).
            polling.poll(instance, new PollingTriggerConnector.EventDelivery() {
                @Override
                public void deliver(WorkflowTriggerEvent event) {
                    handle(instance, event);
                }

                // Issue #277 : le connecteur peut annuler la remise d'un événement dont les pièces ont été écartées
                @Override
                public Outcome deliverAndReport(WorkflowTriggerEvent event) {
                    Delivery delivery = handle(instance, event);
                    return new Outcome(delivery.rejectedAttachments(), delivery.dossierId(), delivery.storedRefs(),
                            delivery.orphanedRefs());
                }
            });
            return;
        }
        for (WorkflowTriggerEvent event : trigger.onEvent(instance, rawPayload)) {
            handle(instance, event);
        }
    }

    @Override
    public Delivery deliver(ConnectorInstanceData instance, WorkflowTriggerEvent event) {
        Objects.requireNonNull(instance, "instance");
        Objects.requireNonNull(event, "event");
        if (!(catalog.get(instance.connectorType()) instanceof TriggerConnector)) {
            throw new ConnectorValidationException("Connector type does not support TRIGGER: " + instance.connectorType());
        }
        return handle(instance, event);
    }

    private Delivery handle(ConnectorInstanceData instance, WorkflowTriggerEvent event) {
        AtomicReference<Delivery> delivery = new AtomicReference<>();
        unitOfWork.run(() -> delivery.set(record(instance, event)));
        return delivery.get();
    }

    private Delivery record(ConnectorInstanceData instance, WorkflowTriggerEvent event) {
        if (!event.attachments().isEmpty() && attachInboundFiles == null) {
            throw new ConnectorValidationException("attachments are not supported by this trigger runtime");
        }
        UUID dossierId = resolveOrCreateDossier(instance, event);
        recordInboundMail(instance, event, dossierId);
        Map<String, Object> variables = event.variables();
        int rejected = 0;
        List<String> storedRefs = new ArrayList<>();
        List<String> orphanedRefs = new ArrayList<>();
        if (!event.attachments().isEmpty()) {
            try {
                AttachInboundFilesUseCase.Report report =
                        attachInboundFiles.attach(dossierId, "connector:" + instance.id(), event.attachments());
                rejected = report.rejections().size();
                storedRefs.addAll(report.storedRefs());
            } catch (RuntimeException storageFailure) {
                if (storageFailure instanceof UnerasedAttachmentException unerased) {
                    orphanedRefs.add(unerased.storageRef());
                }
                // Panne de stockage : on garde la demande et son processus, les pièces sont signalées perdues. Une panne de la base,
                // elle, annule toute l'unité de travail.
                rejected = event.attachments().size();
            }
            if (rejected > 0) {
                // Visible du processus : des pièces jointes ont été écartées (type, taille, contenu, antivirus, stockage).
                variables = new HashMap<>(variables);
                variables.put("inboundAttachmentsRejected", rejected);
            }
        }
        outboxRepository.savePending(new TriggerOutboxPayload(
                dossierId,
                instance.id(),
                event.processKey(),
                variables,
                "connector:" + instance.id()));
        return new Delivery(dossierId, rejected, storedRefs, orphanedRefs);
    }

    /** Un identifiant illisible ou trop long n'est pas inscrit : il ne rattachera rien, sans empêcher le courrier. */
    private void recordInboundMail(ConnectorInstanceData instance, WorkflowTriggerEvent event, UUID dossierId) {
        if (mailIndex == null || event.mail() == null) {
            return;
        }
        WorkflowTriggerEvent.InboundMailIdentity mail = event.mail();
        record(instance, MailIndexEntry.Kind.MESSAGE_ID, mail.messageId(), dossierId, mail.sender());
        record(instance, MailIndexEntry.Kind.CONVERSATION, mail.conversationId(), dossierId, mail.sender());
    }

    private void record(ConnectorInstanceData instance, MailIndexEntry.Kind kind, String key, UUID dossierId, String sender) {
        if (key == null || key.isBlank() || key.length() > MailIndexEntry.MAX_KEY_CHARS) {
            return;
        }
        mailIndex.record(new MailIndexEntry(instance.tenantId(), kind, key.strip(), MailIndexEntry.Direction.IN, dossierId, sender,
                clock.instant()));
    }

    private UUID resolveOrCreateDossier(ConnectorInstanceData instance, WorkflowTriggerEvent event) {
        AccessContext.System system = AccessContext.system("connector-trigger");
        if (event.existingDossierReference() != null && !event.existingDossierReference().isBlank()) {
            try {
                return getDossier
                        .getByReference(instance.tenantId(), event.existingDossierReference(), system)
                        .id();
            } catch (be.myrmacta.domain.dossier.model.DossierNotFoundException unknown) {
                if (!event.createWhenReferenceUnknown()) {
                    throw unknown;
                }
                // Référence inconnue (faute de frappe) : le message devient un nouveau dossier plutôt que d'être perdu.
            }
        }
        String typeCode = event.dossierTypeCode();
        if (typeCode == null || typeCode.isBlank()) {
            throw new ConnectorValidationException(
                    "dossierTypeCode is required when existingDossierReference is absent");
        }
        Map<String, Object> fields = event.dossierFields() == null ? Map.of() : event.dossierFields();
        // TODO §129 (D-TRIGGER-LABEL) — libellé lisible (objet / subject / …) ; createdBy reste trigger:<uuid>.
        String label = TriggerDossierLabel.resolve(typeCode, fields, clock);
        Dossier created = createDossier.create(
                new CreateDossierUseCase.CreateDossierCommand(
                        instance.tenantId(),
                        typeCode,
                        label,
                        fields,
                        "trigger:" + instance.id()),
                system);
        return created.id();
    }
}
