package be.myrmacta.infrastructure.config;

import be.myrmacta.infrastructure.overlay.ChicoryOverlayRuntime;
import be.myrmacta.infrastructure.overlay.OverlayDirectoryLoader;
import be.myrmacta.infrastructure.overlay.OverlayPackageVerifier;
import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * TODO §163 (D-OVERLAY-RUNTIME) — overlays WebAssembly signés. Sans {@code app.overlays.enabled=true}, le port existe mais
 * ne contient rien : aucun fichier lu, aucun module compilé, tout appel est refusé ({@code NOT_LOADED}). Activé avec un
 * répertoire inexistant, l'instance refuse de démarrer ; un paquet refusé, lui, est journalisé et ignoré.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(OverlayProperties.class)
public class OverlayConfig {

    @Bean(destroyMethod = "close")
    ChicoryOverlayRuntime overlayRuntimePort(OverlayProperties properties) {
        ChicoryOverlayRuntime runtime = new ChicoryOverlayRuntime(properties.maxConcurrent(), properties.maxConcurrentPerOverlay());
        if (properties.enabled()) {
            Path directory = Path.of(properties.directory());
            if (!Files.isDirectory(directory)) {
                runtime.close();
                throw new IllegalStateException("app.overlays.directory is not an existing directory");
            }
            OverlayPackageVerifier verifier = new OverlayPackageVerifier(
                    properties.publicKeys(), properties.revokedKeySet(), properties.revokedHashSet(), properties.ceiling(), properties.maxModuleBytes());
            new OverlayDirectoryLoader(verifier, runtime::load, properties.maxModuleBytes()).loadAll(directory);
        }
        return runtime;
    }
}
