package be.myrmacta.infrastructure.config;

import be.myrmacta.domain.promotion.port.out.UiValidator;
import be.myrmacta.infrastructure.overlay.ChicoryUiValidator;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Validateur d'interface applicative. Sans {@code app.ui.validator.wasm}, aucun validateur : l'import d'une interface est refusé
 * (échec fermé). Avec un chemin, le module est lu et compilé au démarrage ; un fichier absent ou un module non conforme refuse le
 * démarrage de l'instance, pour ne jamais tourner sans le contrôle qu'on croit avoir.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(UiValidatorProperties.class)
public class UiValidatorConfig {

    @Bean
    UiValidator uiValidator(UiValidatorProperties properties) {
        if (properties.wasm().isEmpty()) {
            return files -> UiValidator.Result.unavailable();
        }
        Path path = Path.of(properties.wasm());
        byte[] module;
        try {
            if (!Files.isRegularFile(path) || Files.size(path) > properties.maxModuleBytes()) {
                throw new IllegalStateException("app.ui.validator.wasm is not a readable file within app.ui.validator.max-module-bytes");
            }
            module = Files.readAllBytes(path);
        } catch (IOException e) {
            throw new IllegalStateException("app.ui.validator.wasm cannot be read", e);
        }
        return new ChicoryUiValidator(module, new ChicoryUiValidator.Limits(
                properties.memoryPages(), properties.timeoutMillis(), properties.maxConcurrent(), properties.maxModuleBytes()));
    }
}
