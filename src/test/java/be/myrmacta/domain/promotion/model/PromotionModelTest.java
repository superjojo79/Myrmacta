package be.myrmacta.domain.promotion.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PromotionModelTest {

    private static BundleEntry entry(ArtifactType type, String key, String content) {
        return new BundleEntry(type, key, content.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void bundleEntryAccepteLesClesSures() {
        for (String k : new String[] {"a", "_a", "A9", "a.b-c_d", "a".repeat(128)}) {
            assertThat(entry(ArtifactType.DMN, k, "x").key()).isEqualTo(k);
        }
    }

    @Test
    void bundleEntryRefuseLesClesDangereuses() {
        for (String k : new String[] {"", ".a", "-a", "a/b", "a\\b", "a..b", "a b", "a".repeat(129)}) {
            assertThatThrownBy(() -> entry(ArtifactType.DMN, k, "x")).as(k)
                    .isInstanceOf(InvalidBundleException.class)
                    .hasMessage("invalid artifact key: '" + k + "'");
        }
    }

    @Test
    void bundleEntryRefuseLesNuls() {
        assertThatThrownBy(() -> new BundleEntry(null, "k", new byte[0])).hasMessage("type");
        assertThatThrownBy(() -> new BundleEntry(ArtifactType.DMN, null, new byte[0])).hasMessage("key");
        assertThatThrownBy(() -> new BundleEntry(ArtifactType.DMN, "k", null)).hasMessage("content");
    }

    @Test
    void bundleEntryCopieSonContenu() {
        byte[] raw = {1, 2, 3};
        BundleEntry e = new BundleEntry(ArtifactType.DMN, "k", raw);
        raw[0] = 9;
        assertThat(e.content()).containsExactly(1, 2, 3);
        e.content()[1] = 9;
        assertThat(e.content()).containsExactly(1, 2, 3);
    }

    @Test
    void bundleEntryTextShaEgaliteEtToString() {
        BundleEntry e = entry(ArtifactType.DMN, "k", "abc");
        assertThat(e.text()).isEqualTo("abc");
        assertThat(e.sha256()).isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        assertThat(e).isEqualTo(entry(ArtifactType.DMN, "k", "abc")).hasSameHashCodeAs(entry(ArtifactType.DMN, "k", "abc"));
        assertThat(e).isNotEqualTo(entry(ArtifactType.BPMN, "k", "abc"));
        assertThat(e).isNotEqualTo(entry(ArtifactType.DMN, "j", "abc"));
        assertThat(e).isNotEqualTo(entry(ArtifactType.DMN, "k", "abd"));
        assertThat(e).isNotEqualTo("DMN:k");
        assertThat(e.hashCode()).isNotEqualTo(entry(ArtifactType.DMN, "k", "abd").hashCode());
        assertThat(e).hasToString("DMN:k (3 bytes)");
    }

    @Test
    void artifactTypeChemin() {
        assertThat(ArtifactType.BPMN.path("proc")).isEqualTo("bpmn/proc.bpmn20.xml");
        assertThat(ArtifactType.DMN.path("t")).isEqualTo("dmn/t.dmn");
        assertThat(ArtifactType.PARCOURS.path("p")).isEqualTo("parcours/p.json");
        assertThat(ArtifactType.DMN.directory()).isEqualTo("dmn");
        assertThat(ArtifactType.DMN.extension()).isEqualTo(".dmn");
        assertThat(ArtifactType.DMN.sinceFormatVersion()).isEqualTo(1);
        assertThat(ArtifactType.PARCOURS.sinceFormatVersion()).isEqualTo(2);
    }

    @Test
    void artifactTypeOrdreDApplication() {
        List<ArtifactType> expected = List.of(ArtifactType.USER_GROUP, ArtifactType.DOSSIER_TYPE,
                ArtifactType.TASK_QUESTION_SCHEMA, ArtifactType.DOCUMENT_TEMPLATE, ArtifactType.NOTIFICATION_TEMPLATE,
                ArtifactType.CONNECTOR_INSTANCE, ArtifactType.DMN, ArtifactType.BPMN, ArtifactType.WORKFLOW_CONFIG,
                ArtifactType.REPLY_WORKFLOW, ArtifactType.DEADLINE, ArtifactType.PARCOURS, ArtifactType.CALENDAR);
        for (int i = 0; i < expected.size(); i++) {
            assertThat(expected.get(i).applyRank()).as(expected.get(i).name()).isEqualTo(i);
        }
    }

    @Test
    void importReportCompteEtDetecteLesEchecs() {
        ImportReport ok = new ImportReport("sha", Instant.EPOCH, List.of(
                new ReportEntry(ArtifactType.DMN, "a", ImportOutcome.APPLIED, ""),
                new ReportEntry(ArtifactType.DMN, "b", ImportOutcome.APPLIED, null),
                new ReportEntry(ArtifactType.BPMN, "c", ImportOutcome.SKIPPED, "x")));
        assertThat(ok.count(ImportOutcome.APPLIED)).isEqualTo(2);
        assertThat(ok.count(ImportOutcome.SKIPPED)).isEqualTo(1);
        assertThat(ok.count(ImportOutcome.FAILED)).isZero();
        assertThat(ok.hasFailures()).isFalse();
        assertThat(ok.entries().get(1).message()).isEmpty();

        List<ReportEntry> mutable = new ArrayList<>(List.of(new ReportEntry(ArtifactType.DMN, "a", ImportOutcome.FAILED, "ko")));
        ImportReport ko = new ImportReport("sha", Instant.EPOCH, mutable);
        mutable.clear();
        assertThat(ko.hasFailures()).isTrue();
        assertThat(ko.entries()).hasSize(1);
        assertThatThrownBy(() -> new ImportReport(null, Instant.EPOCH, List.of())).hasMessage("bundleSha256");
        assertThatThrownBy(() -> new ImportReport("s", null, List.of())).hasMessage("performedAt");
    }

    @Test
    void importPlanCompteEtRecherche() {
        PlanEntry a = new PlanEntry(ArtifactType.DMN, "a", PlanAction.CREATE, "r");
        PlanEntry b = new PlanEntry(ArtifactType.DMN, "b", PlanAction.CREATE, "r");
        PlanEntry c = new PlanEntry(ArtifactType.BPMN, "a", PlanAction.UNCHANGED, "");
        ImportPlan plan = new ImportPlan("sha", 2, null, List.of(a, b, c));

        assertThat(plan.sourceLabel()).isEmpty();
        assertThat(plan.counts()).isEqualTo(Map.of(PlanAction.CREATE, 2L, PlanAction.UNCHANGED, 1L));
        assertThat(plan.find(ArtifactType.DMN, "b")).contains(b);
        assertThat(plan.find(ArtifactType.BPMN, "a")).contains(c);
        assertThat(plan.find(ArtifactType.BPMN, "b")).isEmpty();
        assertThat(plan.find(ArtifactType.DMN, "zz")).isEmpty();
        assertThat(new ImportPlan("sha", 2, "src", List.of()).sourceLabel()).isEqualTo("src");
        assertThatThrownBy(() -> new ImportPlan(null, 2, "", List.of())).hasMessage("bundleSha256");
    }

    @Test
    void planEntryApplicableEtDefauts() {
        assertThat(new PlanEntry(ArtifactType.DMN, "a", PlanAction.CREATE, null).applicable()).isTrue();
        assertThat(new PlanEntry(ArtifactType.DMN, "a", PlanAction.UPDATE, "").applicable()).isTrue();
        assertThat(new PlanEntry(ArtifactType.DMN, "a", PlanAction.UNCHANGED, "").applicable()).isFalse();
        assertThat(new PlanEntry(ArtifactType.DMN, "a", PlanAction.CONFLICT, "").applicable()).isFalse();
        assertThat(new PlanEntry(ArtifactType.DMN, "a", PlanAction.BLOCKED, "").applicable()).isFalse();
        PlanEntry p = new PlanEntry(ArtifactType.DMN, "a", PlanAction.CREATE, null, null, null);
        assertThat(p.reason()).isEmpty();
        assertThat(p.secretsRequired()).isEmpty();
        assertThat(new PlanEntry(ArtifactType.DMN, "a", PlanAction.CREATE, "", List.of("s")).secretsRequired())
                .containsExactly("s");
    }
}
