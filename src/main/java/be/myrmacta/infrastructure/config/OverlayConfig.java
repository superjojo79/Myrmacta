package be.myrmacta.infrastructure.config;

import be.myrmacta.domain.overlay.port.out.OverlayRuntimePort;
import be.myrmacta.infrastructure.overlay.ChicoryOverlayRuntime;
import be.myrmacta.infrastructure.overlay.OverlayDirectoryLoader;
import be.myrmacta.infrastructure.overlay.OverlayPackageVerifier;
import java.nio.file.Path;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * TODO §163 (D-OVERLAY-RUNTIME) — overlays WebAssembly signés. Sans {@code app.overlays.enabled=true}, le port existe mais
 * ne contient rien : aucun fichier lu, aucun module compilé, tout appel est refusé ({@code NOT_LOADED}).
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(OverlayProperties.class)
public class OverlayConfig {

    @Bean
    OverlayRuntimePort overlayRuntimePort(OverlayProperties properties) {
        ChicoryOverlayRuntime runtime = new ChicoryOverlayRuntime(properties.maxConcurrent());
        if (properties.enabled()) {
            OverlayPackageVerifier verifier = new OverlayPackageVerifier(
                    properties.publicKeys(), properties.revokedKeySet(), properties.revokedHashSet(), properties.ceiling(), properties.maxModuleBytes());
            new OverlayDirectoryLoader(verifier, runtime, properties.maxModuleBytes()).loadAll(Path.of(properties.directory()));
        }
        return runtime;
    }
}
