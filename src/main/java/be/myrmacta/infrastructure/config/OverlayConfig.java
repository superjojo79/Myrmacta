package be.myrmacta.infrastructure.config;

import be.myrmacta.infrastructure.overlay.ChicoryOverlayRuntime;
import be.myrmacta.domain.overlay.port.in.ManageOverlaysUseCase;
import be.myrmacta.domain.overlay.port.out.OverlayRevocationStore;
import be.myrmacta.domain.overlay.usecase.ManageOverlaysUseCaseImpl;
import be.myrmacta.infrastructure.overlay.OverlayAdministrator;
import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.beans.factory.SmartInitializingSingleton;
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
        }
        return runtime;
    }

    @Bean
    OverlayAdministrator overlayAdministrator(OverlayProperties properties, ChicoryOverlayRuntime runtime, OverlayRevocationStore store) {
        return new OverlayAdministrator(properties, runtime, store);
    }

    /**
     * Premier chargement une fois tous les singletons créés (la base et ses révocations sont prêtes), avant les premiers jobs.
     * Un paquet refusé est journalisé et ignoré ; un répertoire illisible refuse le démarrage.
     */
    @Bean
    SmartInitializingSingleton overlayInitialLoad(OverlayProperties properties, OverlayAdministrator administrator) {
        return () -> {
            if (properties.enabled()) {
                administrator.rescan();
            }
        };
    }

    @Bean
    ManageOverlaysUseCase manageOverlaysUseCase(OverlayAdministrator administrator, OverlayRevocationStore store) {
        return new ManageOverlaysUseCaseImpl(administrator, store);
    }
}
