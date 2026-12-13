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
    void aJsonTextAndAnObjectGiveTheSameMarking() {
        var fromText = config.parse("{\"getEmployee\":[\"RH\",\"MANAGER\"]}");
        var fromObject = config.parse(Map.of("getEmployee", List.of("RH", "MANAGER")));
        assertThat(fromText.rolesOf("getEmployee")).containsExactly("RH", "MANAGER");
        assertThat(fromObject.rolesOf("getEmployee")).containsExactly("RH", "MANAGER");
    }

    @Test
    void malformedValuesAreRefusedWithoutEchoingThem() {
        for (Object bad : List.of("not json", "[\"a\"]", "\"text\"", "{\"op\":\"RH\"}", "{\"op\":[]}", 5, List.of("x"),
                "{\"op\":[\"rh\"]}", "{\"a b\":[\"RH\"]}")) {
            assertThatThrownBy(() -> config.parse(bad)).as(String.valueOf(bad)).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> config.parse("{\"op\":[\"rh-secret\"]}")).hasMessageNotContaining("rh-secret");
    }

    @Test
    void theJsonTextSizeBoundIsExact() {
        String prefix = "{\"op\":[\"RH\"]}";
        String atMax = prefix + " ".repeat(UiReadsConfig.MAX_JSON_CHARS - prefix.length());
        assertThatCode(() -> config.parse(atMax)).doesNotThrowAnyException();
        assertThatThrownBy(() -> config.parse(atMax + " ")).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("too large");
    }
}
