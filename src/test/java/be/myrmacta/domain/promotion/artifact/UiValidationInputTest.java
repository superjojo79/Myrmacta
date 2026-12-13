package be.myrmacta.domain.promotion.artifact;

import static org.assertj.core.api.Assertions.assertThat;

import be.myrmacta.domain.promotion.model.ArtifactType;
import be.myrmacta.domain.promotion.model.BundleEntry;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Ensemble soumis au validateur d'interface : manifeste, état résultant de la configuration, interface. */
class UiValidationInputTest {

    private static BundleEntry entry(ArtifactType type, String key, String text) {
        return new BundleEntry(type, key, text.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void theInputHoldsAManifestTheRecognisedArtifactsAndTheInterface() {
        Map<String, String> input = UiValidationInput.assemble(
                List.of(entry(ArtifactType.DOSSIER_TYPE, "ARRIVEE", "{\"a\":1}"), entry(ArtifactType.BPMN, "p", "<x/>")),
                List.of(), Map.of("app.yaml", "id: demo\n"));
        assertThat(input).containsEntry("flavor.yaml", "id: tenant\nversion: 0.0.0\nbundle-format: 3\n")
                .containsEntry("bundle/dossier-types/ARRIVEE.json", "{\"a\":1}")
                .containsEntry("bundle/bpmn/p.bpmn20.xml", "<x/>")
                .containsEntry("ui/app.yaml", "id: demo\n")
                .hasSize(4);
    }

    @Test
    void theIncomingBundleOverridesTheCurrentStateByTypeAndKey() {
        Map<String, String> input = UiValidationInput.assemble(
                List.of(entry(ArtifactType.DOSSIER_TYPE, "A", "old"), entry(ArtifactType.DOSSIER_TYPE, "B", "kept")),
                List.of(entry(ArtifactType.DOSSIER_TYPE, "A", "new")), Map.of("app.yaml", "x"));
        assertThat(input).containsEntry("bundle/dossier-types/A.json", "new").containsEntry("bundle/dossier-types/B.json", "kept");
    }

    @Test
    void typesTheValidatorDoesNotReadAreLeftOutAndEveryReadTypeIsKept() {
        for (ArtifactType type : ArtifactType.values()) {
            Map<String, String> input = UiValidationInput.assemble(List.of(entry(type, "k", "c")), List.of(), Map.of("app.yaml", "x"));
            boolean kept = input.keySet().stream().anyMatch(p -> p.startsWith("bundle/"));
            assertThat(kept).as(type.name()).isEqualTo(UiValidationInput.RECOGNISED.contains(type));
        }
        assertThat(UiValidationInput.RECOGNISED).containsExactlyInAnyOrder(ArtifactType.DOSSIER_TYPE, ArtifactType.TASK_QUESTION_SCHEMA,
                ArtifactType.CONNECTOR_INSTANCE, ArtifactType.DMN, ArtifactType.BPMN, ArtifactType.WORKFLOW_CONFIG,
                ArtifactType.USER_GROUP, ArtifactType.CALENDAR, ArtifactType.NOTIFICATION_TEMPLATE);
    }

    @Test
    void theInterfaceTypeItselfIsNeverPartOfTheContext() {
        Map<String, String> input = UiValidationInput.assemble(List.of(entry(ArtifactType.UI_APP, "app", "{}")), List.of(), Map.of("app.yaml", "x"));
        assertThat(input.keySet()).containsExactlyInAnyOrder("flavor.yaml", "ui/app.yaml");
    }

    @Test
    void theGatheredContentIsBoundedAtTheLimitAndRefusedOneByteOver() {
        int limit = (int) UiValidationInput.MAX_BYTES;
        BundleEntry atLimit = new BundleEntry(ArtifactType.BPMN, "p", new byte[limit - 1]);
        org.assertj.core.api.Assertions.assertThatCode(() -> UiValidationInput.assemble(List.of(atLimit), List.of(), Map.of("a", "x")))
                .doesNotThrowAnyException();
        BundleEntry over = new BundleEntry(ArtifactType.BPMN, "p", new byte[limit]);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> UiValidationInput.assemble(List.of(over), List.of(), Map.of("a", "x")))
                .isInstanceOf(be.myrmacta.domain.promotion.model.InvalidBundleException.class).hasMessageContaining("too large");
        BundleEntry ignored = new BundleEntry(ArtifactType.PARCOURS, "p", new byte[limit * 2]);
        org.assertj.core.api.Assertions.assertThatCode(() -> UiValidationInput.assemble(List.of(ignored), List.of(), Map.of("a", "x")))
                .doesNotThrowAnyException();
    }
}
