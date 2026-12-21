package be.myrmacta.infrastructure.promotion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.domain.promotion.model.ArtifactType;
import be.myrmacta.domain.promotion.model.BundleEntry;
import be.myrmacta.domain.promotion.model.ConfigurationBundle;
import be.myrmacta.domain.promotion.model.InvalidBundleException;
import be.myrmacta.domain.promotion.model.doc.ConfigDocs.DossierTypeDoc;
import be.myrmacta.domain.promotion.model.doc.ConfigDocs.UiAppDoc;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;

/** TODO §83 (D4) — l'archive : écriture déterministe, lecture défensive (altération, chemins, tailles, format). */
class ConfigurationBundleCodecTest {

    private final ZipConfigurationBundleCodec zip = new ZipConfigurationBundleCodec();
    private final JsonArtifactCodec json = new JsonArtifactCodec();

    private ConfigurationBundle sample() {
        return new ConfigurationBundle(1, Instant.parse("2026-10-01T10:00:00Z"), "recette", "0.1", List.of(
                new BundleEntry(ArtifactType.DOSSIER_TYPE, "T1", json.encode(new DossierTypeDoc("T1", "L", "wf", true, false,
                        List.of(), null, false, null, List.of()))),
                new BundleEntry(ArtifactType.DMN, "grid", "<dmn/>".getBytes(StandardCharsets.UTF_8)),
                new BundleEntry(ArtifactType.BPMN, "flow", "<bpmn/>".getBytes(StandardCharsets.UTF_8))));
    }

