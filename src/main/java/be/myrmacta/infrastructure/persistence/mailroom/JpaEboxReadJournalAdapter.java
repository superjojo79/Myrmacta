package be.myrmacta.infrastructure.persistence.mailroom;

import be.myrmacta.domain.mailroom.model.EboxDossierBinding;
import be.myrmacta.domain.mailroom.model.EboxMessageFailure;
import be.myrmacta.domain.mailroom.model.EboxTakenMessage;
import be.myrmacta.domain.mailroom.port.out.EboxReadJournal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** TODO §150 (D-EBOX-JOURNAL, D-EBOX-WINDOW) et §122 — journal de lecture de l'eBox Enterprise, en JPA. */
@Component
class JpaEboxReadJournalAdapter implements EboxReadJournal {

    /** Taille d'un lot de la clause {@code in} : une page eBox compte au plus 100 messages. */
    private static final int BATCH = 200;

    /** Plafond d'une liste d'échecs rendue à l'administration. */
    private static final int MAX_FAILURES = 50;

    /** TODO §175 (D-EBOX-FAILURE) — lignes d'échec gardées par instance, et âge au-delà duquel une ligne est effacée. */
    static final int MAX_STORED_FAILURES = 500;
    static final Duration FAILURE_RETENTION = Duration.ofDays(90);

    /** Motifs affichés tels quels ; tout autre texte devient {@code FAILURE}. */
    private static final Set<String> REASONS = Set.of("HTTP_403", "ConnectorValidationException",
            "DossierFieldValidationException", "InactiveDossierTypeException", "DossierNotFoundException",
            "IllegalArgumentException", "IllegalStateException", "DataIntegrityViolationException", "UnexpectedRollbackException");

    private final SpringDataEboxMessageJournalRepository journal;
    private final SpringDataEboxReadCursorRepository cursors;
    private final SpringDataEboxDossierBindingRepository bindings;
    private final SpringDataEboxMessageFailureRepository failures;

    JpaEboxReadJournalAdapter(SpringDataEboxMessageJournalRepository journal, SpringDataEboxReadCursorRepository cursors,
            SpringDataEboxDossierBindingRepository bindings, SpringDataEboxMessageFailureRepository failures) {
        this.journal = journal;
        this.cursors = cursors;
        this.bindings = bindings;
        this.failures = failures;
    }

