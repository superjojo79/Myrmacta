package be.myrmacta.domain.promotion.port.out;

import be.myrmacta.domain.promotion.model.UiAppSnapshot;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Stockage des interfaces applicatives d'un tenant : une par identifiant, chacune remplacée en bloc et versionnée. */
public interface UiAppRepository {

    Optional<UiAppSnapshot> find(String tenantId, String appId);

    /** Les interfaces en place, triées par identifiant. */
    List<UiAppSnapshot> list(String tenantId);

    /** Ce que les autres interfaces occupent : leur nombre et leurs fichiers cumulés (unités de texte), {@code appId} exclu. */
    Usage usageExcluding(String tenantId, String appId);

    /** Remplace l'interface {@code appId} (création si absente) et rend la nouvelle version (1 à la création, puis +1). */
    UiAppSnapshot replace(String tenantId, String appId, Map<String, String> files, String sha256, String actorId, Instant at);

    record Usage(int apps, long chars) {}
}
