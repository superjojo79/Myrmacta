package be.myrmacta.infrastructure.connector.builtin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** Lecture du marquage {@code uiReads} dans la configuration d'une instance http-rest (texte JSON ou objet). */
class UiReadsConfigTest {

    private final UiReadsConfig config = new UiReadsConfig(JsonMapper.builder().build());

    @Test
    void absentOrBlankMeansNothingIsExposed() {
        assertThat(config.parse(null).isEmpty()).isTrue();
        assertThat(config.parse("").isEmpty()).isTrue();
        assertThat(config.parse("   ").isEmpty()).isTrue();
        assertThat(config.parse("{}").isEmpty()).isTrue();
    }

    @Test
    void aJsonTextGivesTheMarking() {
        var reads = config.parse("{\"getEmployee\":[\"RH\",\"MANAGER\"]}");
        assertThat(reads.rolesOf("getEmployee")).containsExactly("RH", "MANAGER");
    }

    @Test
    void anOperationIdentifierThatLooksLikeASecretKeyIsAnOrdinaryIdentifier() {
        assertThat(config.parse("{\"getClientSecret\":[\"RH\"]}").rolesOf("getClientSecret")).containsExactly("RH");
    }

    @Test
    void anObjectIsRefusedBecauseOnlyATextSurvivesTheSecretChecksOfPromotion() {
        assertThatThrownBy(() -> config.parse(Map.of("getEmployee", List.of("RH")))).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("text");
    }

    @Test
    void duplicateKeysAreRefusedBecauseAnotherReaderMightKeepTheOtherValue() {
        assertThatThrownBy(() -> config.parse("{\"op\":[\"A1\"],\"op\":[\"B2\"]}")).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not valid JSON");
    }

    @Test
    void nestedShapesAreRefusedWithoutEchoingAnyValue() {
        for (String bad : List.of("{\"op\":{\"a\":1}}", "{\"op\":[[\"RH\"]]}", "{\"op\":[null]}", "{\"op\":null}")) {
            assertThatThrownBy(() -> config.parse(bad)).as(bad).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> config.parse("{\"bad id-secret\":[\"RH\"]}")).hasMessageNotContaining("secret");
    }

    @Test
    void theJsonTextSizeBoundIsExact() {
        String prefix = "{\"op\":[\"RH\"]}";
        String atMax = prefix + " ".repeat(UiReadsConfig.MAX_JSON_CHARS - prefix.length());
        assertThatCode(() -> config.parse(atMax)).doesNotThrowAnyException();
        assertThatThrownBy(() -> config.parse(atMax + " ")).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("too large");
    }
}
