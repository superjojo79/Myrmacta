// Outil de signature des paquets d'overlay (issue #200, registre §197). Programme Java mono-fichier, sans dépendance :
// à lancer par scripts/overlay-sign.sh, ou directement par « java scripts/OverlaySign.java … » (JDK 17 ou plus, Ed25519 natif).
//
//   keygen <clé-privée>                 crée une paire Ed25519 : <clé-privée> (PKCS#8 base64, créée avec les droits
//                                       rw------- dès la création, jamais écrasée — même à travers un lien symbolique)
//                                       et <clé-privée>.pub (X.509 base64, le format de app.overlays.trusted-keys) ;
//                                       refuse tout chemin dont le vrai dossier est dans un dépôt git (dossier .git ou
//                                       fichier .git : dépôt, worktree, sous-module) ; n'affiche jamais la clé privée.
//                                       keygen ne connaît pas le répertoire des overlays : à l'opérateur de choisir
//                                       un endroit en dehors (la consigne, et sign la vérifie — voir ci-dessous).
//   public-key <clé-privée>             réaffiche la clé publique (contenu du fichier .pub)
//   sign <clé-privée> <dossier-overlay>  vérifie l'empreinte du module puis écrit overlay.sig (64 octets) :
//                                       signature Ed25519 de "myrmacta-overlay-v1\0" + octets du manifeste.
//                                       Le paquet vient d'un tiers : liens et fichiers non réguliers refusés, taille
//                                       contrôlée avant lecture ; un échappement \\uXXXX y est refusé (un manifeste
//                                       change de sens sans changer d'octets affichés) ; overlay.sig jamais écrasé,
//                                       écrit via un fichier temporaire du dossier puis déplacement atomique, en
//                                       lecture seule pour l'instance (rw-r--r-- sous POSIX). La clé est refusée si son
//                                       chemin réel est dans le dossier du paquet ou dans son parent (le répertoire
//                                       des overlays). Avant de signer, un résumé (id, version, signataire,
//                                       empreinte, plafonds demandés) s'affiche sur l'erreur standard, nettoyé de
//                                       tout caractère de contrôle ou de format (bidi inclus) et borné en longueur.
//
// La clé privée reste hors du serveur Myrmacta : l'outil ne lit ni n'écrit jamais la configuration de l'instance.
// Sous Windows, lancer dans Git Bash ou WSL ; en direct, restreindre le fichier de clé avec icacls (pas de droits POSIX).
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;
import java.util.HexFormat;

public class OverlaySign {

    /** Séparation de domaine : la signature d'un manifeste ne peut pas être celle d'un autre message de la même clé. */
    private static final byte[] DOMAIN = "myrmacta-overlay-v1\0".getBytes(StandardCharsets.UTF_8);

    private static final long MAX_MANIFEST_BYTES = 16 * 1024;
    private static final long MAX_WASM_BYTES = 32L * 1024 * 1024;

    public static void main(String[] args) {
        // sorties en UTF-8 quelle que soit la locale (console Windows incluse)
        System.setOut(new java.io.PrintStream(new java.io.FileOutputStream(java.io.FileDescriptor.out), true, StandardCharsets.UTF_8));
        System.setErr(new java.io.PrintStream(new java.io.FileOutputStream(java.io.FileDescriptor.err), true, StandardCharsets.UTF_8));
        try {
            if (args.length == 2 && args[0].equals("keygen")) {
                keygen(Path.of(args[1]));
            } else if (args.length == 2 && args[0].equals("public-key")) {
                System.out.println(Files.readString(publicKeyFile(Path.of(args[1])), StandardCharsets.UTF_8).strip());
            } else if (args.length == 3 && args[0].equals("sign")) {
                sign(Path.of(args[1]), Path.of(args[2]));
            } else {
                usage();
            }
        } catch (Failure e) {
            System.err.println("Erreur : " + e.getMessage());
            System.exit(1);
        } catch (IOException e) {
            System.err.println("Erreur : lecture impossible (" + e.getMessage() + ")");
            System.exit(1);
        }
    }

    private static void usage() {
        System.err.println("Usage : keygen <clé-privée> | public-key <clé-privée> | sign <clé-privée> <dossier-overlay>");
        System.exit(2);
    }

