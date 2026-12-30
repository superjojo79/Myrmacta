package be.myrmacta.infrastructure.overlay;

import static be.myrmacta.infrastructure.overlay.OverlayTestSupport.probeWasm;
import static be.myrmacta.infrastructure.overlay.OverlayTestSupport.sha256;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.domain.overlay.model.OverlayLimits;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
X livré aux opérateurs ({@code scripts/overlay-sign.sh}, {@code scripts/OverlaySign.java})
 * produit des paquets acceptés par {@link OverlayPackageVerifier} : ce test exécute l'outil réel, pas une réimplémentation.
 * Un paquet modifié après signature est refusé.
 */
class OverlaySignToolTest {

    private static final Path SCRIPT = Path.of("scripts/overlay-sign.sh");

    @TempDir
    Path work;

    @Test
    void theToolOutputIsAcceptedByTheVerifierAndATamperedPackageIsRefused() throws Exception {
        byte[] wasm = probeWasm();
        Path dir = packageDir(wasm);

        String publicKey = run("keygen", keyPath().toString());
        // une seule ligne, la clé publique X.509 en base64 : jamais la clé privée
        assertThat(publicKey.strip()).doesNotContain(" ");
        assertThat(publicKey.strip()).isEqualTo(Files.readString(keyPath().resolveSibling(keyPath().getFileName() + ".pub")).strip());
        assertThat(publicKey.strip()).doesNotContain(Files.readString(keyPath()).strip());

        run("sign", keyPath().toString(), dir.toString());
        OverlayPackageVerifier verifier = new OverlayPackageVerifier(
                Map.of("acme", publicKey(publicKey)), Set.of(), Set.of(), OverlayLimits.DEFAULTS, 8 * 1024 * 1024);
        VerifiedOverlay verified = verifier.verify(packageOf(dir));
        assertThat(verified.manifest().id()).isEqualTo("probe");

        // un octet du manifeste modifié après signature : refus
        Files.write(dir.resolve("overlay.json"), OverlayTestSupport.manifest("probe", "acme", sha256(wasm), ",\"description\":\"x\""));
        assertThatThrownBy(() -> verifier.verify(packageOf(dir)))
                .isInstanceOf(OverlayPackageVerifier.Rejection.class)
                .satisfies(e -> assertThat(((OverlayPackageVerifier.Rejection) e).code())
                        .isEqualTo(OverlayPackageVerifier.Rejection.Code.SIGNATURE_INVALID));

        // le module remplacé après signature : refus
        Files.write(dir.resolve("overlay.json"), OverlayTestSupport.manifest("probe", "acme", sha256(wasm)));
        Files.write(dir.resolve("overlay.wasm"), new byte[] {0, 'a', 's', 'm', 1, 0, 0, 0});
        assertThatThrownBy(() -> verifier.verify(packageOf(dir)))
                .isInstanceOf(OverlayPackageVerifier.Rejection.class)
                .satisfies(e -> assertThat(((OverlayPackageVerifier.Rejection) e).code())
                        .isEqualTo(OverlayPackageVerifier.Rejection.Code.HASH_MISMATCH));
    }

    @Test
    void keygenNeverOverwritesAndNeverWritesInsideARepository() throws Exception {
        assertThat(run("keygen", keyPath().toString())).doesNotContain(" ");
        // une clé existante n'est jamais écrasée
        assertThat(runFailure("keygen", keyPath().toString())).contains("jamais écrasée");
        // la clé privée ne va jamais dans le dépôt (target/ est dans l'arbre git de l'instance de test)
        assertThat(runFailure("keygen", Path.of("target/overlay-sign-test-key").toString())).contains("dépôt");
        assertThat(Files.exists(Path.of("target/overlay-sign-test-key"))).isFalse();
    }

    @Test
    void signRefusesAKeyInsideTheOverlayDirectory() throws Exception {
        byte[] wasm = probeWasm();
        Path dir = packageDir(wasm);
        run("keygen", dir.resolve("acme.key").toString());
        assertThat(runFailure("sign", dir.resolve("acme.key").toString(), dir.toString())).contains("répertoire des overlays");
        assertThat(Files.exists(dir.resolve("overlay.sig"))).isFalse();
    }

