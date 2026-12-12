package be.myrmacta.domain.promotion.port.out;

import be.myrmacta.domain.promotion.model.UiAppSnapshot;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;

/** Stockage de l'interface applicative d'un tenant : une seule interface en place, remplacée en bloc. */
public interface UiAppRepository {

    Optional<UiAppSnapshot> find(String tenantId);

    /** Remplace l'interface en place (création si absente) et rend la nouvelle version (1 à la création, puis +1). */
    UiAppSnapshot replace(String tenantId, Map<String, String> files, String sha256, String actorId, Instant at);
}
