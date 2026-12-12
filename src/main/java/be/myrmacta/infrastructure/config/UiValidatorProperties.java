package be.myrmacta.infrastructure.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Validateur d'interface applicative (arborescence {@code ui/} d'un bundle). Le module WebAssembly n'est jamais dans ce dépôt : il
 * est fourni à l'exploitation, par son chemin. {@code wasm} vide = aucun validateur, l'import d'une interface est refusé (échec
 * fermé). Un chemin donné mais illisible, ou un module non conforme, empêche l'instance de démarrer.
 */
@ConfigurationProperties(prefix = "app.ui.validator")
public record UiValidatorProperties(
        @DefaultValue("") String wasm,
        @DefaultValue("1024") int memoryPages,
        @DefaultValue("10000") long timeoutMillis,
        @DefaultValue("2") int maxConcurrent,
        @DefaultValue("8388608") int maxModuleBytes) {

    public UiValidatorProperties {
        wasm = wasm == null ? "" : wasm.strip();
        if (memoryPages < 17 || memoryPages > 8192) {
            throw new IllegalArgumentException("app.ui.validator.memory-pages must be between 17 and 8192");
        }
        if (timeoutMillis < 100 || timeoutMillis > 120_000) {
            throw new IllegalArgumentException("app.ui.validator.timeout-millis must be between 100 and 120000");
        }
        if (maxConcurrent < 1 || maxConcurrent > 16) {
            throw new IllegalArgumentException("app.ui.validator.max-concurrent must be between 1 and 16");
        }
        if (maxModuleBytes < 1024 || maxModuleBytes > 32 * 1024 * 1024) {
            throw new IllegalArgumentException("app.ui.validator.max-module-bytes must be between 1024 and 33554432");
        }
    }
}