    @Test
    void thePrivateKeyFileHasRestrictedPermissions() throws Exception {
        run("keygen", keyPath().toString());
        try {
            var perms = Files.getPosixFilePermissions(keyPath());
            assertThat(perms).isEqualTo(java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException e) {
            // Windows : pas de droits POSIX, l'opérateur restreint le fichier à la main
        }
    }

    @Test
    void signNeverWritesThroughASymbolicLinkOverlaySig() throws Exception {
        byte[] wasm = probeWasm();
        Path dir = packageDir(wasm);
        run("keygen", keyPath().toString());
        byte[] keyBefore = Files.readAllBytes(keyPath());
        // un paquet vient d'un tiers : un overlay.sig qui serait un lien vers la clé privée ne doit jamais la suivre
        createLinkOrSkip(dir.resolve("overlay.sig"), keyPath());
        assertThat(runFailure("sign", keyPath().toString(), dir.toString())).contains("existe déjà");
        assertThat(Files.readAllBytes(keyPath())).isEqualTo(keyBefore);
        // aucun fichier temporaire ne reste dans le paquet
        try (var files = Files.list(dir)) {
            assertThat(files.map(p -> p.getFileName().toString()))
                    .containsExactlyInAnyOrder("overlay.json", "overlay.wasm", "overlay.sig");
        }
    }

    @Test
    void signRefusesNonRegularPackageFiles() throws Exception {
        byte[] wasm = probeWasm();
        Path dir = packageDir(wasm);
        run("keygen", keyPath().toString());
        Path realManifest = work.resolve("ailleurs-manifeste.json");
        Files.write(realManifest, OverlayTestSupport.manifest("probe", "acme", sha256(wasm)));
        Files.delete(dir.resolve("overlay.json"));
        createLinkOrSkip(dir.resolve("overlay.json"), realManifest);
        assertThat(runFailure("sign", keyPath().toString(), dir.toString())).contains("régulier");
        Path realWasm = work.resolve("ailleurs-module.wasm");
        Files.write(realWasm, wasm);
        Files.delete(dir.resolve("overlay.wasm"));
        Files.write(dir.resolve("overlay.json"), OverlayTestSupport.manifest("probe", "acme", sha256(wasm)));
        createLinkOrSkip(dir.resolve("overlay.wasm"), realWasm);
        assertThat(runFailure("sign", keyPath().toString(), dir.toString())).contains("régulier");
        assertThat(Files.exists(dir.resolve("overlay.sig"))).isFalse();
    }

    @Test
    void signRefusesAKeyInsideTheOverlaysDirectoryOrThePackageDirectoryByRealPath() throws Exception {
        byte[] wasm = probeWasm();
        Path overlays = work.resolve("overlays");
        Path dir = overlays.resolve("probe");
        Files.createDirectories(dir);
        Files.write(dir.resolve("overlay.wasm"), wasm);
        Files.write(dir.resolve("overlay.json"), OverlayTestSupport.manifest("probe", "acme", sha256(wasm)));
        // la clé dans le répertoire des overlays, hors du dossier du paquet
        run("keygen", overlays.resolve("acme.key").toString());
        assertThat(runFailure("sign", overlays.resolve("acme.key").toString(), dir.toString()))
                .contains("répertoire des overlays");
        // la clé hors du répertoire des overlays mais dont le lien pointe dedans : chemins réels comparés
        run("keygen", overlays.resolve("vraie.key").toString());
        Path lien = work.resolve("echap.key");
        createLinkOrSkip(lien, overlays.resolve("vraie.key"));
        assertThat(runFailure("sign", lien.toString(), dir.toString())).contains("répertoire des overlays");
        assertThat(Files.exists(dir.resolve("overlay.sig"))).isFalse();
    }

    @Test
    void keygenRefusesASymlinkAtTheKeyOrPublicKeyPathAndNeverWritesThroughIt() throws Exception {
        Path ailleurs = work.resolve("ailleurs");
        Files.createDirectories(ailleurs);
        // la clé : un lien pendant vers l'extérieur n'est jamais suivi ni écrasé
        createLinkOrSkip(keyPath(), ailleurs.resolve("acme.key"));
        assertThat(runFailure("keygen", keyPath().toString())).contains("existe déjà");
        assertThat(Files.exists(ailleurs.resolve("acme.key"))).isFalse();
        // la clé publique : le lien pendant est refusé aussi, et rien n'est laissé derrière
        Files.delete(keyPath());
        createLinkOrSkip(keyPath().resolveSibling(keyPath().getFileName() + ".pub"), ailleurs.resolve("acme.pub"));
        assertThat(runFailure("keygen", keyPath().toString())).contains("existe déjà");
        assertThat(Files.exists(keyPath())).isFalse();
        assertThat(Files.exists(ailleurs.resolve("acme.pub"))).isFalse();
    }

    @Test
    void keygenRefusesInsideAGitWorktreeWhoseDotGitIsAFile() throws Exception {
        Path sousModule = work.resolve("sous-module");
        Files.createDirectories(sousModule);
        // un dépôt en travail ou un sous-module porte un fichier .git, pas un dossier
        Files.write(sousModule.resolve(".git"), "gitdir: /ailleurs/projet.git\n".getBytes(StandardCharsets.UTF_8));
        assertThat(runFailure("keygen", sousModule.resolve("acme.key").toString())).contains("dépôt");
        assertThat(Files.exists(sousModule.resolve("acme.key"))).isFalse();
    }

    @Test
    void keygenRestrictsTheKeyEvenWithAPermissiveUmask() throws Exception {
        assertThat(runWithUmask("000", "keygen", keyPath().toString())).doesNotContain(" ");
        try {
            assertThat(Files.getPosixFilePermissions(keyPath()))
                    .isEqualTo(java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException e) {
            // Windows : pas de droits POSIX, l'opérateur restreint le fichier à la main
        }
    }

    @Test
    void signDisplaysThePackageSummaryBeforeSigning() throws Exception {
        byte[] wasm = probeWasm();
        Path dir = packageDir(wasm);
        run("keygen", keyPath().toString());
        Files.write(dir.resolve("overlay.json"),
                OverlayTestSupport.manifest("pro\u0001be", "ac\u0001me", sha256(wasm)));
        String[] output = runBoth("sign", keyPath().toString(), dir.toString());
        assertThat(output[1]).contains("id=probe");
        assertThat(output[1]).contains("version=1.0.0");
        assertThat(output[1]).contains("signataire=acme");
        assertThat(output[1]).contains(sha256(wasm));
        assertThat(output[1]).contains("Plafonds");
        // les valeurs sont nettoyées des caractères de contrôle du manifeste
        assertThat(output[1]).doesNotContain("\u0001");
        // aucun fichier temporaire ne reste dans le paquet
        try (var files = Files.list(dir)) {
            assertThat(files.map(p -> p.getFileName().toString()))
                    .containsExactlyInAnyOrder("overlay.json", "overlay.wasm", "overlay.sig");
        }
    }

    /** Un système de fichiers sans liens symboliques (certains Windows) saute ces tests, comme OverlayDirectoryLoaderTest. */
    private static void createLinkOrSkip(Path link, Path target) {
        try {
            Files.createSymbolicLink(link, target);
        } catch (UnsupportedOperationException | IOException e) {
            org.junit.jupiter.api.Assumptions.abort("système de fichiers sans liens symboliques");
        }
    }

    @Test
    void signWritesAnOverlaySigReadableByTheInstance() throws Exception {
        byte[] wasm = probeWasm();
        Path dir = packageDir(wasm);
        run("keygen", keyPath().toString());
        run("sign", keyPath().toString(), dir.toString());
        try {
            // la signature est une donnée publique : lisible par l'utilisateur de l'instance (conteneur, uid
            // différent), pas seulement par l'auteur du paquet
            assertThat(Files.getPosixFilePermissions(dir.resolve("overlay.sig")))
                    .isEqualTo(java.nio.file.attribute.PosixFilePermissions.fromString("rw-r--r--"));
        } catch (UnsupportedOperationException e) {
            // Windows : pas de droits POSIX
        }
    }

    @Test
    void signRefusesAManifestWithAUnicodeEscape() throws Exception {
        byte[] wasm = probeWasm();
        Path dir = work.resolve("overlays/probe");
        Files.createDirectories(dir);
        Files.write(dir.resolve("overlay.wasm"), wasm);
        // « limit\u0073 » est du JSON valide : l'analyseur de l'instance y lit « limits » (memoryPages 8000) alors que
        // le résumé de l'outil afficherait « plafonds par défaut » — l'outil refuse de signer ce qu'il ne peut pas
        // résumer fidèlement
        Files.write(dir.resolve("overlay.json"), OverlayTestSupport.manifest("probe", "acme", sha256(wasm),
                ",\"limit\\u0073\":{\"memoryPages\":8000,\"timeoutMillis\":120000,\"maxInputBytes\":16777216,"
                        + "\"maxDeposits\":200,\"maxDepositBytes\":67108864,\"maxResultBytes\":65536}"));
        run("keygen", keyPath().toString());
        assertThat(runFailure("sign", keyPath().toString(), dir.toString())).contains("échappement");
        assertThat(Files.exists(dir.resolve("overlay.sig"))).isFalse();
    }

    @Test
    void theSummaryStripsNonAsciiControlAndFormatCharacters() throws Exception {
        byte[] wasm = probeWasm();
        Path dir = work.resolve("overlays/probe");
        Files.createDirectories(dir);
        Files.write(dir.resolve("overlay.wasm"), wasm);
        // U+202E (bidi) et U+009B (contrôle C1) ne passent pas sur la console, même en UTF-8
        Files.write(dir.resolve("overlay.json"),
                OverlayTestSupport.manifest("pro\u202Ebe", "ac\u009Bme", sha256(wasm)));
        run("keygen", keyPath().toString());
        String[] output = runBoth("sign", keyPath().toString(), dir.toString());
        assertThat(output[1]).contains("id=probe");
        assertThat(output[1]).contains("signataire=acme");
        assertThat(output[1]).doesNotContain("\u202E");
        assertThat(output[1]).doesNotContain("\u009B");
    }

    /** Paquet sous {@code work/overlays} (le répertoire des overlays du test) ; la clé vit hors de ce répertoire. */
    private Path packageDir(byte[] wasm) throws IOException {
        Path dir = work.resolve("overlays/probe");
        Files.createDirectories(dir);
        Files.write(dir.resolve("overlay.wasm"), wasm);
        Files.write(dir.resolve("overlay.json"), OverlayTestSupport.manifest("probe", "acme", sha256(wasm)));
        return dir;
    }

    private Path keyPath() throws IOException {
        Path dir = work.resolve("cles");
        Files.createDirectories(dir);
        return dir.resolve("acme.key");
    }

    private static OverlayPackage packageOf(Path dir) throws IOException {
        return new OverlayPackage(
                Files.readAllBytes(dir.resolve("overlay.json")),
                Files.readAllBytes(dir.resolve("overlay.wasm")),
                Files.readAllBytes(dir.resolve("overlay.sig")));
    }

    private static PublicKey publicKey(String base64) throws Exception {
        return KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(base64.strip())));
    }

