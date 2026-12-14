package be.myrmacta.domain.promotion.model;

import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** Une interface applicative en place sur une instance : son identifiant, ses fichiers, l'empreinte de son document canonique et sa version. */
public record UiAppSnapshot(String appId, Map<String, String> files, String sha256, int version) {

    public UiAppSnapshot {
        Objects.requireNonNull(appId, "appId");
        Objects.requireNonNull(files, "files");
        Objects.requireNonNull(sha256, "sha256");
        files = java.util.Collections.unmodifiableMap(new TreeMap<>(files));
    }
}
