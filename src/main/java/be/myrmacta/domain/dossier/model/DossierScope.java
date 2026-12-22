package be.myrmacta.domain.dossier.model;

import java.util.Set;
import java.util.UUID;

/**
 * Restriction d'une liste ou d'un chiffre (§177) : « l'un de ces statuts » et « mes dossiers ». Elle ne fait que restreindre : les droits
 * par type de dossier restent ceux de la recherche.
 *
 * @param anyStatus statuts admis, du dossier ({@link DossierStatus}) ou du dernier processus ; vide : tous
 * @param mine {@code null} : tous les dossiers ; sinon ceux créés par l'utilisateur ou dont une tâche lui est assignée
 */
public record DossierScope(Set<String> anyStatus, Mine mine) {

    public static final int MAX_STATUSES = 20;

    public static final DossierScope NONE = new DossierScope(Set.of(), null);

    public record Mine(String userId, Set<UUID> assignedDossierIds) {
        public Mine {
            if (userId == null || userId.isBlank()) {
                throw new IllegalArgumentException("userId");
            }
            assignedDossierIds = Set.copyOf(assignedDossierIds);
        }
    }

    public DossierScope {
        anyStatus = anyStatus == null ? Set.of() : Set.copyOf(anyStatus);
        if (anyStatus.size() > MAX_STATUSES) {
            throw new IllegalArgumentException("at most " + MAX_STATUSES + " statuses");
        }
    }
}