    /** Sortie standard de l'outil réel ; l'environnement porte le JAVA_HOME du JDK qui exécute les tests. */
    private static String run(String... args) throws IOException, InterruptedException {
        Process p = tool(args);
        String stderr = new String(p.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(p.waitFor()).as(stderr).isZero();
        return new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    }

    /** Sortie d'erreur et code non nul d'un refus de l'outil. */
    private static String runFailure(String... args) throws IOException, InterruptedException {
        Process p = tool(args);
        String stderr = new String(p.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(p.waitFor()).as(stderr).isNotZero();
        return stderr;
    }

    private static Process tool(String... args) throws IOException {
        return tool(null, args);
    }

    /** Sorties standard et d'erreur de l'outil réel (le résumé avant signature s'affiche sur l'erreur standard). */
    private static String[] runBoth(String... args) throws IOException, InterruptedException {
        Process p = tool(args);
        String stderr = new String(p.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        String stdout = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(p.waitFor()).as(stderr).isZero();
        return new String[] {stdout, stderr};
    }

    /** Sortie standard de l'outil réel lancé sous un umask donné : les droits de la clé n'en dépendent pas. */
    private static String runWithUmask(String umask, String... args) throws IOException, InterruptedException {
        Process p = tool(umask, args);
        String stderr = new String(p.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(p.waitFor()).as(stderr).isZero();
        return new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    }

    /** @param umask umask du processus (null : aucun), pour prouver que les droits à la création ne dépendent pas de lui */
    private static Process tool(String umask, String... args) throws IOException {
        assertThat(SCRIPT).exists();
        ProcessBuilder pb = new ProcessBuilder();
        if (umask == null) {
            pb.command("bash", SCRIPT.toAbsolutePath().toString());
        } else {
            pb.command("bash", "-c", "umask " + umask + "; exec \"$@\"", "bash", SCRIPT.toAbsolutePath().toString());
        }
        for (String a : args) {
            pb.command().add(a);
        }
        pb.environment().put("JAVA_HOME", System.getProperty("java.home"));
        pb.redirectErrorStream(false);
        return pb.start();
    }
}