    @Override
    @Transactional(readOnly = true)
    public Set<String> alreadyTaken(String tenantId, String enterpriseNumber, String registryId, Collection<String> messageIds) {
        Set<String> taken = new HashSet<>();
        List<String> ids = List.copyOf(new HashSet<>(messageIds));
        for (int from = 0; from < ids.size(); from += BATCH) {
            taken.addAll(journal.findTaken(tenantId, enterpriseNumber, registryId, ids.subList(from, Math.min(ids.size(), from + BATCH))));
        }
        return taken;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<EboxTakenMessage> taken(String tenantId, String enterpriseNumber, String registryId, String messageId) {
        return journal.findByTenantIdAndEnterpriseNumberAndRegistryIdAndMessageId(tenantId, enterpriseNumber, registryId, messageId)
                .map(EboxMessageJournalJpaEntity::toDomain);
    }

    @Override
    @Transactional
    public boolean recordTaken(EboxTakenMessage message) {
        boolean inserted = message.dossierId() == null
                ? journal.insertIfAbsent(UUID.randomUUID(), message.tenantId(), message.enterpriseNumber(), message.registryId(),
                        message.messageId(), message.partition(), message.connectorInstanceId(), message.takenAt()) > 0
                : journal.insertIfAbsentWithDossier(UUID.randomUUID(), message.tenantId(), message.enterpriseNumber(),
                        message.registryId(), message.messageId(), message.partition(), message.connectorInstanceId(),
                        message.takenAt(), message.dossierId()) > 0;
        if (inserted && message.dossierId() != null) {
            bind(message.dossierId(), new EboxDossierBinding(message.tenantId(), message.dossierId(), message.enterpriseNumber(), message.registryId(),
                    message.messageId()));
        }
        return inserted;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<LocalDate> readUntil(UUID connectorInstanceId, String registryId, String partition) {
        return cursors.find(connectorInstanceId, registryId, partition).map(EboxReadCursorJpaEntity::readUntil);
    }

    @Override
    @Transactional
    public void advance(UUID connectorInstanceId, String registryId, String partition, LocalDate readUntil) {
        cursors.upsert(UUID.randomUUID(), connectorInstanceId, registryId, partition, readUntil);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<EboxDossierBinding> bindingOf(String tenantId, UUID dossierId) {
        if (dossierId == null) {
            return Optional.empty();
        }
        return bindings.findByTenantIdAndDossierId(tenantId, dossierId).map(EboxDossierBindingJpaEntity::toDomain);
    }

    @Override
    @Transactional
    public void copyBinding(String tenantId, UUID sourceDossierId, UUID targetDossierId) {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(sourceDossierId, "sourceDossierId");
        Objects.requireNonNull(targetDossierId, "targetDossierId");
        Optional<EboxDossierBinding> source = bindingOf(tenantId, sourceDossierId);
        if (source.isEmpty() || sourceDossierId.equals(targetDossierId)) {
            return;
        }
        Optional<EboxDossierBinding> target = bindingOf(tenantId, targetDossierId);
        if (target.isPresent()) {
            if (!sameMessage(source.get(), target.get())) {
                throw new IllegalStateException("ebox dossier is already bound to another message");
            }
            return;
        }
        bind(targetDossierId, source.get());
    }

    /** Lie le dossier au message ; un dossier déjà lié à un autre message fait échouer (la transaction est annulée). */
    private void bind(UUID targetDossierId, EboxDossierBinding binding) {
        String tenantId = binding.tenantId();
        bindings.insertIfAbsent(targetDossierId, tenantId, binding.enterpriseNumber(), binding.registryId(), binding.messageId());
        Optional<EboxDossierBinding> written = bindingOf(tenantId, targetDossierId);
        if (written.isEmpty() || !sameMessage(binding, written.get())) {
            throw new IllegalStateException("ebox dossier is already bound to another message");
        }
    }

    @Override
    @Transactional
    public void recordFailure(String tenantId, UUID connectorInstanceId, String enterpriseNumber, String registryId, String messageId,
            String reason, Instant at) {
        failures.upsert(UUID.randomUUID(), tenantId, connectorInstanceId, enterpriseNumber, registryId, messageId, at, reason(reason));
        failures.prune(tenantId, connectorInstanceId, at.minus(FAILURE_RETENTION), MAX_STORED_FAILURES);
    }

    @Override
    @Transactional
    public void clearFailure(String tenantId, UUID connectorInstanceId, String registryId, String messageId) {
        failures.deleteOne(tenantId, connectorInstanceId, registryId, messageId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<EboxMessageFailure> failures(String tenantId, UUID connectorInstanceId, int limit) {
        int capped = Math.min(Math.max(limit, 1), MAX_FAILURES);
        return failures
                .findByTenantIdAndConnectorInstanceIdOrderByFailureCountDescLastFailureAtDesc(tenantId, connectorInstanceId,
                        PageRequest.of(0, capped))
                .stream()
                .map(EboxMessageFailureJpaEntity::toDomain)
                .toList();
    }

    private static boolean sameMessage(EboxDossierBinding left, EboxDossierBinding right) {
        return left.enterpriseNumber().equals(right.enterpriseNumber()) && left.registryId().equals(right.registryId())
                && left.messageId().equals(right.messageId());
    }

    /** Une liste fermée de codes, jamais un texte libre : l'administration l'affiche tel quel. */
    static String reason(String raw) {
        return raw != null && REASONS.contains(raw) ? raw : "FAILURE";
    }
}
