package be.myrmacta.infrastructure.overlay;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.function.Predicate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * TODO §163 (D-OVERLAY-PACKAGE) — installe au démarrage les overlays d'un répertoire d'administration :
 * {@code <répertoire>/<id>/overlay.json}, {@code overlay.wasm}, {@code overlay.sig}. Le nom du dossier doit être
 * l'identifiant du manifeste. La racine peut être un lien (montage de configuration), mais ni les dossiers ni les fichiers
 * d'un paquet ; la lecture d'un fichier est bornée, et un paquet refusé ne bloque ni les autres ni le démarrage (il est journalisé par son nom de dossier et son
 * code, jamais par son contenu). Un overlay non chargé fait échouer à l'import les flavors qui en dépendent.
 */
public final class OverlayDirectoryLoader {

    private static final Logger log = LoggerFactory.getLogger(OverlayDirectoryLoader.class);

    /** Résultat d'un chargement : identifiants installés, et dossiers refusés avec leur code. */
    public record Report(List<String> loaded, List<String> unchanged, Map<String, String> rejected, boolean complete) {
    }

    private final OverlayPackageVerifier verifier;
    private final Consumer<VerifiedOverlay> installer;
    private final int maxModuleBytes;
    private final Predicate<VerifiedOverlay> alreadyInstalled;

    /** @param installer reçoit chaque paquet vérifié ; typiquement {@code ChicoryOverlayRuntime::load} */
    public OverlayDirectoryLoader(OverlayPackageVerifier verifier, Consumer<VerifiedOverlay> installer, int maxModuleBytes) {
        this(verifier, installer, maxModuleBytes, v -> false);
    }

    /**
     * @param alreadyInstalled vrai si un overlay identique (même manifeste, donc même module) est déjà chargé : il est alors
     *     rapporté « inchangé » et non rechargé ; un overlay de même identifiant mais différent reste refusé ({@code ALREADY_LOADED})
     */
    public OverlayDirectoryLoader(
            OverlayPackageVerifier verifier, Consumer<VerifiedOverlay> installer, int maxModuleBytes, Predicate<VerifiedOverlay> alreadyInstalled) {
        this.verifier = verifier;
        this.installer = installer;
        this.maxModuleBytes = maxModuleBytes;
        this.alreadyInstalled = alreadyInstalled;
    }

    public Report loadAll(Path root) {
        List<String> loaded = new ArrayList<>();
        List<String> unchanged = new ArrayList<>();
        Map<String, String> rejected = new TreeMap<>();
        // La racine peut être un lien (montage Kubernetes) : on la suit ; les dossiers et fichiers de paquet, non.
        if (!Files.isDirectory(root)) {
            return new Report(loaded, unchanged, rejected, false);
        }
        List<Path> entries;
        try (var stream = Files.list(root)) {
            entries = stream.sorted().toList();
        } catch (IOException e) {
            log.warn("Overlays : répertoire illisible");
            return new Report(loaded, unchanged, rejected, false);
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
                if (alreadyInstalled.test(verified)) {
                    unchanged.add(name);
                    continue;
                }
                installer.accept(verified);
                loaded.add(name);
            } catch (Failure f) {
                reject(rejected, name, f.code);
            } catch (OverlayPackageVerifier.Rejection r) {
                reject(rejected, name, r.code().name());
            } catch (ChicoryOverlayRuntime.ModuleRejection r) {
                reject(rejected, name, r.code().name());
            } catch (RuntimeException | LinkageError | StackOverflowError e) {
                // Aucun paquet, même signé, ne doit pouvoir faire échouer le démarrage de l'instance.
                reject(rejected, name, "LOAD_FAILED");
            }
        }
        return new Report(loaded, unchanged, rejected, true);
    }

    private static void reject(Map<String, String> rejected, String name, String code) {
        rejected.put(name, code);
        log.warn("Overlay refusé : dossier={} code={}", safeForLog(name), code);
    }

    /** Un nom de dossier vient du système de fichiers : ses caractères de contrôle ne doivent pas fabriquer de fausses lignes de journal. */
    static String safeForLog(String name) {
        String cleaned = name.replaceAll("[\\p{C}\\p{Zl}\\p{Zp}]", "?");
        return cleaned.length() > 80 ? cleaned.substring(0, 80) + "…" : cleaned;
    }

    private static byte[] read(Path file, int maxBytes) {
        try {
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                throw new Failure("FILE_MISSING");
            }
            // lecture bornée : un fichier qui grossit entre un contrôle de taille et la lecture ne peut pas dépasser la borne
            try (var in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                byte[] data = in.readNBytes(maxBytes + 1);
                if (data.length > maxBytes) {
                    throw new Failure("FILE_TOO_LARGE");
                }
                return data;
            }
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
