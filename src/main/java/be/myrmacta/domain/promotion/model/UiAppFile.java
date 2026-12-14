package be.myrmacta.domain.promotion.model;

import java.util.Objects;

/** Un fichier de l'interface applicative en place : son chemin relatif à {@code ui/}, son texte et l'empreinte de ce texte (SHA-256). */
public record UiAppFile(String path, String text, String sha256) {

    public UiAppFile {
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(text, "text");
        Objects.requireNonNull(sha256, "sha256");
    }
}
