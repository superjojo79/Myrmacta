package be.myrmacta.domain.promotion.artifact;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.domain.promotion.model.ArtifactType;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** §159 (D-PROMO-PARAMS2) — remplacement, échappement et références de connecteur. */
class BundleParametersTest {

    @Test
    void parametersApplyToBpmnDmnAndTemplatesFromFormat3Only() {
        assertThat(BundleParameters.applies(ArtifactType.BPMN, 3)).isTrue();
        assertThat(BundleParameters.applies(ArtifactType.DMN, 3)).isTrue();
        assertThat(BundleParameters.applies(ArtifactType.DOCUMENT_TEMPLATE, 3)).isTrue();
        assertThat(BundleParameters.applies(ArtifactType.NOTIFICATION_TEMPLATE, 3)).isTrue();
        assertThat(BundleParameters.applies(ArtifactType.BPMN, 2)).isFalse();
        assertThat(BundleParameters.applies(ArtifactType.DOSSIER_TYPE, 3)).isFalse();
    }

    @Test
    void aValueIsEscapedForTheFileThatReceivesIt() {
        Map<String, String> p = Map.of("V", "\"><script>&'");
        assertThat(BundleParameters.substitute("a=\"{{V}}\"", p, BundleParameters.Escape.XML, "BPMN 'x'"))
                .isEqualTo("a=\"&quot;&gt;&lt;script&gt;&amp;&#39;\"");
        assertThat(BundleParameters.substitute("{{V}}", p, BundleParameters.Escape.TEXT, "o")).isEqualTo("\"><script>&'");
    }

    @Test
    void aMissingParameterNamesItAndAValueWithAControlCharacterIsRefused() {
        assertThatThrownBy(() -> BundleParameters.substitute("{{X}}", Map.of(), BundleParameters.Escape.XML, "BPMN 'x'"))
                .isInstanceOf(EnvironmentParameters.MissingParameterException.class).hasMessageContaining("X");
        assertThatThrownBy(() -> BundleParameters.requireSafeValues(Map.of("A", "ligne\nsuivante")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> BundleParameters.requireSafeValues(Map.of("A", "x".repeat(1025))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aConnectorReferenceBecomesTheIdOfTheInstanceOfThatName() {
        String xml = "<a flowable:connectorInstanceId=\"{{connector:SIRH}}\"/>";
        assertThat(BundleParameters.resolveConnectors(xml, n -> Optional.of("11111111-1111-4111-8111-111111111111"), "o"))
                .isEqualTo("<a flowable:connectorInstanceId=\"11111111-1111-4111-8111-111111111111\"/>");
        assertThatThrownBy(() -> BundleParameters.resolveConnectors(xml, n -> Optional.empty(), "o"))
                .isInstanceOf(BundleParameters.UnresolvedConnectorException.class).hasMessageContaining("SIRH");
    }

    @Test
    void exportTurnsAKnownInstanceIdIntoItsNameAndLeavesUnknownOnesAlone() {
        String xml = "<a flowable:connectorInstanceId=\"11111111-1111-4111-8111-111111111111\"/>"
                + "<b flowable:connectorInstanceId=\"22222222-2222-4222-8222-222222222222\"/>";
        String out = BundleParameters.exportConnectorReferences(xml,
                id -> id.startsWith("1111") ? Optional.of("SIRH") : Optional.empty());
        assertThat(out).contains("flowable:connectorInstanceId=\"{{connector:SIRH}}\"")
                .contains("22222222-2222-4222-8222-222222222222");
        assertThat(BundleParameters.exportConnectorReferences("<a flowable:connectorInstanceId=\"11111111-1111-4111-8111-111111111111\"/>",
                id -> Optional.of("bad\"name"))).contains("11111111-1111-4111-8111-111111111111");
    }
}