    /** Fabrique une archive à la main pour tester la lecture, y compris avec des chemins hostiles. */
    private static byte[] craft(Map<String, byte[]> files) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(out)) {
            for (var f : files.entrySet()) {
                z.putNextEntry(new ZipEntry(f.getKey()));
                z.write(f.getValue());
                z.closeEntry();
            }
        }
        return out.toByteArray();
    }

    private static String manifest(String formatVersion, String artifacts) {
        return "{\"formatVersion\":" + formatVersion + ",\"generatedAt\":\"2026-10-01T10:00:00Z\",\"sourceLabel\":\"x\",\"appVersion\":\"\",\"artifacts\":"
                + artifacts + "}";
    }

    private static String artifact(String type, String key, String path, byte[] content) {
        return "{\"type\":\"" + type + "\",\"key\":\"" + key + "\",\"path\":\"" + path + "\",\"sha256\":\"" + BundleEntry.sha256(content) + "\"}";
    }

    @Test
    void aBundleRoundTripsAndTheArchiveIsDeterministic() {
        ConfigurationBundle bundle = sample();
        byte[] a = zip.write(bundle);
        byte[] b = zip.write(bundle);
        assertThat(a).as("même bundle, mêmes octets (versionnable)").isEqualTo(b);

        ConfigurationBundle read = zip.read(a);

        assertThat(read.sourceLabel()).isEqualTo("recette");
        assertThat(read.generatedAt()).isEqualTo(Instant.parse("2026-10-01T10:00:00Z"));
        assertThat(read.entries()).containsExactlyInAnyOrderElementsOf(bundle.entries());
        assertThat(read.sha256()).isEqualTo(bundle.sha256());
    }

    @Test
    void theJsonEncodingIsCanonicalAndStrict() {
        var doc = new DossierTypeDoc("T1", "L", "wf", true, false, List.of(), null, false, null, List.of());
        assertThat(json.encode(doc)).isEqualTo(json.encode(json.decode(json.encode(doc), DossierTypeDoc.class)));
        assertThat(new String(json.encode(doc), StandardCharsets.UTF_8)).endsWith("}\n");
        assertThatThrownBy(() -> json.decode("{\"code\":\"T\",\"surprise\":1}".getBytes(StandardCharsets.UTF_8), DossierTypeDoc.class))
                .isInstanceOf(InvalidBundleException.class);
        assertThatThrownBy(() -> json.decode("not json".getBytes(StandardCharsets.UTF_8), DossierTypeDoc.class))
                .isInstanceOf(InvalidBundleException.class);
    }

    @Test
    void aFileAlteredAfterExportIsDetected() throws Exception {
        byte[] original = "<dmn/>".getBytes(StandardCharsets.UTF_8);
        byte[] archive = craft(Map.of(
                "manifest.json", manifest("1", "[" + artifact("DMN", "grid", "dmn/grid.dmn", original) + "]").getBytes(StandardCharsets.UTF_8),
                "dmn/grid.dmn", "<dmn evil='1'/>".getBytes(StandardCharsets.UTF_8)));
        assertThatThrownBy(() -> zip.read(archive)).isInstanceOf(InvalidBundleException.class).hasMessageContaining("checksum");
    }

    @Test
    void hostilePathsAreNeverFollowed() throws Exception {
        byte[] content = "x".getBytes(StandardCharsets.UTF_8);
        for (String path : List.of("../evil.dmn", "/etc/passwd", "dmn/../../x.dmn", "dmn/grid.dmn/../../y")) {
            byte[] archive = craft(Map.of(
                    "manifest.json", manifest("1", "[" + artifact("DMN", "grid", path, content) + "]").getBytes(StandardCharsets.UTF_8),
                    path, content));
            assertThatThrownBy(() -> zip.read(archive)).as(path).isInstanceOf(InvalidBundleException.class);
        }
        // une clé hostile dans le manifeste
        byte[] archive = craft(Map.of(
                "manifest.json", manifest("1", "[" + artifact("DMN", "../x", "dmn/../x.dmn", content) + "]").getBytes(StandardCharsets.UTF_8)));
        assertThatThrownBy(() -> zip.read(archive)).isInstanceOf(InvalidBundleException.class);
    }

    @Test
    void anUndeclaredFileAMissingFileAndAnUnknownFormatAreRefused() throws Exception {
        byte[] content = "<dmn/>".getBytes(StandardCharsets.UTF_8);
        String listed = "[" + artifact("DMN", "grid", "dmn/grid.dmn", content) + "]";
        assertThatThrownBy(() -> zip.read(craft(Map.of("manifest.json", manifest("1", listed).getBytes(StandardCharsets.UTF_8),
                "dmn/grid.dmn", content, "dmn/smuggled.dmn", content))))
                .isInstanceOf(InvalidBundleException.class).hasMessageContaining("not declared");
        assertThatThrownBy(() -> zip.read(craft(Map.of("manifest.json", manifest("1", listed).getBytes(StandardCharsets.UTF_8)))))
                .isInstanceOf(InvalidBundleException.class).hasMessageContaining("missing");
        assertThatThrownBy(() -> zip.read(craft(Map.of("manifest.json", manifest("9", listed).getBytes(StandardCharsets.UTF_8),
                "dmn/grid.dmn", content))))
                .isInstanceOf(InvalidBundleException.class).hasMessageContaining("unsupported");
        assertThatThrownBy(() -> zip.read(craft(Map.of("dmn/grid.dmn", content)))).hasMessageContaining("manifest");
        assertThatThrownBy(() -> zip.read(craft(Map.of("manifest.json", "{ nope".getBytes(StandardCharsets.UTF_8)))))
                .isInstanceOf(InvalidBundleException.class);
    }

    @Test
    void anOversizedFileInTheArchiveIsRefusedWhileReading() throws Exception {
        byte[] big = new byte[ConfigurationBundle.MAX_ENTRY_BYTES + 1];
        byte[] archive = craft(Map.of(
                "manifest.json", manifest("1", "[" + artifact("DMN", "grid", "dmn/grid.dmn", big) + "]").getBytes(StandardCharsets.UTF_8),
                "dmn/grid.dmn", big));
        assertThatThrownBy(() -> zip.read(archive)).isInstanceOf(InvalidBundleException.class).hasMessageContaining("exceeds");
    }

    @Test
    void aDuplicateInTheManifestIsRefused() throws Exception {
        byte[] content = "<dmn/>".getBytes(StandardCharsets.UTF_8);
        String a = artifact("DMN", "grid", "dmn/grid.dmn", content);
        assertThatThrownBy(() -> zip.read(craft(Map.of("manifest.json", manifest("1", "[" + a + "," + a + "]").getBytes(StandardCharsets.UTF_8),
                "dmn/grid.dmn", content))))
                .isInstanceOf(InvalidBundleException.class);
    }

    // ---- interface applicative (UI_APP) : arborescence ui/ conservée dans l'archive ----

    private ConfigurationBundle withUi(Map<String, String> files) {
        return new ConfigurationBundle(4, Instant.parse("2026-12-12T10:00:00Z"), "recette", "0.1", List.of(
                new BundleEntry(ArtifactType.DMN, "grid", "<dmn/>".getBytes(StandardCharsets.UTF_8)),
                new BundleEntry(ArtifactType.UI_APP, "demo", json.encode(new UiAppDoc(files)))));
    }

    private static List<String> names(byte[] archive) throws IOException {
        List<String> names = new java.util.ArrayList<>();
        try (java.util.zip.ZipInputStream in = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(archive))) {
            ZipEntry e;
            while ((e = in.getNextEntry()) != null) {
                names.add(e.getName());
            }
        }
        return names;
    }

    @Test
    void theUiTreeIsKeptInTheArchiveAndRoundTrips() throws Exception {
        Map<String, String> files = Map.of("app.yaml", "id: demo\n", "screens/arrivee.yaml", "id: arrivee\n", "i18n/fr.yaml", "k: v\n");
        ConfigurationBundle bundle = withUi(files);
        byte[] archive = zip.write(bundle);
        assertThat(names(archive)).contains("ui/demo/app.yaml", "ui/demo/screens/arrivee.yaml", "ui/demo/i18n/fr.yaml").doesNotContain("ui/demo/app.json");
        assertThat(zip.read(archive)).isEqualTo(bundle);
        assertThat(zip.write(bundle)).isEqualTo(archive);
    }

    @Test
    void anAlteredUiFileIsRefused() throws Exception {
        byte[] archive = zip.write(withUi(Map.of("app.yaml", "id: demo\n")));
        Map<String, byte[]> files = new java.util.LinkedHashMap<>();
        try (java.util.zip.ZipInputStream in = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(archive))) {
            ZipEntry e;
            while ((e = in.getNextEntry()) != null) {
                files.put(e.getName(), in.readAllBytes());
            }
        }
        files.put("ui/demo/app.yaml", "id: other\n".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> zip.read(craft(files))).isInstanceOf(InvalidBundleException.class).hasMessageContaining("checksum");
        files.put("ui/demo/app.yaml", "id: demo\n".getBytes(StandardCharsets.UTF_8));
        files.put("ui/demo/extra.yaml", "x".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> zip.read(craft(files))).isInstanceOf(InvalidBundleException.class).hasMessageContaining("not declared");
        files.remove("ui/demo/extra.yaml");
        files.remove("ui/demo/app.yaml");
        assertThatThrownBy(() -> zip.read(craft(files))).isInstanceOf(InvalidBundleException.class).hasMessageContaining("missing");
    }

    @Test
    void aUiFileOutsideTheTreeOrWithAnUnsafePathIsRefused() throws Exception {
        byte[] archive = zip.write(withUi(Map.of("app.yaml", "id: demo\n")));
        String manifest = new String(unzip(archive).get("manifest.json"), StandardCharsets.UTF_8);
        Map<String, byte[]> files = unzip(archive);
        files.put("manifest.json", manifest.replace("\"ui/demo/app.yaml\"", "\"ui/demo/../evil.yaml\"").getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> zip.read(craft(files))).isInstanceOf(InvalidBundleException.class);
    }

    private static Map<String, byte[]> unzip(byte[] archive) throws IOException {
        Map<String, byte[]> files = new java.util.LinkedHashMap<>();
        try (java.util.zip.ZipInputStream in = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(archive))) {
            ZipEntry e;
            while ((e = in.getNextEntry()) != null) {
                files.put(e.getName(), in.readAllBytes());
            }
        }
        return files;
    }

    @Test
    void aFormat3BundleCannotCarryTheUiAndFormats4And5AreReadable() {
        assertThatThrownBy(() -> new ConfigurationBundle(3, Instant.EPOCH, "x", "", List.of(
                new BundleEntry(ArtifactType.UI_APP, "demo", json.encode(new UiAppDoc(Map.of("app.yaml", "x")))))))
                .isInstanceOf(InvalidBundleException.class).hasMessageContaining("cannot contain");
        assertThat(ConfigurationBundle.MAX_FORMAT_VERSION).isEqualTo(5);
        assertThat(ConfigurationBundle.FORMAT_VERSION).isEqualTo(3);
    }

    @Test
    void anExportAtTheLimitsReadsBackWithTheInterfaceFilesCountedApart() {
        Map<String, String> files = new java.util.LinkedHashMap<>();
        for (int i = 0; i < be.myrmacta.domain.promotion.model.UiAppFiles.MAX_FILES; i++) {
            files.put("f" + i + ".yaml", "");
        }
        List<BundleEntry> entries = new java.util.ArrayList<>();
        for (int i = 0; i < 10; i++) {
            entries.add(new BundleEntry(ArtifactType.DMN, "grid" + i, "<dmn/>".getBytes(StandardCharsets.UTF_8)));
        }
        entries.add(new BundleEntry(ArtifactType.UI_APP, "demo", json.encode(new UiAppDoc(files))));
        ConfigurationBundle bundle = new ConfigurationBundle(4, Instant.parse("2026-12-12T10:00:00Z"), "x", "", entries);
        assertThat(zip.read(zip.write(bundle))).isEqualTo(bundle);
    }

    /** L'empreinte se recalcule hors de Java : une archive assemblée par un autre outil, sans l'encodage JSON de Jackson, se relit. */
    @Test
    void anArchiveBuiltByAnotherToolFromTheSameFilesIsReadable() throws Exception {
        byte[] app = "id: demo\n".getBytes(StandardCharsets.UTF_8);
        byte[] screen = "id: a\n".getBytes(StandardCharsets.UTF_8);
        String fingerprint = BundleEntry.sha256(("app.yaml " + BundleEntry.sha256(app) + "\nscreens/a.yaml " + BundleEntry.sha256(screen) + "\n")
                .getBytes(StandardCharsets.UTF_8));
        String artifact = "{\"type\":\"UI_APP\",\"key\":\"app\",\"path\":\"ui/\",\"sha256\":\"" + fingerprint + "\",\"files\":["
                + "{\"path\":\"ui/screens/a.yaml\",\"sha256\":\"" + BundleEntry.sha256(screen) + "\"},"
                + "{\"path\":\"ui/app.yaml\",\"sha256\":\"" + BundleEntry.sha256(app) + "\"}]}";
        byte[] archive = craft(Map.of("manifest.json", manifest("4", "[" + artifact + "]").getBytes(StandardCharsets.UTF_8),
                "ui/app.yaml", app, "ui/screens/a.yaml", screen));
        ConfigurationBundle read = zip.read(archive);
        assertThat(read.find(ArtifactType.UI_APP, "app")).isEmpty(); // ancienne clé : rangée sous l'identifiant de app.yaml
        assertThat(json.decode(read.find(ArtifactType.UI_APP, "demo").orElseThrow().content(), UiAppDoc.class).files())
                .containsEntry("app.yaml", "id: demo\n").containsEntry("screens/a.yaml", "id: a\n");
        String wrong = artifact.replace(fingerprint, "0".repeat(64));
        assertThatThrownBy(() -> zip.read(craft(Map.of("manifest.json", manifest("4", "[" + wrong + "]").getBytes(StandardCharsets.UTF_8),
                "ui/app.yaml", app, "ui/screens/a.yaml", screen)))).isInstanceOf(InvalidBundleException.class).hasMessageContaining("checksum");
    }

    private static BundleEntry ui(JsonArtifactCodec json, String id) {
        return new BundleEntry(ArtifactType.UI_APP, id, json.encode(new UiAppDoc(Map.of("app.yaml", "id: " + id + "\n", "s/a.yaml", "x: 1\n"))));
    }

    @Test
    void severalInterfacesTravelEachUnderItsOwnFolder() throws Exception {
        ConfigurationBundle bundle = new ConfigurationBundle(4, Instant.parse("2026-12-14T10:00:00Z"), "x", "", List.of(
                ui(json, "alpha"), ui(json, "beta")));
        byte[] archive = zip.write(bundle);
        assertThat(names(archive)).contains("ui/alpha/app.yaml", "ui/alpha/s/a.yaml", "ui/beta/app.yaml").doesNotContain("ui/app.yaml");
        assertThat(zip.read(archive)).isEqualTo(bundle);
    }

    @Test
    void anInterfaceNamedAppUsesItsOwnFolderAndIsNotTheLegacyLayout() {
        ConfigurationBundle bundle = new ConfigurationBundle(4, Instant.parse("2026-12-14T10:00:00Z"), "x", "", List.of(ui(json, "app")));
        assertThat(zip.read(zip.write(bundle))).isEqualTo(bundle);
    }

    @Test
    void anOldArchiveWithoutADeclaredIdIsRefused() throws Exception {
        byte[] app = "label: x\n".getBytes(StandardCharsets.UTF_8);
        String artifact = "{\"type\":\"UI_APP\",\"key\":\"app\",\"path\":\"ui/\",\"sha256\":\""
                + BundleEntry.sha256(("app.yaml " + BundleEntry.sha256(app) + "\n").getBytes(StandardCharsets.UTF_8)) + "\",\"files\":["
                + "{\"path\":\"ui/app.yaml\",\"sha256\":\"" + BundleEntry.sha256(app) + "\"}]}";
        byte[] archive = craft(Map.of("manifest.json", manifest("4", "[" + artifact + "]").getBytes(StandardCharsets.UTF_8), "ui/app.yaml", app));
        assertThatThrownBy(() -> zip.read(archive)).isInstanceOf(InvalidBundleException.class).hasMessageContaining("declares no valid id");
    }

    @Test
    void aFolderThatIsNotTheKeyOrAFileOutsideItIsRefused() throws Exception {
        byte[] app = "id: alpha\n".getBytes(StandardCharsets.UTF_8);
        String sha = BundleEntry.sha256(app);
        String fingerprint = BundleEntry.sha256(("app.yaml " + sha + "\n").getBytes(StandardCharsets.UTF_8));
        String wrongPath = "{\"type\":\"UI_APP\",\"key\":\"alpha\",\"path\":\"ui/beta/\",\"sha256\":\"" + fingerprint
                + "\",\"files\":[{\"path\":\"ui/beta/app.yaml\",\"sha256\":\"" + sha + "\"}]}";
        assertThatThrownBy(() -> zip.read(craft(Map.of("manifest.json", manifest("4", "[" + wrongPath + "]").getBytes(StandardCharsets.UTF_8),
                "ui/beta/app.yaml", app)))).isInstanceOf(InvalidBundleException.class).hasMessageContaining("does not match");
        String outside = "{\"type\":\"UI_APP\",\"key\":\"alpha\",\"path\":\"ui/alpha/\",\"sha256\":\"" + fingerprint
                + "\",\"files\":[{\"path\":\"ui/beta/app.yaml\",\"sha256\":\"" + sha + "\"}]}";
        assertThatThrownBy(() -> zip.read(craft(Map.of("manifest.json", manifest("4", "[" + outside + "]").getBytes(StandardCharsets.UTF_8),
                "ui/beta/app.yaml", app)))).isInstanceOf(InvalidBundleException.class).hasMessageContaining("outside ui/alpha/");
    }

    @Test
    void aBundleHoldsAtMostTwentyInterfaces() {
        List<BundleEntry> entries = new java.util.ArrayList<>();
        for (int i = 0; i < be.myrmacta.domain.promotion.model.UiAppFiles.MAX_APPS; i++) {
            entries.add(ui(json, "app-" + (char) ('a' + i)));
        }
        assertThat(new ConfigurationBundle(4, Instant.EPOCH, "x", "", entries).entries()).hasSize(20);
        entries.add(ui(json, "app-z"));
        assertThatThrownBy(() -> new ConfigurationBundle(4, Instant.EPOCH, "x", "", entries))
                .isInstanceOf(InvalidBundleException.class).hasMessageContaining("at most 20 interfaces");
    }

    @Test
    void theTwentyFirstInterfaceOfAManifestIsRefusedBeforeItsFilesAreRead() throws Exception {
        StringBuilder list = new StringBuilder("[");
        for (int i = 0; i < 21; i++) {
            list.append(i == 0 ? "" : ",").append("{\"type\":\"UI_APP\",\"key\":\"a").append(i)
                    .append("\",\"path\":\"ui/a").append(i).append("/\",\"sha256\":\"x\",\"files\":[]}");
        }
        byte[] archive = craft(Map.of("manifest.json", manifest("4", list + "]").getBytes(StandardCharsets.UTF_8)));
        assertThatThrownBy(() -> zip.read(archive)).isInstanceOf(InvalidBundleException.class).hasMessageContaining("at most 20 interfaces");
    }

    @Test
    void exactlyTwentyInterfacesInAManifestPassTheCountAndFailLaterOnTheirFiles() throws Exception {
        StringBuilder list = new StringBuilder("[");
        for (int i = 0; i < 20; i++) {
            list.append(i == 0 ? "" : ",").append("{\"type\":\"UI_APP\",\"key\":\"a").append(i)
                    .append("\",\"path\":\"ui/a").append(i).append("/\",\"sha256\":\"x\",\"files\":[]}");
        }
        byte[] archive = craft(Map.of("manifest.json", manifest("4", list + "]").getBytes(StandardCharsets.UTF_8)));
        assertThatThrownBy(() -> zip.read(archive)).isInstanceOf(InvalidBundleException.class).hasMessageContaining("lists no files");
    }

    @Test
    void exactlyTheArchiveLimitOfEntriesIsNotYetTooMany() throws Exception {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        try (java.util.zip.ZipOutputStream z = new java.util.zip.ZipOutputStream(out)) {
            for (int i = 0; i < 42_001; i++) {
                z.putNextEntry(new ZipEntry("d" + i + "/"));
                z.closeEntry();
            }
        }
        assertThatThrownBy(() -> zip.read(out.toByteArray())).isInstanceOf(InvalidBundleException.class).hasMessageContaining("no manifest");
    }

    @Test
    void emptyDirectoryEntriesCountTowardTheArchiveLimit() throws Exception {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        try (java.util.zip.ZipOutputStream z = new java.util.zip.ZipOutputStream(out)) {
            for (int i = 0; i < 42_002; i++) {
                z.putNextEntry(new ZipEntry("d" + i + "/"));
                z.closeEntry();
            }
        }
        assertThatThrownBy(() -> zip.read(out.toByteArray())).isInstanceOf(InvalidBundleException.class).hasMessageContaining("too many files");
    }

    // ----- §163 (D-OVERLAY-REQUIRES) : requires.overlays

    private static String manifestRequiring(String formatVersion, String requires) {
        return "{\"formatVersion\":" + formatVersion + ",\"generatedAt\":\"2026-10-01T10:00:00Z\",\"sourceLabel\":\"x\",\"appVersion\":\"\","
                + "\"requires\":" + requires + ",\"artifacts\":[]}";
    }

    private ConfigurationBundle readRequiring(String formatVersion, String requires) throws IOException {
        return zip.read(craft(Map.of("manifest.json", manifestRequiring(formatVersion, requires).getBytes(StandardCharsets.UTF_8))));
    }

    @Test
    void requiredOverlaysRoundTripAndTheArchiveStaysDeterministic() {
        ConfigurationBundle bundle = new ConfigurationBundle(5, Instant.parse("2026-10-01T10:00:00Z"), "flavor", "", List.of(),
                List.of(new be.myrmacta.domain.promotion.model.OverlayRequirement("zip-reader", ">=1.0.0 <2.0.0"),
                        new be.myrmacta.domain.promotion.model.OverlayRequirement("ocr", "=1.2.3")));
        byte[] archive = zip.write(bundle);
        assertThat(zip.write(bundle)).isEqualTo(archive);
        ConfigurationBundle back = zip.read(archive);
        assertThat(back.requiredOverlays()).containsExactlyInAnyOrderElementsOf(bundle.requiredOverlays());
        assertThat(back.sha256()).isEqualTo(bundle.sha256());
    }

    @Test
    void aBundleWithoutRequirementWritesNoRequiresKey() {
        byte[] archive = zip.write(sample());
        assertThat(new String(archive, StandardCharsets.ISO_8859_1)).doesNotContain("requires");
        assertThat(zip.read(archive).requiredOverlays()).isEmpty();
    }

    @Test
    void anOlderFormatThatDeclaresRequirementsIsRefusedNotIgnored() {
        assertThatThrownBy(() -> readRequiring("4", "{\"overlays\":[{\"id\":\"ab\",\"version\":\">=1.0.0\"}]}"))
                .isInstanceOf(InvalidBundleException.class).hasMessageContaining("formatVersion 4");
    }

    @Test
    void anyOtherShapeOfRequiresIsRefused() {
        for (String requires : List.of("[]", "\"x\"", "{}", "{\"flavors\":[]}", "{\"overlays\":[],\"flavors\":[]}", "{\"overlays\":{}}",
                "{\"overlays\":[\"ab\"]}", "{\"overlays\":[{\"id\":\"ab\"}]}", "{\"overlays\":[{\"id\":\"ab\",\"version\":1}]}",
                "{\"overlays\":[{\"id\":\"ab\",\"version\":\">=1.0.0\",\"x\":1}]}",
                "{\"overlays\":[{\"id\":\"ab\",\"version\":\"latest\"}]}", "{\"overlays\":[{\"id\":\"AB\",\"version\":\">=1.0.0\"}]}")) {
            assertThatThrownBy(() -> readRequiring("5", requires)).as(requires).isInstanceOf(InvalidBundleException.class);
        }
    }

    @Test
    void requiresIsBoundedByTwentyEntries() throws IOException {
        java.util.function.IntFunction<String> list = n -> "{\"overlays\":[" + java.util.stream.IntStream.range(0, n)
                .mapToObj(i -> "{\"id\":\"ov" + i + "\",\"version\":\">=1.0.0\"}").collect(java.util.stream.Collectors.joining(",")) + "]}";
        assertThat(readRequiring("5", list.apply(20)).requiredOverlays()).hasSize(20);
        assertThatThrownBy(() -> readRequiring("5", list.apply(21))).isInstanceOf(InvalidBundleException.class);
    }
}
