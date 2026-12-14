package be.myrmacta.domain.promotion.port.out;

import be.myrmacta.domain.promotion.model.UiAppSnapshot;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Stockage des interfaces applicatives d'un tenant : une par identifiant, chacune remplacée en bloc et versionnée. */
public interface UiAppRepository {

    Optional<UiAppSnapshot> find(String tenantId, String appId);

    boolean exists(String tenantId, String appId);

    /** L'empreinte de l'interface en place (sans lire ses fichiers) : vide si elle n'existe pas. */
    Optional<String> fingerprint(String tenantId, String appId);

    /** Les interfaces en place, triées par identifiant. */
    List<UiAppSnapshot> list(String tenantId);

    /** Version de chaque interface en place (sans lire ses fichiers), triée par identifiant. */
    java.util.SortedMap<String, Integer> versions(String tenantId);

    /** Ce que les interfaces en place occupent hors {@code appIds} : leur nombre et leur taille cumulée (octets du document stocké). */
    Usage usageExcluding(String tenantId, Collection<String> appIds);

    /** Remplace l'interface {@code appId} (création si absente) et rend la nouvelle version (1 à la création, puis +1). */
    UiAppSnapshot replace(String tenantId, String appId, Map<String, String> files, String sha256, String actorId, Instant at);

    record Usage(int apps, long bytes) {}
}
