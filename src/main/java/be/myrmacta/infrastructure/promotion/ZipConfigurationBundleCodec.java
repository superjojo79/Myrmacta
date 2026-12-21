package be.myrmacta.infrastructure.promotion;

import be.myrmacta.domain.promotion.model.ArtifactType;
import be.myrmacta.domain.promotion.model.BundleEntry;
import be.myrmacta.domain.promotion.model.ConfigurationBundle;
import be.myrmacta.domain.promotion.model.InvalidBundleException;
import be.myrmacta.domain.promotion.model.OverlayRequirement;
import be.myrmacta.domain.promotion.model.UiAppFiles;
import be.myrmacta.domain.promotion.model.doc.ConfigDocs.UiAppDoc;
import be.myrmacta.domain.promotion.port.out.ConfigurationBundleCodec;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * TODO §83 (D4, D-PROMO-FORMAT) — archive ZIP : {@code manifest.json} (version du format, source, somme SHA-256 de chaque fichier)
 * et un fichier par artefact. L'écriture est déterministe (ordre fixe, horodatages constants) ; la lecture est défensive : chemins
 * hors périmètre refusés, fichier non déclaré ou somme incorrecte refusés, tailles bornées (archive piégée), format inconnu refusé.
 *
 * <p>La somme garantit l'intégrité, pas l'authenticité : le bundle n'est pas signé (à transporter par un canal de confiance).
 */
public final class ZipConfigurationBundleCodec implements ConfigurationBundleCodec {

    static final String MANIFEST = "manifest.json";
    /** Répertoire de l'interface applicative dans l'archive : l'arborescence y est conservée, fichier par fichier. */
    static final String UI_DIR = "ui/";
    /** Clé et chemin des bundles d'avant les interfaces multiples : une seule interface, à plat sous {@code ui/}. */
    static final String LEGACY_UI_KEY = "app";
    private final JsonArtifactCodec artifactCodec = new JsonArtifactCodec();
    private static final long FIXED_TIME = 946684800000L; // 2000-01-01T00:00:00Z : archive reproductible
    /** Artefacts, plus les fichiers de l'interface (un artefact, mais jusqu'à {@code UiAppFiles.MAX_FILES} entrées d'archive), plus le manifeste. */
    private static final long MAX_ARCHIVE_ENTRIES = ConfigurationBundle.MAX_ENTRIES + (long) UiAppFiles.MAX_FILES * UiAppFiles.MAX_APPS + 1;

