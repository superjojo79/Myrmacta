package be.myrmacta.domain.promotion.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class ConfigurationBundleTest {

    private static BundleEntry e(ArtifactType t, String k, String c) {
        return new BundleEntry(t, k, c.getBytes(StandardCharsets.UTF_8));
    }

    private static BundleEntry big(String k, int size) {
        return new BundleEntry(ArtifactType.DMN, k, new byte[size]);
    }

    private static ConfigurationBundle bundle(int format, String label, String version, List<BundleEntry> entries) {
        return new ConfigurationBundle(format, Instant.EPOCH, label, version, entries);
    }

    @Test
    void constantesFigees() {
        assertThat(ConfigurationBundle.FORMAT_VERSION).isEqualTo(3);
        assertThat(ConfigurationBundle.MIN_FORMAT_VERSION).isEqualTo(1);
        assertThat(ConfigurationBundle.MAX_ENTRIES).isEqualTo(2000);
        assertThat(ConfigurationBundle.MAX_ENTRY_BYTES).isEqualTo(12 * 1024 * 1024);
        assertThat(ConfigurationBundle.MAX_TOTAL_BYTES).isEqualTo(50L * 1024 * 1024);
        assertThat(ConfigurationBundle.MAX_LABEL_CHARS).isEqualTo(200);
    }

    @Test
    void formatsLisibles() {
        for (int f : new int[] {1, 2, 3, 4, 5}) {
            assertThatCode(() -> ConfigurationBundle.requireReadable(f)).doesNotThrowAnyException();
        }
    }

    @Test
    void formatsIllisibles() {
        for (int f : new int[] {0, -1, 6}) {
            assertThatThrownBy(() -> ConfigurationBundle.requireReadable(f)).isInstanceOf(InvalidBundleException.class)
                    .hasMessage("unsupported bundle formatVersion " + f + " (this instance reads 1 to 5)");
            assertThatThrownBy(() -> bundle(f, "", "", List.of())).isInstanceOf(InvalidBundleException.class);
        }
    }

    @Test
    void etiquettesNormaliseesEtBornees() {
        ConfigurationBundle b = bundle(3, "  src  ", " 1.0 ", List.of());
        assertThat(b.sourceLabel()).isEqualTo("src");
        assertThat(b.appVersion()).isEqualTo("1.0");
        ConfigurationBundle n = bundle(3, null, null, List.of());
        assertThat(n.sourceLabel()).isEmpty();
        assertThat(n.appVersion()).isEmpty();
        assertThat(bundle(3, "x".repeat(200), "y".repeat(200), List.of()).sourceLabel()).hasSize(200);
        assertThatThrownBy(() -> bundle(3, "x".repeat(201), "", List.of())).isInstanceOf(InvalidBundleException.class)
                .hasMessage("bundle labels are limited to 200 characters");
        assertThatThrownBy(() -> bundle(3, "", "y".repeat(201), List.of())).isInstanceOf(InvalidBundleException.class)
                .hasMessage("bundle labels are limited to 200 characters");
    }

    @Test
    void parametresObligatoires() {
        assertThatThrownBy(() -> new ConfigurationBundle(3, null, "", "", List.of())).hasMessage("generatedAt");
        assertThatThrownBy(() -> new ConfigurationBundle(3, Instant.EPOCH, "", "", null)).hasMessage("entries");
    }

    @Test
    void nombreDEntreesBorne() {
        List<BundleEntry> ok = new ArrayList<>();
        for (int i = 0; i < 2000; i++) {
            ok.add(e(ArtifactType.DMN, "k" + i, ""));
        }
        assertThat(bundle(3, "", "", ok).entries()).hasSize(2000);
        ok.add(e(ArtifactType.DMN, "k2000", ""));
        assertThatThrownBy(() -> bundle(3, "", "", ok)).isInstanceOf(InvalidBundleException.class)
                .hasMessage("a bundle holds at most 2000 artifacts");
    }

    @Test
    void artefactPlusRecentQueLeFormatRefuse() {
        assertThatThrownBy(() -> bundle(1, "", "", List.of(e(ArtifactType.PARCOURS, "p", "{}"))))
                .isInstanceOf(InvalidBundleException.class)
                .hasMessage("a bundle of formatVersion 1 cannot contain PARCOURS artifacts (introduced by formatVersion 2)");
        assertThat(bundle(2, "", "", List.of(e(ArtifactType.PARCOURS, "p", "{}"))).entries()).hasSize(1);
        assertThat(bundle(1, "", "", List.of(e(ArtifactType.DMN, "p", "{}"))).entries()).hasSize(1);
    }

    @Test
    void doublonRefuseMaMemeCleDeTypeDifferentAccepte() {
        assertThatThrownBy(() -> bundle(3, "", "", List.of(e(ArtifactType.DMN, "a", "1"), e(ArtifactType.DMN, "a", "2"))))
                .isInstanceOf(InvalidBundleException.class).hasMessage("duplicate artifact: DMN a");
        assertThat(bundle(3, "", "", List.of(e(ArtifactType.DMN, "a", "1"), e(ArtifactType.BPMN, "a", "2"))).entries())
                .hasSize(2);
    }

    @Test
    void tailleParArtefactBornee() {
        int max = ConfigurationBundle.MAX_ENTRY_BYTES;
        assertThat(bundle(3, "", "", List.of(big("a", max))).entries()).hasSize(1);
        assertThatThrownBy(() -> bundle(3, "", "", List.of(big("a", max + 1)))).isInstanceOf(InvalidBundleException.class)
                .hasMessage("artifact DMN a exceeds " + max + " bytes");
    }

    @Test
    void tailleTotaleBornee() {
        int m = ConfigurationBundle.MAX_ENTRY_BYTES;
        long limit = ConfigurationBundle.MAX_TOTAL_BYTES;
        int rest = (int) (limit - 4L * m);
        assertThat(bundle(3, "", "", List.of(big("a", m), big("b", m), big("c", m), big("d", m), big("e", rest))).entries())
                .hasSize(5);
        assertThatThrownBy(() -> bundle(3, "", "",
                List.of(big("a", m), big("b", m), big("c", m), big("d", m), big("e", rest + 1))))
                .isInstanceOf(InvalidBundleException.class).hasMessage("bundle exceeds " + limit + " bytes");
    }

    @Test
    void empreinteIndependanteDeLOrdreEtSensibleAuContenu() {
        BundleEntry a = e(ArtifactType.DMN, "a", "1");
        BundleEntry b = e(ArtifactType.BPMN, "b", "2");
        BundleEntry c = e(ArtifactType.DMN, "c", "3");
        String s1 = bundle(3, "", "", List.of(a, b, c)).sha256();
        assertThat(bundle(3, "autre", "v", List.of(c, b, a)).sha256()).isEqualTo(s1);
        assertThat(bundle(3, "", "", List.of(a, b, e(ArtifactType.DMN, "c", "4"))).sha256()).isNotEqualTo(s1);
        assertThat(bundle(3, "", "", List.of(a, b)).sha256()).isNotEqualTo(s1);
        // type avant clé : DMN (rang 3) avant BPMN (rang 4) quelle que soit la clé
        String canonical = "DMN/a:" + a.sha256() + "\nDMN/c:" + c.sha256() + "\nBPMN/b:" + b.sha256() + "\n";
        assertThat(s1).isEqualTo(BundleEntry.sha256(canonical.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void rechercheEtListeParType() {
        BundleEntry a = e(ArtifactType.DMN, "b", "1");
        BundleEntry b = e(ArtifactType.DMN, "a", "1");
        BundleEntry c = e(ArtifactType.BPMN, "a", "1");
        ConfigurationBundle bundle = bundle(3, "", "", List.of(a, b, c));
        assertThat(bundle.find(ArtifactType.DMN, "a")).contains(b);
        assertThat(bundle.find(ArtifactType.BPMN, "a")).contains(c);
        assertThat(bundle.find(ArtifactType.BPMN, "b")).isEmpty();
        assertThat(bundle.of(ArtifactType.DMN)).containsExactly(b, a);
        assertThat(bundle.of(ArtifactType.CALENDAR)).isEmpty();
    }
}
