package be.myrmacta.infrastructure.overlay;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * TODO §163 (D-OVERLAY-PACKAGE) — installe au démarrage les overlays d'un répertoire d'administration :
 * {@code <répertoire>/<id>/overlay.json}, {@code overlay.wasm}, {@code overlay.sig}. Le nom du dossier doit être
 * l'identifiant du manifeste. Les liens symboliques ne sont pas suivis, la taille d'un fichier est contrôlée avant sa
 * lecture, et un paquet refusé ne bloque ni les autres ni le démarrage (il est journalisé par son nom de dossier et son
 * code, jamais par son contenu). Un overlay non chargé fait échouer à l'import les flavors qui en dépendent.
 */
public final class OverlayDirectoryLoader {

    private static final Logger log = LoggerFactory.getLogger(OverlayDirectoryLoader.class);

    /** Résultat d'un chargement : identifiants installés, et dossiers refusés avec leur code. */
    public record Report(List<String> loaded, Map<String, String> rejected) {}

    private final OverlayPackageVerifier verifier;
    private final ChicoryOverlayRuntime runtime;
    private final int maxModuleBytes;

    public OverlayDirectoryLoader(OverlayPackageVerifier verifier, ChicoryOverlayRuntime runtime, int maxModuleBytes) {
        this.verifier = verifier;
        this.runtime = runtime;
        this.maxModuleBytes = maxModuleBytes;
    }

    public Report loadAll(Path root) {
        List<String> loaded = new ArrayList<>();
        Map<String, String> rejected = new TreeMap<>();
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            return new Report(loaded, rejected);
        }
        List<Path> entries;
        try (var stream = Files.list(root)) {
            entries = stream.sorted().toList();
        } catch (IOException e) {
            log.warn("Overlays : répertoire illisible");
            return new Report(loaded, rejected);
        }
        for (Path dir : entries) {
            if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }
            String name = dir.getFileName().toString();
            try {
                OverlayPackage pkg = new OverlayPackage(
                        read(dir.resolve("overlay.json"), OverlayPackageVerifier.MAX_MANIFEST_BYTES),
                        read(dir.resolve("overlay.wasm"), maxModuleBytes),
                        read(dir.resolve("overlay.sig"), 64));
                VerifiedOverlay verified = verifier.verify(pkg);
                if (!verified.manifest().id().equals(name)) {
                    throw new Failure("DIRECTORY_NAME_MISMATCH");
                }
                runtime.load(verified);
                loaded.add(name);
            } catch (Failure f) {
                reject(rejected, name, f.code);
            } catch (OverlayPackageVerifier.Rejection r) {
                reject(rejected, name, r.code().name());
            } catch (ChicoryOverlayRuntime.ModuleRejection r) {
                reject(rejected, name, r.code().name());
            }
        }
        return new Report(loaded, rejected);
    }

    private static void reject(Map<String, String> rejected, String name, String code) {
        rejected.put(name, code);
        log.warn("Overlay refusé : dossier={} code={}", safeForLog(name), code);
    }

    /** Un nom de dossier vient du système de fichiers : ses caractères de contrôle ne doivent pas fabriquer de fausses lignes de journal. */
    static String safeForLog(String name) {
        String cleaned = name.replaceAll("\\p{Cntrl}", "?");
        return cleaned.length() > 80 ? cleaned.substring(0, 80) + "…" : cleaned;
    }

    private static byte[] read(Path file, int maxBytes) {
        try {
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                throw new Failure("FILE_MISSING");
            }
            if (Files.size(file) > maxBytes) {
                throw new Failure("FILE_TOO_LARGE");
            }
            return Files.readAllBytes(file);
        } catch (IOException e) {
            throw new Failure("FILE_UNREADABLE");
        }
    }

    private static final class Failure extends RuntimeException {
        private final String code;

        Failure(String code) {
            super(code, null, false, false);
            this.code = code;
        }
    }
}