    private static void keygen(Path keyFile) {
        Path target = keyFile.toAbsolutePath().normalize();
        Path pub = publicKeyFile(target);
        if (exists(target) || exists(pub)) {
            throw new Failure("la clé existe déjà (" + target + ") : jamais écrasée ; pour en changer, rotation (docs/guides/DEPLOIEMENT.md)");
        }
        KeyPair pair;
        try {
            pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
            Path parent = target.getParent();
            if (parent == null) {
                throw new Failure("chemin de clé invalide : " + target);
            }
            Files.createDirectories(parent);
            // le vrai chemin du dossier : un lien peut y mener depuis comme vers un dépôt git
            if (insideGitWorkTree(parent.toRealPath())) {
                throw new Failure("la clé privée ne va jamais dans le dépôt (" + target + ")");
            }
        } catch (IOException | GeneralSecurityException e) {
            throw new Failure("création impossible : " + e.getMessage());
        }
        // création atomique, droits 0600 dès la création : le fichier n'est lisible par personne d'autre, même un
        // instant, quel que soit l'umask ; un lien symbolique déjà présent fait échouer la création, jamais suivre
        writeFileNew(target, Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded()) + "\n");
        writeFileNew(pub, Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()) + "\n");
        // la clé publique seule est affichée, au format de app.overlays.trusted-keys[].public-key (X.509, base64)
        System.out.println(Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()));
        System.err.println("Clé privée : " + target + " (droits restreints) ; clé publique : " + pub);
    }

    /** Crée le fichier (jamais en suivant un lien, jamais en écrasant) puis y écrit le contenu. */
    private static void writeFileNew(Path file, String content) {
        try {
            try {
                Files.createFile(file, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            } catch (UnsupportedOperationException e) {
                // système sans droits POSIX (Windows) : restreindre le fichier de clé à la main (icacls)
                Files.createFile(file);
                System.err.println("Système sans droits POSIX : restreindre l'accès au fichier à la main.");
            }
            Files.write(file, content.getBytes(StandardCharsets.UTF_8));
        } catch (FileAlreadyExistsException e) {
            throw new Failure("la clé existe déjà (" + file + ") : jamais écrasée ; pour en changer, rotation (docs/guides/DEPLOIEMENT.md)");
        } catch (IOException e) {
            throw new Failure("création impossible : " + e.getMessage());
        }
    }

    private static void sign(Path keyFile, Path overlayDir) {
        Path dir = overlayDir.toAbsolutePath().normalize();
        if (!Files.isDirectory(dir)) {
            throw new Failure("dossier d'overlay introuvable : " + dir);
        }
        Path sig = dir.resolve("overlay.sig");
        if (exists(sig)) {
            throw new Failure("overlay.sig existe déjà (" + sig + ") : jamais écrasé ; pour re-signer, supprimer l'ancien");
        }
        Path key = keyFile.toAbsolutePath().normalize();
        Path realKey;
        Path realDir;
        try {
            realKey = key.toRealPath();
            realDir = dir.toRealPath();
        } catch (IOException e) {
            throw new Failure("lecture impossible : " + e.getMessage());
        }
        // chemins réels comparés : la clé ne va ni dans le dossier du paquet, ni dans son parent (le répertoire des overlays)
        Path overlays = realDir.getParent();
        if (realKey.startsWith(realDir) || (overlays != null && realKey.startsWith(overlays))) {
            throw new Failure("la clé privée ne va jamais dans le répertoire des overlays (ni dans le dossier du paquet)");
        }
        PrivateKey privateKey = loadPrivateKey(realKey);
        byte[] manifest = read(dir.resolve("overlay.json"), MAX_MANIFEST_BYTES);
        // un échappement \\uXXXX change le sens du manifeste sans changer les octets affichés : jamais signé
        if (java.util.regex.Pattern.compile("\\\\u[0-9a-fA-F]{4}")
                .matcher(new String(manifest, StandardCharsets.UTF_8)).find()) {
            throw new Failure("le manifeste contient un échappement \\uXXXX (par ex. \"limit\\u0073\") : "
                    + "refusé, car un champ ainsi écrit change de sens sans changer d'octets affichés ; "
                    + "réécrire le manifeste en UTF-8 brut, sans échappement");
        }
        byte[] wasm = read(dir.resolve("overlay.wasm"), MAX_WASM_BYTES);
        String expected = manifestSha256(manifest);
        if (expected == null) {
            throw new Failure("le manifeste n'a pas de wasmSha256 lisible");
        }
        String actual = sha256(wasm);
        if (!expected.equals(actual)) {
            throw new Failure("l'empreinte du module ne correspond pas au manifeste (attendu " + expected + ", calculé " + actual + ")");
        }
        // résumé pour l'opérateur avant de signer : valeurs nettoyées des caractères de contrôle, bornées
        System.err.println("Paquet : id=" + field(manifest, "id") + ", version=" + field(manifest, "version")
                + ", signataire=" + field(manifest, "signer"));
        System.err.println("Module : overlay.wasm, " + wasm.length + " octets, sha256=" + actual);
        System.err.println("Plafonds demandés : " + limits(manifest));
        byte[] message = new byte[DOMAIN.length + manifest.length];
        System.arraycopy(DOMAIN, 0, message, 0, DOMAIN.length);
        System.arraycopy(manifest, 0, message, DOMAIN.length, manifest.length);
        byte[] signature;
        try {
            Signature s = Signature.getInstance("Ed25519");
            s.initSign(privateKey);
            s.update(message);
            signature = s.sign();
        } catch (GeneralSecurityException e) {
            throw new Failure("signature impossible : " + e.getMessage());
        }
        try {
            // fichier temporaire du même dossier, puis déplacement atomique : un overlay.sig déjà présent n'est
            // jamais écrit à travers un lien ni vu à moitié écrit
            Path tmp = Files.createTempFile(dir, ".overlay-sig-", ".tmp");
            try {
                Files.write(tmp, signature);
                // lisible par l'instance (donnée publique) : rw-r--r--, posé avant le déplacement pour que le
                // fichier final ne soit jamais vu avec les droits du temporaire
                try {
                    Files.setPosixFilePermissions(tmp, PosixFilePermissions.fromString("rw-r--r--"));
                } catch (UnsupportedOperationException e) {
                    // système sans droits POSIX (Windows) : rien à régler
                }
                try {
                    Files.move(tmp, sig, StandardCopyOption.ATOMIC_MOVE);
                } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                    Files.move(tmp, sig);
                }
            } finally {
                Files.deleteIfExists(tmp);
            }
        } catch (IOException e) {
            throw new Failure("écriture de overlay.sig impossible : " + e.getMessage());
        }
        System.err.println("overlay.sig écrit (" + signature.length + " octets) ; paquet complet : overlay.json, overlay.wasm, overlay.sig");
    }

    private static PrivateKey loadPrivateKey(Path keyFile) {
        byte[] encoded;
        try {
            encoded = Base64.getDecoder().decode(Files.readString(keyFile, StandardCharsets.UTF_8).strip());
            return KeyFactory.getInstance("Ed25519").generatePrivate(new PKCS8EncodedKeySpec(encoded));
        } catch (IOException e) {
            throw new Failure("lecture de la clé impossible : " + keyFile.toAbsolutePath().normalize());
        } catch (IllegalArgumentException | GeneralSecurityException e) {
            throw new Failure("la clé n'est pas une clé privée Ed25519 en PKCS#8 base64 : " + keyFile.toAbsolutePath().normalize());
        }
    }

    private static Path publicKeyFile(Path keyFile) {
        return keyFile.toAbsolutePath().normalize().resolveSibling(keyFile.getFileName() + ".pub");
    }

    /** Existence sans suivre les liens : un lien symbolique pendant compte pour un fichier existant. */
    private static boolean exists(Path file) {
        return Files.exists(file, LinkOption.NOFOLLOW_LINKS);
    }

    /**
     * Lecture d'un fichier du paquet : un paquet vient d'un tiers — pas de lien ni de fichier spécial (le lien serait
     * suivi), et la taille est contrôlée avant de lire quoi que ce soit en mémoire.
     */
    private static byte[] read(Path file, long max) {
        BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (IOException e) {
            throw new Failure("lecture impossible : " + file.getFileName());
        }
        if (!attributes.isRegularFile()) {
            throw new Failure(file.getFileName() + " n'est pas un fichier régulier (lien symbolique ou fichier spécial refusé)");
        }
        if (attributes.size() == 0 || attributes.size() > max) {
            throw new Failure("taille invalide de " + file.getFileName() + " (entre 1 et " + max + " octets attendus)");
        }
        try {
            return Files.readAllBytes(file);
        } catch (IOException e) {
            throw new Failure("lecture impossible : " + file.getFileName());
        }
    }

    private static boolean insideGitWorkTree(Path directory) {
        for (Path dir = directory; dir != null; dir = dir.getParent()) {
            // un worktree ou un sous-module porte un fichier .git, pas un dossier : les deux font un dépôt
            if (Files.exists(dir.resolve(".git"), LinkOption.NOFOLLOW_LINKS)) {
                return true;
            }
        }
        return false;
    }

    private static String manifestSha256(byte[] manifest) {
        var matcher =
                java.util.regex.Pattern.compile("\"wasmSha256\"\\s*:\\s*\"([0-9a-f]{64})\"").matcher(new String(manifest, StandardCharsets.UTF_8));
        return matcher.find() ? matcher.group(1) : null;
    }

    /** Valeur d'un champ texte du manifeste, nettoyée des caractères de contrôle et bornée. */
    private static String field(byte[] manifest, String name) {
        var matcher = java.util.regex.Pattern.compile("\"" + name + "\"\\s*:\\s*\"([^\"]*)\"")
                .matcher(new String(manifest, StandardCharsets.UTF_8));
        return matcher.find() ? clean(matcher.group(1)) : "?";
    }

    /** Bloc limits du manifeste s'il existe (objet plat), nettoyé et borné ; sinon l'indique. */
    private static String limits(byte[] manifest) {
        var matcher = java.util.regex.Pattern.compile("\"limits\"\\s*:\\s*(\\{[^{}]*\\})")
                .matcher(new String(manifest, StandardCharsets.UTF_8));
        return matcher.find() ? clean(matcher.group(1)) : "absents du manifeste (plafonds par défaut de l'instance)";
    }

    /** Un manifeste hostile n'imprime rien d'inattendu : pas de caractères de contrôle ni de format (bidi inclus),
     *  longueur bornée. \p{Cntrl} seul serait incomplet : U+202E (bidi) et U+009B (C1) ne sont pas ASCII. */
    private static String clean(String value) {
        String cleaned = value.replaceAll("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]", "");
        return cleaned.length() > 300 ? cleaned.substring(0, 300) + "…" : cleaned;
    }

    private static String sha256(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (GeneralSecurityException e) {
            throw new Failure("SHA-256 indisponible");
        }
    }

    private static final class Failure extends RuntimeException {
        Failure(String message) {
            super(message);
        }
    }
}
