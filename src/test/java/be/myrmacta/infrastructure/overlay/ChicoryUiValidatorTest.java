package be.myrmacta.infrastructure.overlay;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.domain.promotion.port.out.UiValidator.Result;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Validateur embarqué : lecture du rapport, échec fermé en cas de panne, plafonds, module non conforme refusé au chargement. */
class ChicoryUiValidatorTest {

    private static final Map<String, String> FILES = Map.of("app.yaml", "id: demo\n");
    private static final ChicoryUiValidator.Limits LIMITS = new ChicoryUiValidator.Limits(1024, 5_000, 2, 8 * 1024 * 1024);

    private static ChicoryUiValidator validator(byte[] module) {
        return new ChicoryUiValidator(module, LIMITS);
    }

    @Test
    void aValidReportIsValidWithoutDiagnostics() {
        try (var v = validator(UiValidatorTestModules.answering("{\"valid\":true,\"diagnostics\":[]}"))) {
            Result r = v.validate(FILES);
            assertThat(r.available()).isTrue();
            assertThat(r.isValid()).isTrue();
            assertThat(r.errors()).isEmpty();
            assertThat(r.warnings()).isEmpty();
        }
    }

    @Test
    void errorsAndWarningsKeepTheirCodeAndPosition() {
        String report = "{\"valid\":false,\"diagnostics\":["
                + "{\"severity\":\"error\",\"code\":\"UI-SCH-012\",\"file\":\"ui/app.yaml\",\"line\":3,\"column\":7,\"message\":\"Type incorrect.\"},"
                + "{\"severity\":\"warning\",\"code\":\"UI-REF-009\",\"file\":\"ui/screens/a.yaml\",\"line\":0,\"column\":0,\"message\":\"Ecran inutilise.\"}]}";
        try (var v = validator(UiValidatorTestModules.answering(report))) {
            Result r = v.validate(FILES);
            assertThat(r.isValid()).isFalse();
            assertThat(r.errors()).containsExactly("UI-SCH-012 ui/app.yaml:3:7 Type incorrect.");
            assertThat(r.warnings()).containsExactly("UI-REF-009 ui/screens/a.yaml Ecran inutilise.");
        }
    }

    @Test
    void anInvalidReportWithoutAnyErrorStillBlocks() {
        try (var v = validator(UiValidatorTestModules.answering("{\"valid\":false,\"diagnostics\":[]}"))) {
            Result r = v.validate(FILES);
            assertThat(r.available()).isTrue();
            assertThat(r.isValid()).isFalse();
        }
    }

    @Test
    void anUnreadableAnswerBlocksWithAFixedMessageAndNeverEchoesIt() {
        try (var v = validator(UiValidatorTestModules.answering("secret-not-json"))) {
            Result r = v.validate(FILES);
            assertThat(r.isValid()).isFalse();
            assertThat(String.join(" ", r.errors())).contains("validator").doesNotContain("secret");
        }
    }

    @Test
    void diagnosticsAreCappedInCountAndLength() {
        StringBuilder sb = new StringBuilder("{\"valid\":false,\"diagnostics\":[");
        for (int i = 0; i < ChicoryUiValidator.MAX_DIAGNOSTICS + 5; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append("{\"severity\":\"error\",\"code\":\"UI-X-001\",\"file\":\"f\",\"line\":1,\"column\":1,\"message\":\"")
                    .append("m".repeat(1000)).append("\"}");
        }
        sb.append("]}");
        try (var v = validator(UiValidatorTestModules.answering(sb.toString()))) {
            Result r = v.validate(FILES);
            assertThat(r.errors()).hasSize(ChicoryUiValidator.MAX_DIAGNOSTICS);
            assertThat(r.errors()).allSatisfy(e -> assertThat(e.length()).isLessThanOrEqualTo(ChicoryUiValidator.MAX_DIAGNOSTIC_CHARS));
        }
    }

    @Test
    void controlCharactersInAMessageAreReplaced() {
        String report = "{\"valid\":false,\"diagnostics\":[{\"severity\":\"error\",\"code\":\"UI-X-001\",\"file\":\"f\",\"line\":1,\"column\":1,"
                + "\"message\":\"a\\nb\\u0000c\"}]}";
        try (var v = validator(UiValidatorTestModules.answering(report))) {
            assertThat(v.validate(FILES).errors().get(0)).doesNotContain("\n").doesNotContain("\u0000");
        }
    }

    @Test
    void aModuleWhoseAllocationIsRefusedIsNeverWrittenToAndBlocks() {
        var limits = new ChicoryUiValidator.Limits(1024, 2_000, 2, 8 * 1024 * 1024);
        try (var v = new ChicoryUiValidator(UiValidatorTestModules.refusingAlloc(), limits)) {
            Result r = v.validate(FILES);
            assertThat(r.available()).isTrue();
            assertThat(r.isValid()).isFalse();
            assertThat(String.join(" ", r.errors())).isEqualTo("the interface validator failed: the validator failed");
        }
    }

