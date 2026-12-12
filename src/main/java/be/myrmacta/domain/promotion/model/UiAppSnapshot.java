package be.myrmacta.domain.promotion.model;

import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** L'interface applicative en place sur une instance : ses fichiers, l'empreinte de son document canonique et sa version. */
public record UiAppSnapshot(Map<String, String> files, String sha256, int version) {

    public UiAppSnapshot {
        Objects.requireNonNull(files, "files");
        Objects.requireNonNull(sha256, "sha256");
        files = java.util.Collections.unmodifiableMap(new TreeMap<>(files));
    }
}
