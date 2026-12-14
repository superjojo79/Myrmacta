package be.myrmacta.infrastructure.persistence.promotion;

import be.myrmacta.domain.promotion.port.out.UiAppAccessRepository;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
class JpaUiAppAccessRepositoryAdapter implements UiAppAccessRepository {

    private final SpringDataUiAppAccessRepository repository;

    JpaUiAppAccessRepositoryAdapter(SpringDataUiAppAccessRepository repository) {
        this.repository = repository;
    }

    @Override
    @Transactional(readOnly = true)
    public Set<String> groups(String tenantId, String appId) {
        return Set.copyOf(repository.groupsOf(tenantId, appId));
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, Set<String>> all(String tenantId) {
        Map<String, Set<String>> result = new HashMap<>();
        for (Object[] row : repository.allOf(tenantId)) {
            result.computeIfAbsent((String) row[0], k -> new HashSet<>()).add((String) row[1]);
        }
        result.replaceAll((k, v) -> Set.copyOf(v));
        return result;
    }

    @Override
    @Transactional
    public void replace(String tenantId, String appId, Set<String> groupCodes) {
        repository.deleteOf(tenantId, appId);
        repository.saveAll(groupCodes.stream().map(code -> new UiAppAccessJpaEntity(new UiAppAccessId(tenantId, appId, code))).toList());
    }
}
