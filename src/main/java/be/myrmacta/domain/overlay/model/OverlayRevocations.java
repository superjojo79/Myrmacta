package be.myrmacta.domain.overlay.model;

import java.util.Set;
import java.util.TreeSet;

/** TODO §163 (D-OVERLAY-ADMIN) — révocations en vigueur : clés (identifiants du magasin de confiance) et empreintes de module. */
public record OverlayRevocations(Set<String> keys, Set<String> hashes) {

    public OverlayRevocations {
        keys = java.util.Collections.unmodifiableSet(new TreeSet<>(keys));
        hashes = java.util.Collections.unmodifiableSet(new TreeSet<>(hashes));
    }
}
