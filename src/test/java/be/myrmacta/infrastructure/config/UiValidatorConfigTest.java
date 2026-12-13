package be.myrmacta.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;

import be.myrmacta.domain.promotion.port.out.UiValidator;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** Câblage du validateur d'interface : absent par défaut (échec fermé), chargé depuis le chemin configuré, démarrage refusé si illisible. */
class UiValidatorConfigTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner().withUserConfiguration(UiValidatorConfig.class);

    @Test
    void withoutAPathThereIsNoValidatorAndEveryInterfaceIsBlocked() {
        runner.run(context -> {
            UiValidator validator = context.getBean(UiValidator.class);
            assertThat(validator.validate(Map.of("app.yaml", "x")).available()).isFalse();
        });
    }

    @Test
    void aModuleAtTheConfiguredPathIsLoadedAndUsed(@TempDir Path dir) throws Exception {
        Path wasm = dir.resolve("validator.wasm");
        Files.write(wasm, be.myrmacta.infrastructure.overlay.UiValidatorTestModules.answering("{\"valid\":true,\"diagnostics\":[]}"));
        runner.withPropertyValues("app.ui.validator.wasm=" + wasm).run(context -> {
            var result = context.getBean(UiValidator.class).validate(Map.of("app.yaml", "x"));
            assertThat(result.available()).isTrue();
            assertThat(result.isValid()).isTrue();
        });
    }

    @Test
    void aMissingOrNonConformingModuleRefusesTheStartup(@TempDir Path dir) throws Exception {
        runner.withPropertyValues("app.ui.validator.wasm=" + dir.resolve("absent.wasm"))
                .run(context -> assertThat(context).hasFailed());
        Path junk = dir.resolve("junk.wasm");
        Files.write(junk, "not wasm".getBytes(StandardCharsets.UTF_8));
        runner.withPropertyValues("app.ui.validator.wasm=" + junk).run(context -> assertThat(context).hasFailed());
    }

    @Test
    void outOfRangeLimitsRefuseTheStartup() {
        runner.withPropertyValues("app.ui.validator.timeout-millis=50").run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues("app.ui.validator.memory-pages=16").run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues("app.ui.validator.max-concurrent=0").run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues("app.ui.validator.max-module-bytes=10").run(context -> assertThat(context).hasFailed());
    }

    @Test
    void anOptionalPinnedDigestMustMatchTheModule(@TempDir Path dir) throws Exception {
        byte[] module = be.myrmacta.infrastructure.overlay.UiValidatorTestModules.answering("{\"valid\":true,\"diagnostics\":[]}");
        Path wasm = dir.resolve("validator.wasm");
        Files.write(wasm, module);
        String digest = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(module));
        runner.withPropertyValues("app.ui.validator.wasm=" + wasm, "app.ui.validator.sha256=" + digest.toUpperCase())
                .run(context -> assertThat(context).hasNotFailed());
        runner.withPropertyValues("app.ui.validator.wasm=" + wasm, "app.ui.validator.sha256=" + "0".repeat(64))
                .run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues("app.ui.validator.wasm=" + wasm, "app.ui.validator.sha256=nothex")
                .run(context -> assertThat(context).hasFailed());
    }
}
