package be.myrmacta.domain.connector.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Marquage des lectures exposées à l'interface : forme, bornes, rôles = codes de groupes d'utilisateurs. */
class UiReadsTest {

    private static Map<String, Object> of(Object... pairs) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            m.put((String) pairs[i], pairs[i + 1]);
        }
        return m;
    }

    @Test
    void anAbsentMarkingExposesNothing() {
        assertThat(UiReads.parse(null).isEmpty()).isTrue();
        assertThat(UiReads.parse(Map.of()).isEmpty()).isTrue();
        assertThat(UiReads.none().rolesOf("getEmployee")).isEmpty();
    }

    @Test
    void aWellFormedMarkingGivesTheRolesOfEachOperation() {
        UiReads reads = UiReads.parse(of("getEmployee", List.of("RH", "MANAGER"), "listOffices", List.of("RH")));
        assertThat(reads.isEmpty()).isFalse();
        assertThat(reads.rolesOf("getEmployee")).containsExactly("RH", "MANAGER");
        assertThat(reads.rolesOf("listOffices")).containsExactly("RH");
        assertThat(reads.rolesOf("other")).isEmpty();
        assertThat(reads.operations()).containsExactlyInAnyOrder("getEmployee", "listOffices");
    }

    @Test
    void malformedMarkingsAreRefusedWithoutEchoingTheirValues() {
        List<Map<String, Object>> bad = List.of(
                of("get Employee", List.of("RH")),            // identifiant d'opération invalide
                of("1get", List.of("RH")),
                of("getEmployee", List.of()),                // aucun rôle
                of("getEmployee", "RH"),                      // pas une liste
                of("getEmployee", List.of("rh")),             // code de groupe invalide
                of("getEmployee", List.of("R")),
                of("getEmployee", List.of("RH", "RH")),       // doublon
                of("getEmployee", List.of(5)),
                of("getEmployee", java.util.Collections.singletonList(null)));
        for (Map<String, Object> markup : bad) {
            assertThatThrownBy(() -> UiReads.parse(markup)).as(markup.toString()).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> UiReads.parse(of("getEmployee", List.of("secret-value"))))
                .hasMessageNotContaining("secret-value");
    }

    @Test
    void aNullOperationIdentifierIsRefusedNotAnError() {
        Map<String, Object> withNull = new java.util.HashMap<>();
        withNull.put(null, List.of("RH"));
        assertThatThrownBy(() -> UiReads.parse(withNull)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void anInvalidOperationIdentifierIsNeverEchoed() {
        assertThatThrownBy(() -> UiReads.parse(of("bad id-secret", List.of("RH")))).hasMessageNotContaining("secret");
    }

    @Test
    void operationCountBoundsAreExact() {
        Map<String, Object> atMax = new LinkedHashMap<>();
        for (int i = 0; i < UiReads.MAX_OPERATIONS; i++) {
            atMax.put("op" + i, List.of("RH"));
        }
        assertThatCode(() -> UiReads.parse(atMax)).doesNotThrowAnyException();
        Map<String, Object> over = new LinkedHashMap<>(atMax);
        over.put("one_more", List.of("RH"));
        assertThatThrownBy(() -> UiReads.parse(over)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("at most");
    }

    @Test
    void roleCountBoundsAreExact() {
        List<String> roles = new ArrayList<>();
        for (int i = 0; i < UiReads.MAX_ROLES; i++) {
            roles.add("G" + i);
        }
        assertThatCode(() -> UiReads.parse(of("op", roles))).doesNotThrowAnyException();
        List<String> over = new ArrayList<>(roles);
        over.add("ONE_MORE");
        assertThatThrownBy(() -> UiReads.parse(of("op", over))).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("at most");
    }

    @Test
    void operationIdAndGroupCodeLengthBoundsAreExact() {
        String id64 = "a".repeat(64);
        assertThatCode(() -> UiReads.parse(of(id64, List.of("RH")))).doesNotThrowAnyException();
        assertThatThrownBy(() -> UiReads.parse(of(id64 + "a", List.of("RH")))).isInstanceOf(IllegalArgumentException.class);
        String code64 = "G" + "A".repeat(63);
        assertThatCode(() -> UiReads.parse(of("op", List.of(code64)))).doesNotThrowAnyException();
        assertThatThrownBy(() -> UiReads.parse(of("op", List.of(code64 + "A")))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theParsedMarkingCannotBeModified() {
        UiReads reads = UiReads.parse(of("op", new ArrayList<>(List.of("RH"))));
        assertThatThrownBy(() -> reads.rolesOf("op").add("X")).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> reads.operations().add("x")).isInstanceOf(UnsupportedOperationException.class);
    }
}
