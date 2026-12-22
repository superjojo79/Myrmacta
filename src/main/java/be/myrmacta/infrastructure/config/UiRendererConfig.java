package be.myrmacta.infrastructure.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Lit le renderer du portail au démarrage. Sans {@code app.ui.renderer.dir}, aucun renderer ; avec un dossier, {@code renderer.js} et
 * {@code renderer.css} doivent y être des fichiers réguliers (pas de lien suivi), dans la borne de taille, et conformes à leur empreinte
 * si elle est donnée : sinon l'instance ne démarre pas, pour ne jamais servir au navigateur un code que l'exploitant ne reconnaît pas.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(UiRendererProperties.class)
public class UiRendererConfig {

    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(UiRendererConfig.class);

    /** Les deux fichiers servis, ou {@link #NONE}. */
    public record UiRendererAssets(byte[] js, byte[] css, String jsEtag, String cssEtag) {
        public static final UiRendererAssets NONE = new UiRendererAssets(null, null, null, null);

        public boolean available() {
            return js != null;
        }
    }

    @Bean
    UiRendererAssets uiRendererAssets(UiRendererProperties properties) {
        if (properties.dir().isEmpty()) {
            return UiRendererAssets.NONE;
        }
        byte[] js = read(Path.of(properties.dir(), "renderer.js"), properties.maxBytes(), properties.sha256Js(), "renderer.js");
        byte[] css = read(Path.of(properties.dir(), "renderer.css"), properties.maxBytes(), properties.sha256Css(), "renderer.css");
        return new UiRendererAssets(js, css, sha256(js), sha256(css));
    }

    private static byte[] read(Path path, int maxBytes, String expected, String name) {
        try {
            if (!Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalStateException("app.ui.renderer.dir: " + name + " is not a regular file");
            }
            byte[] bytes;
            try (java.io.InputStream in = Files.newInputStream(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                // lecture bornée : un fichier qui grossit entre le contrôle et la lecture ne dépasse jamais la borne
                bytes = in.readNBytes(maxBytes + 1);
            }
            if (bytes.length > maxBytes) {
                throw new IllegalStateException("app.ui.renderer.dir: " + name + " exceeds app.ui.renderer.max-bytes");
            }
            if (expected.isEmpty()) {
                LOG.warn("app.ui.renderer.dir: no SHA-256 configured for {}: its integrity is not checked", name);
            }
            if (!expected.isEmpty() && !expected.equals(sha256(bytes))) {
                throw new IllegalStateException("app.ui.renderer.dir: " + name + " does not match its configured SHA-256");
            }
            return bytes;
        } catch (IOException e) {
            throw new IllegalStateException("app.ui.renderer.dir: " + name + " cannot be read", e);
        }
    }

    private static String sha256(byte[] bytes) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