    private final ObjectMapper mapper = JsonMapper.builder()
            .enable(tools.jackson.databind.SerializationFeature.INDENT_OUTPUT)
            .enable(tools.jackson.databind.SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
            .build();

    @Override
    public byte[] write(ConfigurationBundle bundle) {
        List<BundleEntry> entries = bundle.entries().stream()
                .sorted(Comparator.comparing((BundleEntry e) -> e.type().ordinal()).thenComparing(BundleEntry::key))
                .toList();
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("formatVersion", bundle.formatVersion());
        manifest.put("generatedAt", bundle.generatedAt().toString());
        manifest.put("sourceLabel", bundle.sourceLabel());
        manifest.put("appVersion", bundle.appVersion());
        List<Map<String, Object>> artifacts = new ArrayList<>();
        for (BundleEntry e : entries) {
            Map<String, Object> a = new LinkedHashMap<>();
            a.put("type", e.type().name());
            a.put("key", e.key());
            a.put("path", e.type() == ArtifactType.UI_APP ? uiDir(e.key()) : e.type().path(e.key()));
            a.put("sha256", e.type() == ArtifactType.UI_APP ? UiAppFiles.fingerprint(uiFiles(e)) : e.sha256());
            if (e.type() == ArtifactType.UI_APP) {
                a.put("files", uiFiles(e).entrySet().stream()
                        .map(f -> Map.of("path", uiDir(e.key()) + f.getKey(), "sha256", BundleEntry.sha256(utf8(f.getValue()))))
                        .toList());
            }
            artifacts.add(a);
        }
        manifest.put("artifacts", artifacts);
        if (!bundle.requiredOverlays().isEmpty()) {
            manifest.put("requires", Map.of("overlays", bundle.requiredOverlays().stream()
                    .sorted(Comparator.comparing(OverlayRequirement::id))
                    .map(r -> Map.of("id", r.id(), "version", r.range())).toList()));
        }
        try (ByteArrayOutputStream out = new ByteArrayOutputStream();
                ZipOutputStream zip = new ZipOutputStream(out, StandardCharsets.UTF_8)) {
            put(zip, MANIFEST, (mapper.writeValueAsString(manifest) + "\n").getBytes(StandardCharsets.UTF_8));
            for (BundleEntry e : entries) {
                if (e.type() == ArtifactType.UI_APP) {
                    for (Map.Entry<String, String> f : uiFiles(e).entrySet()) {
                        put(zip, uiDir(e.key()) + f.getKey(), utf8(f.getValue()));
                    }
                } else {
                    put(zip, e.type().path(e.key()), e.content());
                }
            }
            zip.finish();
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("cannot write the bundle", e);
        }
    }

    /** Répertoire d'une interface dans l'archive : {@code ui/<id>/}. */
    private static String uiDir(String appId) {
        return UI_DIR + appId + "/";
    }

    /** Les fichiers de l'interface d'une entrée {@code UI_APP} (clé = identifiant d'interface). */
    private Map<String, String> uiFiles(BundleEntry entry) {
        if (!UiAppFiles.isValidId(entry.key())) {
            throw new InvalidBundleException("the interface artifact key must be an interface identifier");
        }
        return artifactCodec.decode(entry.content(), UiAppDoc.class).files();
    }

    private static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static String strictUtf8(byte[] bytes, String path) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(bytes)).toString();
        } catch (java.nio.charset.CharacterCodingException e) {
            throw new InvalidBundleException("interface file is not valid UTF-8: " + path);
        }
    }

    private static void put(ZipOutputStream zip, String path, byte[] content) throws IOException {
        ZipEntry entry = new ZipEntry(path);
        entry.setTime(FIXED_TIME);
        zip.putNextEntry(entry);
        zip.write(content);
        zip.closeEntry();
    }

    @Override
    public ConfigurationBundle read(byte[] archive) {
        if (archive == null || archive.length == 0) {
            throw new InvalidBundleException("the bundle is empty");
        }
        Map<String, byte[]> files = new HashMap<>();
        long total = 0;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(archive), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            long seen = 0;
            while ((entry = zip.getNextEntry()) != null) {
                if (++seen > MAX_ARCHIVE_ENTRIES) {
                    throw new InvalidBundleException("the archive holds too many files");
                }
                String name = entry.getName();
                if (entry.isDirectory()) {
                    continue;
                }
                if (files.containsKey(name)) {
                    throw new InvalidBundleException("duplicate file in the archive: " + name);
                }
                byte[] content = readBounded(zip, name);
                total += content.length;
                if (total > ConfigurationBundle.MAX_TOTAL_BYTES) {
                    throw new InvalidBundleException("the archive expands beyond " + ConfigurationBundle.MAX_TOTAL_BYTES + " bytes");
                }
                files.put(name, content);
            }
        } catch (IOException | IllegalArgumentException e) {
            if (e instanceof InvalidBundleException invalid) {
                throw invalid;
            }
            throw new InvalidBundleException("the file is not a readable bundle archive", e);
        }
        byte[] manifestBytes = files.remove(MANIFEST);
        if (manifestBytes == null) {
            throw new InvalidBundleException("the archive has no " + MANIFEST);
        }
        JsonNode manifest;
        try {
            manifest = mapper.readTree(new String(manifestBytes, StandardCharsets.UTF_8));
        } catch (RuntimeException e) {
            throw new InvalidBundleException(MANIFEST + " is not valid JSON", e);
        }
        if (!manifest.isObject() || !manifest.path("formatVersion").isInt()) {
            throw new InvalidBundleException(MANIFEST + " has no formatVersion");
        }
        int formatVersion = manifest.get("formatVersion").asInt();
        // TODO §117 (D-PROMO-FORMAT2) — le format d'abord : un bundle trop récent est refusé pour ce motif, pas pour un type inconnu
        ConfigurationBundle.requireReadable(formatVersion);
        JsonNode artifacts = manifest.path("artifacts");
        if (!artifacts.isArray()) {
            throw new InvalidBundleException(MANIFEST + " lists no artifacts");
        }
        List<BundleEntry> entries = new ArrayList<>();
        Set<String> declaredPaths = new HashSet<>();
        long listedInterfaces = 0;
        for (JsonNode a : artifacts) {
            if ("UI_APP".equals(a.path("type").asString(""))) {
                listedInterfaces++;
            }
        }
        if (listedInterfaces > UiAppFiles.MAX_APPS) {
            throw new InvalidBundleException("a bundle holds at most " + UiAppFiles.MAX_APPS + " interfaces");
        }
        for (JsonNode a : artifacts) {
            ArtifactType type;
            try {
                type = ArtifactType.valueOf(a.path("type").asString(""));
            } catch (IllegalArgumentException e) {
                throw new InvalidBundleException("unknown artifact type in the manifest: " + a.path("type").asString(""));
            }
            String key = a.path("key").asString("");
            String path = a.path("path").asString("");
            if (type == ArtifactType.UI_APP) {
                entries.add(readUi(a, key, path, files, declaredPaths));
                continue;
            }
            // Le chemin est RECALCULÉ depuis (type, clé) : un chemin du manifeste différent est refusé, jamais suivi.
            BundleEntry probe = new BundleEntry(type, key, new byte[0]);
            if (!path.equals(type.path(probe.key()))) {
                throw new InvalidBundleException("manifest path '" + path + "' does not match " + type + " '" + key + "'");
            }
            byte[] content = files.get(path);
            if (content == null) {
                throw new InvalidBundleException("file listed in the manifest is missing: " + path);
            }
            if (!BundleEntry.sha256(content).equals(a.path("sha256").asString(""))) {
                throw new InvalidBundleException("checksum mismatch for " + path + ": the file was altered");
            }
            if (!declaredPaths.add(path)) {
                throw new InvalidBundleException("artifact listed twice in the manifest: " + path);
            }
            entries.add(new BundleEntry(type, key, content));
        }
        if (!declaredPaths.containsAll(files.keySet())) {
            Set<String> extra = new HashSet<>(files.keySet());
            extra.removeAll(declaredPaths);
            throw new InvalidBundleException("files not declared in the manifest: " + extra);
        }
        Instant generatedAt;
        try {
            generatedAt = Instant.parse(manifest.path("generatedAt").asString(""));
        } catch (RuntimeException e) {
            throw new InvalidBundleException(MANIFEST + " has no valid generatedAt");
        }
        return new ConfigurationBundle(formatVersion, generatedAt, manifest.path("sourceLabel").asString(""),
                manifest.path("appVersion").asString(""), entries, readRequiredOverlays(manifest.path("requires")));
    }

    /** {@code requires.overlays} : une liste d'objets {@code {id, version}} et rien d'autre ; toute autre forme est refusée, jamais ignorée. */
    private static List<OverlayRequirement> readRequiredOverlays(JsonNode requires) {
        if (requires.isMissingNode()) {
            return List.of();
        }
        if (!requires.isObject() || requires.size() != 1 || !requires.has("overlays")) {
            throw new InvalidBundleException(MANIFEST + ": 'requires' holds only 'overlays'");
        }
        JsonNode list = requires.get("overlays");
        if (!list.isArray() || list.size() > OverlayRequirement.MAX_PER_BUNDLE) {
            throw new InvalidBundleException(MANIFEST + ": 'requires.overlays' must be a list of at most "
                    + OverlayRequirement.MAX_PER_BUNDLE + " entries");
        }
        List<OverlayRequirement> result = new ArrayList<>();
        for (JsonNode item : list) {
            if (!item.isObject() || item.size() != 2 || !item.path("id").isString() || !item.path("version").isString()) {
                throw new InvalidBundleException(MANIFEST + ": each required overlay is {id, version} (two strings)");
            }
            result.add(new OverlayRequirement(item.get("id").asString(), item.get("version").asString()));
        }
        return result;
    }

    /** Rassemble l'arborescence {@code ui/} : chaque fichier est listé, présent et de somme exacte ; le document est recalculé et recomparé. */
    private BundleEntry readUi(JsonNode a, String key, String path, Map<String, byte[]> files, Set<String> declaredPaths) {
        // Ancien bundle (une interface à plat sous ui/, clé « app ») : relu, puis rangé sous l'identifiant que déclare son app.yaml.
        boolean legacy = LEGACY_UI_KEY.equals(key) && UI_DIR.equals(path);
        String dir = legacy ? UI_DIR : uiDir(key);
        if (!legacy && (!UiAppFiles.isValidId(key) || !dir.equals(path))) {
            throw new InvalidBundleException("manifest path '" + path + "' does not match " + ArtifactType.UI_APP + " '" + key + "'");
        }
        JsonNode listed = a.path("files");
        if (!listed.isArray() || listed.isEmpty()) {
            throw new InvalidBundleException("the interface lists no files");
        }
        if (listed.size() > UiAppFiles.MAX_FILES) {
            throw new InvalidBundleException("an interface holds at most " + UiAppFiles.MAX_FILES + " files");
        }
        Map<String, String> texts = new java.util.TreeMap<>();
        for (JsonNode f : listed) {
            String filePath = f.path("path").asString("");
            if (!filePath.startsWith(dir)) {
                throw new InvalidBundleException("interface file outside " + dir + ": " + filePath);
            }
            String relative = filePath.substring(dir.length());
            UiAppFiles.requireSafePath(relative);
            byte[] content = files.get(filePath);
            if (content == null) {
                throw new InvalidBundleException("file listed in the manifest is missing: " + filePath);
            }
            if (!BundleEntry.sha256(content).equals(f.path("sha256").asString(""))) {
                throw new InvalidBundleException("checksum mismatch for " + filePath + ": the file was altered");
            }
            if (!declaredPaths.add(filePath)) {
                throw new InvalidBundleException("artifact listed twice in the manifest: " + filePath);
            }
            texts.put(relative, strictUtf8(content, filePath));
        }
        // L'empreinte de l'interface se recalcule depuis les fichiers (chemins et octets), pas depuis un encodage JSON.
        if (!UiAppFiles.fingerprint(texts).equals(a.path("sha256").asString(""))) {
            throw new InvalidBundleException("checksum mismatch for the interface: the files were altered");
        }
        String appId = key;
        if (legacy) {
            appId = UiAppFiles.declaredId(texts).orElseThrow(
                    () -> new InvalidBundleException("the interface declares no valid id in app.yaml"));
        }
        return new BundleEntry(ArtifactType.UI_APP, appId, artifactCodec.encode(new UiAppDoc(texts)));
    }

    private static byte[] readBounded(InputStream in, String name) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = in.read(buffer)) != -1) {
            out.write(buffer, 0, read);
            if (out.size() > ConfigurationBundle.MAX_ENTRY_BYTES) {
                throw new InvalidBundleException("file " + name + " exceeds " + ConfigurationBundle.MAX_ENTRY_BYTES + " bytes");
            }
        }
        return out.toByteArray();
    }
}
