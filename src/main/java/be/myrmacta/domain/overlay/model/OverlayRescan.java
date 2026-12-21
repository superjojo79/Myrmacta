package be.myrmacta.domain.overlay.model;

import java.util.List;
import java.util.Map;

/**
 * TODO §163 (D-OVERLAY-ADMIN) — résultat d'une relecture du répertoire d'overlays : paquets chargés, laissés tels quels
 * (déjà chargés, identiques), retirés (plus présents ou refusés), et dossiers refusés avec leur code fixe. Aucune valeur
 * du paquet n'y figure.
 */
public record OverlayRescan(List<String> loaded, List<String> unchanged, List<String> removed, Map<String, String> rejected) {

    public OverlayRescan {
        loaded = List.copyOf(loaded);
        unchanged = List.copyOf(unchanged);
        removed = List.copyOf(removed);
        rejected = Map.copyOf(rejected);
    }
}
