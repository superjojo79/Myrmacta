package be.myrmacta.infrastructure.persistence.promotion;

import be.myrmacta.domain.promotion.model.UiAppSnapshot;
import be.myrmacta.domain.promotion.port.out.UiAppRepository;
import java.time.Instant;
import java.util.List;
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
    public Optional<UiAppSnapshot> find(String tenantId, String appId) {
        return repository.findById(new UiAppId(tenantId, appId)).filter(e -> e.version > 0).map(this::toDomain);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<String> fingerprint(String tenantId, String appId) {
        return repository.fingerprintOf(tenantId, appId);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean exists(String tenantId, String appId) {
        return repository.existsByIdAndVersionGreaterThan(new UiAppId(tenantId, appId), 0);
    }

    @Override
    @Transactional(readOnly = true)
    public java.util.SortedMap<String, Integer> versions(String tenantId) {
        java.util.SortedMap<String, Integer> result = new java.util.TreeMap<>();
        for (Object[] row : repository.versionsOf(tenantId)) {
            result.put((String) row[0], ((Number) row[1]).intValue());
        }
        return result;
    }

    @Override
    @Transactional(readOnly = true)
    public List<UiAppSnapshot> list(String tenantId) {
        return repository.listByTenant(tenantId).stream().map(this::toDomain).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public Usage usageExcluding(String tenantId, java.util.Collection<String> appIds) {
        if (appIds.isEmpty()) {
            throw new IllegalArgumentException("appIds");
        }
        Object[] row = repository.usageExcluding(tenantId, appIds).getFirst();
        return new Usage(((Number) row[0]).intValue(), ((Number) row[1]).longValue());
    }

    @Override
    @Transactional
    public UiAppSnapshot replace(String tenantId, String appId, Map<String, String> files, String sha256, String actorId, Instant at) {
        // La ligne existe puis est verrouillée : deux remplacements simultanés se suivent, chacun compte une version.
        repository.ensureRow(tenantId, appId);
        UiAppJpaEntity entity = repository.lockById(tenantId, appId).orElseThrow();
        entity.files = mapper.writeValueAsString(files);
        entity.sha256 = sha256;
        entity.version = entity.version + 1;
        entity.updatedBy = actorId;
        entity.updatedAt = at;
        return toDomain(repository.saveAndFlush(entity));
    }

    private UiAppSnapshot toDomain(UiAppJpaEntity entity) {
        return new UiAppSnapshot(entity.id.appId, mapper.readValue(entity.files, FILES), entity.sha256, entity.version);
    }
}
