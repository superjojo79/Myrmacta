package be.myrmacta.infrastructure.overlay;

import static be.myrmacta.infrastructure.overlay.OverlayTestSupport.probeWasm;
import static be.myrmacta.infrastructure.overlay.OverlayTestSupport.sha256;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.domain.overlay.model.OverlayLimits;
import be.myrmacta.domain.overlay.model.OverlayManifest;
import be.myrmacta.infrastructure.overlay.ChicoryOverlayRuntime.ModuleRejection;
import org.junit.jupiter.api.Test;

/** TODO §163 (D-OVERLAY-HOST-API, D-OVERLAY-LIMITS) — contrôles faits au chargement, avant toute exécution. */
class ChicoryOverlayModuleChecksTest {

    private static final OverlayLimits LIMITS = new OverlayLimits(64, 2_000, 1_000, 10, 10_000, 1_000);

    private static VerifiedOverlay overlay(String id, byte[] wasm) {
        return new VerifiedOverlay(new OverlayManifest(id, "1.0.0", 1, "acme", sha256(wasm), "", LIMITS), wasm);
    }

    private static void assertRejected(byte[] wasm, ModuleRejection.Code code) {
        assertThatThrownBy(() -> new ChicoryOverlayRuntime(1).load(overlay("mod", wasm)))
                .isInstanceOf(ModuleRejection.class)
                .satisfies(e -> assertThat(((ModuleRejection) e).code()).isEqualTo(code));
    }

    @Test
    void loadsAMinimalConformingModule() {
        ChicoryOverlayRuntime rt = new ChicoryOverlayRuntime(1);
        rt.load(overlay("mod", WasmTestModules.valid(1)));
        assertThat(rt.manifest("mod")).isPresent();
    }

    @Test
    void loadsTheProbeThatImportsOnlyThePutFunction() {
        ChicoryOverlayRuntime rt = new ChicoryOverlayRuntime(1);
        rt.load(overlay("probe", probeWasm()));
        assertThat(rt.installed()).hasSize(1);
    }

    @Test
    void refusesAnyImportOtherThanTheHostApi() {
        assertRejected(WasmTestModules.withForeignImport(1), ModuleRejection.Code.IMPORT_NOT_ALLOWED);
    }

    @Test
    void refusesAModuleWithoutTheRequiredExports() {
        assertRejected(WasmTestModules.withoutProcess(1), ModuleRejection.Code.EXPORT_MISSING);
        assertRejected(WasmTestModules.withoutMemoryExport(1), ModuleRejection.Code.EXPORT_MISSING);
        assertRejected(WasmTestModules.withWrongProcessType(1), ModuleRejection.Code.EXPORT_MISSING);
    }

    @Test
    void refusesDeclaredMemoryAboveTheLimitBeforeInstantiating() {
        // 64 pages demandées par le manifeste : 64 déclarées passent, 65 non (une instance ne doit jamais allouer plus que le plafond)
        new ChicoryOverlayRuntime(1).load(overlay("mod", WasmTestModules.valid(64)));
        assertRejected(WasmTestModules.valid(65), ModuleRejection.Code.MEMORY_DECLARED_TOO_LARGE);
    }

    @Test
    void boundsTablesAtNAndNPlusOneBecauseTheyEscapeTheMemoryCeiling() {
        new ChicoryOverlayRuntime(1).load(overlay("mod", WasmTestModules.withTable(65_536, 65_536)));
        assertRejected(WasmTestModules.withTable(65_537, 65_537), ModuleRejection.Code.TABLE_TOO_LARGE);
        // une table sans maximum, ou dont le maximum dépasse la borne, peut grandir à l'exécution
        assertRejected(WasmTestModules.withTable(1, -1), ModuleRejection.Code.TABLE_TOO_LARGE);
        assertRejected(WasmTestModules.withTable(1, 65_537), ModuleRejection.Code.TABLE_TOO_LARGE);
    }

    @Test
    void boundsGlobalsAtNAndNPlusOne() {
        new ChicoryOverlayRuntime(1).load(overlay("mod", WasmTestModules.withGlobals(1_000)));
        assertRejected(WasmTestModules.withGlobals(1_001), ModuleRejection.Code.TOO_MANY_GLOBALS);
    }

    @Test
    void refusesAModuleThatIsNotWebAssembly() {
        assertRejected(new byte[] {1, 2, 3}, ModuleRejection.Code.MODULE_INVALID);
        assertRejected(new byte[0], ModuleRejection.Code.MODULE_INVALID);
    }

    @Test
    void refusesAModuleThatCannotBeCompiledToBytecode() {
        // Une fonction trop grande pour une méthode JVM ne passe jamais par l'interpréteur : le module est refusé au chargement
        assertRejected(WasmTestModules.withHugeProcess(60_000), ModuleRejection.Code.FUNCTION_TOO_LARGE);
    }

    @Test
    void onlyAFunctionTooLargeIsFunctionTooLargeNotAnyChicoryCompilationRefusal() {
        // Source Chicory 1.7.5 vérifiée : compile() jette aussi ChicoryException pour d'autres causes (saut arrière
        // inattendu, opcode non géré) ; seules celles dont la cause est une méthode JVM trop grande portent ce motif.
        assertThat(ChicoryOverlayRuntime.isFunctionTooLargeForJvmMethod(
                new com.dylibso.chicory.wasm.ChicoryException("Unexpected backward jump"))).isFalse();
        assertThat(ChicoryOverlayRuntime.isFunctionTooLargeForJvmMethod(
                new com.dylibso.chicory.wasm.ChicoryException("Unhandled opcode: 0xfd"))).isFalse();
        assertThat(ChicoryOverlayRuntime.isFunctionTooLargeForJvmMethod(
                new com.dylibso.chicory.wasm.ChicoryException(
                        "WASM function size exceeds the Java method size limits",
                        new org.objectweb.asm.MethodTooLargeException("Machine", "func_0", "()V", 65_536)))).isTrue();
    }

    @Test
    void refusesToReplaceAnInstalledOverlayInPlace() {
        ChicoryOverlayRuntime rt = new ChicoryOverlayRuntime(1);
        rt.load(overlay("mod", WasmTestModules.valid(1)));
        assertRejected(rt, WasmTestModules.valid(2), ModuleRejection.Code.ALREADY_LOADED);
    }

    private static void assertRejected(ChicoryOverlayRuntime rt, byte[] wasm, ModuleRejection.Code code) {
        assertThatThrownBy(() -> rt.load(overlay("mod", wasm)))
                .isInstanceOf(ModuleRejection.class)
                .satisfies(e -> assertThat(((ModuleRejection) e).code()).isEqualTo(code));
    }
}