    @Test
    void aRunawayModuleIsInterruptedAtTheDeadlineAndBlocks() {
        var limits = new ChicoryUiValidator.Limits(1024, 300, 2, 8 * 1024 * 1024);
        try (var v = new ChicoryUiValidator(UiValidatorTestModules.looping(), limits)) {
            long start = System.nanoTime();
            Result r = v.validate(FILES);
            assertThat((System.nanoTime() - start) / 1_000_000).isLessThan(3_000);
            assertThat(r.available()).isTrue();
            assertThat(r.isValid()).isFalse();
            assertThat(String.join(" ", r.errors())).contains("validator");
        }
    }

    @Test
    void aModuleWithAnImportOrMissingExportIsRefusedAtLoad() {
        assertThatThrownBy(() -> validator(UiValidatorTestModules.withForeignImport())).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> validator(UiValidatorTestModules.withoutProcess())).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> validator(new byte[] {1, 2, 3})).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aModuleThatCannotBeCompiledToBytecodeIsRefusedAtLoad() {
        // Une fonction trop grande pour une méthode JVM ne passe jamais par l'interpréteur : refus au chargement, échec fermé
        assertThatThrownBy(() -> validator(WasmTestModules.withHugeProcess(60_000))).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void anOversizedModuleOrMemoryDeclarationIsRefused() {
        var tiny = new ChicoryUiValidator.Limits(2, 5_000, 2, 8 * 1024 * 1024); // le module en déclare 4
        assertThatThrownBy(() -> new ChicoryUiValidator(UiValidatorTestModules.answering("{}"), tiny)).isInstanceOf(IllegalStateException.class);
        var small = new ChicoryUiValidator.Limits(1024, 5_000, 2, 16);
        assertThatThrownBy(() -> new ChicoryUiValidator(UiValidatorTestModules.answering("{}"), small)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void anInputBeyondTheCapIsRefusedWithoutCallingTheModule() {
        var limits = new ChicoryUiValidator.Limits(1024, 5_000, 2, 8 * 1024 * 1024, 100);
        try (var v = new ChicoryUiValidator(UiValidatorTestModules.answering("{\"valid\":true,\"diagnostics\":[]}"), limits)) {
            Result r = v.validate(Map.of("app.yaml", "x".repeat(200)));
            assertThat(r.isValid()).isFalse();
            assertThat(r.available()).isTrue();
        }
    }

    @Test
    void onlyWarningAndInfoAreWarningsAnyOtherSeverityBlocks() {
        for (String severity : new String[] {"fatal", "Error", "ERROR", "", "critical"}) {
            String report = "{\"valid\":true,\"diagnostics\":[{\"severity\":\"" + severity + "\",\"code\":\"UI-X-001\",\"file\":\"f\",\"line\":1,\"column\":1,\"message\":\"m\"}]}";
            try (var v = validator(UiValidatorTestModules.answering(report))) {
                assertThat(v.validate(FILES).isValid()).as(severity).isFalse();
            }
        }
        for (String severity : new String[] {"warning", "info"}) {
            String report = "{\"valid\":true,\"diagnostics\":[{\"severity\":\"" + severity + "\",\"code\":\"UI-X-001\",\"file\":\"f\",\"line\":1,\"column\":1,\"message\":\"m\"}]}";
            try (var v = validator(UiValidatorTestModules.answering(report))) {
                Result r = v.validate(FILES);
                assertThat(r.isValid()).as(severity).isTrue();
                assertThat(r.warnings()).hasSize(1);
            }
        }
    }

    @Test
    void formattingAndBidirectionalCharactersAreReplacedToo() {
        String report = "{\"valid\":false,\"diagnostics\":[{\"severity\":\"error\",\"code\":\"UI-X-001\",\"file\":\"f\",\"line\":1,\"column\":1,"
                + "\"message\":\"a\\u202eb\\u200bc\\u0085d\"}]}";
        try (var v = validator(UiValidatorTestModules.answering(report))) {
            String message = v.validate(FILES).errors().get(0);
            assertThat(message).doesNotContain("\u202e").doesNotContain("\u200b").doesNotContain("\u0085");
        }
    }

    @Test
    void whenNoSlotIsFreeTheCallIsRefusedAtOnceAndTheSlotComesBackAfterATimeout() throws Exception {
        var limits = new ChicoryUiValidator.Limits(1024, 1_500, 1, 8 * 1024 * 1024);
        try (var v = new ChicoryUiValidator(UiValidatorTestModules.looping(), limits)) {
            var first = java.util.concurrent.CompletableFuture.supplyAsync(() -> v.validate(FILES));
            Thread.sleep(300);
            long start = System.nanoTime();
            Result busy = v.validate(FILES);
            assertThat((System.nanoTime() - start) / 1_000_000).isLessThan(500);
            assertThat(String.join(" ", busy.errors())).contains("busy");
            assertThat(String.join(" ", first.get(5, java.util.concurrent.TimeUnit.SECONDS).errors())).contains("time limit");
            // le créneau revient une fois le fil réellement terminé
            String last = "";
            for (int i = 0; i < 40 && !last.contains("time limit"); i++) {
                last = String.join(" ", v.validate(FILES).errors());
                if (last.contains("busy")) {
                    Thread.sleep(100);
                }
            }
            assertThat(last).contains("time limit");
        }
    }
}
