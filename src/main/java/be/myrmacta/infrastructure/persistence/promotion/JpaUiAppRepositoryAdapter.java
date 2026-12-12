package be.myrmacta.infrastructure.persistence.promotion;

import be.myrmacta.domain.promotion.model.UiAppSnapshot;
import be.myrmacta.domain.promotion.port.out.UiAppRepository;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/** Les fichiers sont stockés en JSON ; une relecture qui échoue est une erreur franche (jamais une interface à moitié lue). */
@Component
class JpaUiAppRepositoryAdapter implements UiAppRepository {

    private static final TypeReference<Map<String, String>> FILES = new TypeReference<>() {};

    private final SpringDataUiAppRepository repository;
    private final ObjectMapper mapper;

    JpaUiAppRepositoryAdapter(SpringDataUiAppRepository repository, ObjectMapper mapper) {
        this.repository = repository;
        this.mapper = mapper;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<UiAppSnapshot> find(String tenantId) {
        return repository.findById(tenantId).map(this::toDomain);
    }

    @Override
    @Transactional
    public UiAppSnapshot replace(String tenantId, Map<String, String> files, String sha256, String actorId, Instant at) {
        UiAppJpaEntity entity = repository.findById(tenantId).orElseGet(() -> {
            UiAppJpaEntity created = new UiAppJpaEntity();
            created.tenantId = tenantId;
            created.version = 0;
            return created;
        });
        entity.files = mapper.writeValueAsString(files);
        entity.sha256 = sha256;
        entity.version = entity.version + 1;
        entity.updatedBy = actorId;
        entity.updatedAt = at;
        return toDomain(repository.saveAndFlush(entity));
    }

    private UiAppSnapshot toDomain(UiAppJpaEntity entity) {
        return new UiAppSnapshot(mapper.readValue(entity.files, FILES), entity.sha256, entity.version);
    }
}
