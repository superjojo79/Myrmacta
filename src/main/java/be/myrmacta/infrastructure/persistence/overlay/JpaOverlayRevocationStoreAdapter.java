package be.myrmacta.infrastructure.persistence.overlay;

import be.myrmacta.domain.overlay.port.out.OverlayRevocationStore;
import be.myrmacta.infrastructure.config.TenantProperties;
import java.time.Instant;
import java.util.Set;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** TODO §163 (D-OVERLAY-ADMIN) — révocations d'overlays de l'administration, en base (JPA, §122). Ajout seulement. */
@Component
class JpaOverlayRevocationStoreAdapter implements OverlayRevocationStore {

    private static final String KEY = "KEY";
    private static final String HASH = "HASH";

    private final SpringDataOverlayRevocationRepository repository;
    private final TenantProperties tenantProperties;

    JpaOverlayRevocationStoreAdapter(SpringDataOverlayRevocationRepository repository, TenantProperties tenantProperties) {
        this.repository = repository;
        this.tenantProperties = tenantProperties;
    }

    @Override
    @Transactional(readOnly = true)
    public Set<String> keys() {
        return Set.copyOf(repository.valuesOf(tenantProperties.id(), KEY));
    }

    @Override
    @Transactional(readOnly = true)
    public Set<String> hashes() {
        return Set.copyOf(repository.valuesOf(tenantProperties.id(), HASH));
    }

    @Override
    @Transactional
    public void addKey(String keyId) {
        add(KEY, keyId);
    }

    @Override
    @Transactional
    public void addHash(String sha256) {
        add(HASH, sha256);
    }

    private void add(String kind, String value) {
        OverlayRevocationId id = new OverlayRevocationId(tenantProperties.id(), kind, value);
        if (!repository.existsById(id)) {
            try {
                repository.saveAndFlush(new OverlayRevocationJpaEntity(id, Instant.now()));
            } catch (org.springframework.dao.DataIntegrityViolationException e) {
                // posée en même temps par un autre appel : la révocation existe, c'est le but
            }
        }
    }
}
