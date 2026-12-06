package be.myrmacta.domain.promotion.artifact;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.domain.promotion.artifact.EnvironmentParameters.MissingParameterException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class EnvironmentParametersTest {

    private static final Map<String, String> P = Map.of("HOST", "h.example", "p_1", "a$b\\c");

    @Test
    void remplaceLesMarqueursDansUnTexte() {
        assertThat(EnvironmentParameters.substitute("https://{{HOST}}/x/{{p_1}}", P, "o")).isEqualTo("https://h.example/x/a$b\\c");
        assertThat(EnvironmentParameters.substitute("sans marqueur", P, "o")).isEqualTo("sans marqueur");
        assertThat(EnvironmentParameters.substitute("{{HOST}}{{HOST}}", P, "o")).isEqualTo("h.exampleh.example");
    }

    @Test
    void marqueurInvalideResteTelQuel() {
        assertThat(EnvironmentParameters.substitute("{{ HOST }} {{}} {HOST}", P, "o")).isEqualTo("{{ HOST }} {{}} {HOST}");
        assertThat(EnvironmentParameters.substitute("{{" + "a".repeat(65) + "}}", P, "o")).isEqualTo("{{" + "a".repeat(65) + "}}");
    }

    @Test
    void parametreAbsentLeveUneExceptionNommantLeProprietaire() {
        assertThatThrownBy(() -> EnvironmentParameters.substitute("{{NOPE}}", P, "connector 'X'"))
                .isInstanceOf(MissingParameterException.class)
                .hasMessage("connector 'X' needs the environment parameter 'NOPE'");
    }

    @Test
    void descendDansLesTablesEtLesListes() {
        Map<String, Object> in = new LinkedHashMap<>();
        in.put("url", "{{HOST}}");
        in.put("list", List.of("{{HOST}}", 3));
        in.put("nested", Map.of("k", "x-{{HOST}}"));
        in.put("n", 5);

        @SuppressWarnings("unchecked")
        Map<String, Object> out = (Map<String, Object>) EnvironmentParameters.substitute(in, P, "o");

        assertThat(out).containsEntry("url", "h.example").containsEntry("n", 5);
        assertThat(out.get("list")).isEqualTo(List.of("h.example", 3));
        assertThat(out.get("nested")).isEqualTo(Map.of("k", "x-h.example"));
        assertThat(out.keySet()).containsExactly("url", "list", "nested", "n");
        assertThat(EnvironmentParameters.substitute(null, P, "o")).isNull();
        assertThat(EnvironmentParameters.substitute(7, P, "o")).isEqualTo(7);
    }
}
