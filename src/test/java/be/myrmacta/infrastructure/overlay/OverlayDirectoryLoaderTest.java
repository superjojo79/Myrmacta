package be.myrmacta.infrastructure.overlay;

import static be.myrmacta.infrastructure.overlay.OverlayTestSupport.manifest;
import static be.myrmacta.infrastructure.overlay.OverlayTestSupport.newKey;
import static be.myrmacta.infrastructure.overlay.OverlayTestSupport.probeWasm;
import static be.myrmacta.infrastructure.overlay.OverlayTestSupport.sha256;
import static be.myrmacta.infrastructure.overlay.OverlayTestSupport.sign;
import static org.assertj.core.api.Assertions.assertThat;

import be.myrmacta.domain.overlay.model.OverlayLimits;
import be.myrmacta.infrastructure.overlay.OverlayDirectoryLoader.Report;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** TODO §163 (D-OVERLAY-PACKAGE) — installation au démarrage depuis {@code <répertoire>/<id>/overlay.{json,wasm,sig}}. */
class OverlayDirectoryLoaderTest {

    private final KeyPair acme = newKey();
    private final byte[] wasm = probeWasm();

    private OverlayDirectoryLoader loader(ChicoryOverlayRuntime rt) {
        OverlayPackageVerifier v = new OverlayPackageVerifier(Map.of("acme", acme.getPublic()), Set.of(), Set.of(), OverlayLimits.DEFAULTS, 1024 * 1024);
        return new OverlayDirectoryLoader(v, rt::load, 1024 * 1024);
    }

    private void install(Path root, String dir, String id, KeyPair signer) throws IOException {
        Path d = Files.createDirectories(root.resolve(dir));
        byte[] m = manifest(id, "acme", sha256(wasm));
        Files.write(d.resolve("overlay.json"), m);
        Files.write(d.resolve("overlay.wasm"), wasm);
        Files.write(d.resolve("overlay.sig"), sign(signer, m));
    }

    @Test
    void loadsEveryValidPackageAndReportsTheOthersWithoutStopping(@TempDir Path root) throws IOException {
        install(root, "probe", "probe", acme);
        install(root, "forged", "forged", newKey());
        install(root, "elsewhere", "other-name", acme);
        Files.createDirectories(root.resolve("empty"));
        Files.writeString(root.resolve("README.txt"), "ignored");
        ChicoryOverlayRuntime rt = new ChicoryOverlayRuntime(1);

        Report report = loader(rt).loadAll(root);

        assertThat(report.loaded()).containsExactly("probe");
        assertThat(report.rejected()).containsOnlyKeys("forged", "elsewhere", "empty");
        assertThat(report.rejected().get("forged")).isEqualTo("SIGNATURE_INVALID");
        assertThat(report.rejected().get("elsewhere")).isEqualTo("DIRECTORY_NAME_MISMATCH");
        assertThat(report.rejected().get("empty")).isEqualTo("FILE_MISSING");
        assertThat(rt.installed()).hasSize(1);
    }

    @Test
    void anAbsentDirectoryLoadsNothing(@TempDir Path root) {
        Report report = loader(new ChicoryOverlayRuntime(1)).loadAll(root.resolve("absent"));
        assertThat(report.loaded()).isEmpty();
        assertThat(report.rejected()).isEmpty();
    }

    @Test
    void refusesAFileAboveItsSizeBoundWithoutReadingIt(@TempDir Path root) throws IOException {
        install(root, "probe", "probe", acme);
        Files.write(root.resolve("probe/overlay.wasm"), new byte[1024 * 1024 + 1]);
        Report report = loader(new ChicoryOverlayRuntime(1)).loadAll(root);
        assertThat(report.rejected()).containsEntry("probe", "FILE_TOO_LARGE");
    }

    @Test
    void doesNotFollowSymbolicLinks(@TempDir Path root, @TempDir Path outside) throws IOException {
        install(outside, "probe", "probe", acme);
        createLinkOrSkip(root.resolve("probe"), outside.resolve("probe"));
        Report report = loader(new ChicoryOverlayRuntime(1)).loadAll(root);
        assertThat(report.loaded()).isEmpty();
    }

    @Test
    void doesNotFollowALinkedPackageFile(@TempDir Path root, @TempDir Path outside) throws IOException {
        install(root, "probe", "probe", acme);
        Files.write(outside.resolve("real.wasm"), wasm);
        Files.delete(root.resolve("probe/overlay.wasm"));
        createLinkOrSkip(root.resolve("probe/overlay.wasm"), outside.resolve("real.wasm"));
        assertThat(loader(new ChicoryOverlayRuntime(1)).loadAll(root).rejected()).containsEntry("probe", "FILE_MISSING");
    }

    @Test
    void followsALinkedRootBecauseConfigurationMountsAreLinks(@TempDir Path real, @TempDir Path parent) throws IOException {
        install(real, "probe", "probe", acme);
        Path link = parent.resolve("overlays");
        createLinkOrSkip(link, real);
        assertThat(loader(new ChicoryOverlayRuntime(1)).loadAll(link).loaded()).containsExactly("probe");
    }

