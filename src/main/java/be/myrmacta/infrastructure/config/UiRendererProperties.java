package be.myrmacta.infrastructure.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Renderer du portail applicatif ({@code /app-assets/renderer.js} et {@code renderer.css}). Les deux fichiers ne sont jamais dans ce
 * dépôt : ils sont fournis à l'exploitation, par le dossier qui les contient. {@code dir} vide = aucun renderer, les deux adresses
 * répondent 404 (échec fermé). Un dossier donné dont un fichier manque, est illisible ou trop gros empêche l'instance de démarrer.
 * {@code sha256Js} et {@code sha256Css} facultatifs : empreintes attendues, vérifiées au démarrage.
 */
@ConfigurationProperties(prefix = "app.ui.renderer")
public record UiRendererProperties(
        @DefaultValue("") String dir,
        @DefaultValue("") String sha256Js,
        @DefaultValue("") String sha256Css,
        @DefaultValue("4194304") int maxBytes) {

    public UiRendererProperties {
        dir = dir == null ? "" : dir.strip();
        sha256Js = hash(sha256Js, "sha256-js");
        sha256Css = hash(sha256Css, "sha256-css");
        if (maxBytes < 1024 || maxBytes > 16 * 1024 * 1024) {
            throw new IllegalArgumentException("app.ui.renderer.max-bytes must be between 1024 and 16777216");
        }
    }

    private static String hash(String value, String name) {
        String hash = value == null ? "" : value.strip().toLowerCase(java.util.Locale.ROOT);
        if (!hash.isEmpty() && !hash.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("app.ui.renderer." + name + " must be a SHA-256 in 64 hexadecimal characters");
        }
        return hash;
    }
}
