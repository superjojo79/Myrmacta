package be.myrmacta.infrastructure.persistence.promotion;

import be.myrmacta.domain.promotion.port.out.UiCreationKeyStore;
import be.myrmacta.infrastructure.config.WorkflowProperties;
import java.time.Instant;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Component
class JpaUiCreationKeyStoreAdapter implements UiCreationKeyStore {

    private final SpringDataUiCreationKeyRepository repository;
    private final WorkflowProperties properties;
    private final TransactionTemplate transaction;

    JpaUiCreationKeyStoreAdapter(SpringDataUiCreationKeyRepository repository, WorkflowProperties properties,
            PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.properties = properties;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    @Override
    public Reservation reserve(Key key, String dossierTypeCode) {
        UiCreationKeyId id = id(key);
        transaction.executeWithoutResult(status ->
                repository.deleteExpired(key.tenantId(), Instant.now().minus(properties.idempotencyRetention())));
        try {
            transaction.executeWithoutResult(status ->
                    repository.saveAndFlush(new UiCreationKeyJpaEntity(id, dossierTypeCode, Instant.now())));
            return new Reservation(State.RESERVED, null);
        } catch (DataIntegrityViolationException taken) {
            UiCreationKeyJpaEntity existing = repository.findById(id).orElseThrow(() -> taken);
            if (!existing.dossierTypeCode().equals(dossierTypeCode)) {
                return new Reservation(State.MISMATCH, null);
            }
            return existing.dossierId() == null
                    ? new Reservation(State.IN_PROGRESS, null)
                    : new Reservation(State.DONE, existing.dossierId());
        }
    }

    @Override
    public void bind(Key key, UUID dossierId) {
        transaction.executeWithoutResult(status -> repository.findById(id(key)).ifPresent(entity -> entity.bind(dossierId)));
    }

    @Override
    public void release(Key key) {
        transaction.executeWithoutResult(status -> repository.findById(id(key)).ifPresent(repository::delete));
    }

    private static UiCreationKeyId id(Key key) {
        return new UiCreationKeyId(key.tenantId(), key.appId(), key.userId(), key.idempotencyKey());
    }
}
