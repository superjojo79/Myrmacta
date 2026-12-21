package be.myrmacta.domain.overlay.model;

import java.util.HashSet;
import java.util.Set;

/**
 * TODO §163 (D-OVERLAY-HOST-API) — noms déjà pris par les dépôts d'un appel. Un nom est refusé s'il retombe sur un nom
 * existant (à la casse et à la normalisation Unicode près, {@link OverlayNames#collisionKey}), s'il passe <b>sous</b> un
 * fichier déjà déposé ({@code a} puis {@code a/b} : un fichier ne peut pas être un dossier) ou s'il prend le nom d'un dossier
 * déjà impliqué ({@code a/b} puis {@code a}). Sans cette règle, deux dépôts sans doublon exact écriraient dans un espace de
 * travail réel l'un par-dessus l'autre, ou échoueraient à moitié.
 *
 * <p>Un nom refusé ne laisse aucune trace. Non thread-safe : un jeu par appel.
 */
public final class DepositNameSet {

    private final Set<String> files = new HashSet<>();
    private final Set<String> folders = new HashSet<>();

    /** @return {@code true} si le nom est accepté et retenu, {@code false} s'il entre en collision avec un nom déjà pris */
    public boolean add(String name) {
        String key = OverlayNames.collisionKey(name);
        if (files.contains(key) || folders.contains(key)) {
            return false;
        }
        for (int slash = key.indexOf('/'); slash >= 0; slash = key.indexOf('/', slash + 1)) {
            if (files.contains(key.substring(0, slash))) {
                return false;
            }
        }
        files.add(key);
        for (int slash = key.indexOf('/'); slash >= 0; slash = key.indexOf('/', slash + 1)) {
            folders.add(key.substring(0, slash));
        }
        return true;
    }
}
