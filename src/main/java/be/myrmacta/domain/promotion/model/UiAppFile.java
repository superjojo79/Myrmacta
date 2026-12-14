package be.myrmacta.domain.promotion.model;

import java.util.Objects;

/**
 * Un fichier de l'interface applicative en place : son chemin relatif à {@code ui/}, son texte et son étiquette de version, qui change
 * quand l'interface change (SHA-256 de l'empreinte de l'interface et du chemin) : elle se calcule sans hacher le fichier.
 */
public record UiAppFile(String path, String text, String etag) {

    public UiAppFile {
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(text, "text");
        Objects.requireNonNull(etag, "etag");
    }
}
