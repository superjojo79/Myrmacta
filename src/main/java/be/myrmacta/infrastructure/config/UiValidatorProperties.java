package be.myrmacta.infrastructure.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Validateur d'interface applicative (arborescence {@code ui/} d'un bundle). Le module WebAssembly n'est jamais dans ce dépôt : il
 * est fourni à l'exploitation, par son chemin. {@code wasm} vide = aucun validateur, l'import d'une interface est refusé (échec
 * fermé). Un chemin donné mais illisible, ou un module non conforme, empêche l'instance de démarrer. {@code sha256} facultatif : empreinte
 * attendue du module, vérifiée au démarrage (une écriture sur le chemin ne remplace plus le contrôle sans que l'exploitant le sache).
 */
@ConfigurationProperties(prefix = "app.ui.validator")
public record UiValidatorProperties(
        @DefaultValue("") String wasm,
        @DefaultValue("") String sha256,
        @DefaultValue("1024") int memoryPages,
        @DefaultValue("10000") long timeoutMillis,
        @DefaultValue("2") int maxConcurrent,
        @DefaultValue("8388608") int maxModuleBytes) {

    public UiValidatorProperties {
        wasm = wasm == null ? "" : wasm.strip();
        sha256 = sha256 == null ? "" : sha256.strip().toLowerCase(java.util.Locale.ROOT);
        if (!sha256.isEmpty() && !sha256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("app.ui.validator.sha256 must be a SHA-256 in 64 hexadecimal characters");
        }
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