    private static void createLinkOrSkip(Path link, Path target) {
        try {
            Files.createSymbolicLink(link, target);
        } catch (UnsupportedOperationException | IOException e) {
            org.junit.jupiter.api.Assumptions.abort("système de fichiers sans liens symboliques");
        }
    }

    @Test
    void boundsEachFileAtNAndNPlusOne(@TempDir Path root) throws IOException {
        install(root, "probe", "probe", acme);
        Files.write(root.resolve("probe/overlay.sig"), new byte[65]);
        assertThat(loader(new ChicoryOverlayRuntime(1)).loadAll(root).rejected()).containsEntry("probe", "FILE_TOO_LARGE");
        Files.write(root.resolve("probe/overlay.sig"), new byte[64]);
        assertThat(loader(new ChicoryOverlayRuntime(1)).loadAll(root).rejected()).containsEntry("probe", "SIGNATURE_INVALID");
        install(root, "probe", "probe", acme);
        Files.write(root.resolve("probe/overlay.wasm"), new byte[1024 * 1024]);
        assertThat(loader(new ChicoryOverlayRuntime(1)).loadAll(root).rejected().get("probe")).isNotEqualTo("FILE_TOO_LARGE");
    }

    @Test
    void anUnexpectedFailureWhileInstallingRejectsOnlyThatPackage(@TempDir Path root) throws IOException {
        install(root, "probe", "probe", acme);
        install(root, "second", "second", acme);
        OverlayPackageVerifier v = new OverlayPackageVerifier(Map.of("acme", acme.getPublic()), Set.of(), Set.of(), OverlayLimits.DEFAULTS, 1024 * 1024);
        java.util.List<String> installed = new java.util.ArrayList<>();
        Report report = new OverlayDirectoryLoader(v, o -> {
            if (o.manifest().id().equals("probe")) {
                throw new ArrayIndexOutOfBoundsException();
            }
            installed.add(o.manifest().id());
        }, 1024 * 1024).loadAll(root);
        assertThat(report.rejected()).containsEntry("probe", "LOAD_FAILED");
        assertThat(report.loaded()).containsExactly("second");
        assertThat(installed).containsExactly("second");
        Report stack = new OverlayDirectoryLoader(v, o -> {
            throw new StackOverflowError();
        }, 1024 * 1024).loadAll(root);
        assertThat(stack.rejected()).containsEntry("probe", "LOAD_FAILED").containsEntry("second", "LOAD_FAILED");
    }

    @Test
    void aModuleRefusedByTheRuntimeIsReported(@TempDir Path root) throws IOException {
        byte[] bad = WasmTestModules.withForeignImport(1);
        Path d = Files.createDirectories(root.resolve("foreign"));
        byte[] m = manifest("foreign", "acme", sha256(bad));
        Files.write(d.resolve("overlay.json"), m);
        Files.write(d.resolve("overlay.wasm"), bad);
        Files.write(d.resolve("overlay.sig"), sign(acme, m));
        Report report = loader(new ChicoryOverlayRuntime(1)).loadAll(root);
        assertThat(report.rejected()).containsEntry("foreign", "IMPORT_NOT_ALLOWED");
    }

    @Test
    void neverWritesControlCharactersOrLongNamesToTheLog() {
        assertThat(OverlayDirectoryLoader.safeForLog("a\nFORGED line\r\t")).isEqualTo("a?FORGED line??");
        assertThat(OverlayDirectoryLoader.safeForLog("a\u0085b\u2028c\u2029d")).isEqualTo("a?b?c?d");
        assertThat(OverlayDirectoryLoader.safeForLog("x".repeat(80))).hasSize(80);
        assertThat(OverlayDirectoryLoader.safeForLog("x".repeat(81))).hasSize(81).endsWith("…");
    }

    @Test
    void anIdenticalAlreadyInstalledPackageIsReportedUnchangedNotReloaded(@TempDir Path root) throws IOException {
        install(root, "probe", "probe", acme);
        ChicoryOverlayRuntime rt = new ChicoryOverlayRuntime(1);
        loader(rt).loadAll(root);
        OverlayPackageVerifier v = new OverlayPackageVerifier(Map.of("acme", acme.getPublic()), Set.of(), Set.of(), OverlayLimits.DEFAULTS, 1024 * 1024);
        OverlayDirectoryLoader again = new OverlayDirectoryLoader(v, rt::load, 1024 * 1024,
                verified -> rt.manifest(verified.manifest().id()).filter(verified.manifest()::equals).isPresent());

        Report report = again.loadAll(root);

        assertThat(report.loaded()).isEmpty();
        assertThat(report.unchanged()).containsExactly("probe");
        assertThat(report.rejected()).isEmpty();
        assertThat(report.complete()).isTrue();
    }

    @Test
    void aMissingDirectoryIsIncompleteSoNothingMayBeUnloadedOnItsAccount(@TempDir Path root) {
        assertThat(loader(new ChicoryOverlayRuntime(1)).loadAll(root.resolve("absent")).complete()).isFalse();
    }
}
