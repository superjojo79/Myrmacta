package be.myrmacta.infrastructure.expression;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.domain.expression.model.ExpressionEvaluationException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Copie défensive et normalisation des nombres : valeur exacte, borne d'octets, profondeur. */
class JsonValuesTest {

    @Test
    void copyReproducesAListInsideAnObjectInsideAListWithoutSharingContainers() {
        List<Object> inner = new ArrayList<>(List.of(1, "ab"));
        Map<String, Object> mid = new LinkedHashMap<>();
        mid.put("inner", inner);
        List<Object> outer = new ArrayList<>();
        outer.add(mid);
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("outer", outer);

        Map<String, Object> copy = JsonValues.copyContext(root, 10_000);

        assertThat(copy.get("outer")).isNotSameAs(outer);
        @SuppressWarnings("unchecked")
        List<Object> copiedOuter = (List<Object>) copy.get("outer");
        assertThat(copiedOuter.getFirst()).isNotSameAs(mid);
        @SuppressWarnings("unchecked")
        Map<String, Object> copiedMid = (Map<String, Object>) copiedOuter.getFirst();
        assertThat(copiedMid.get("inner")).isEqualTo(List.of(1L, "ab")).isNotSameAs(inner);
    }

    @Test
    void aCycleIsRefused() {
        Map<String, Object> loop = new LinkedHashMap<>();
        loop.put("self", loop);

        assertThatThrownBy(() -> JsonValues.copyContext(loop, 1_000))
                .isInstanceOf(ExpressionEvaluationException.class)
                .hasMessageContaining("cycle");
    }

    @Test
    void aNumberCostsEightBytesAndTheNextByteIsRefused() {
        assertThat(JsonValues.copyResult(7, 8)).isEqualTo(7L);
        assertThatThrownBy(() -> JsonValues.copyResult(7, 7))
                .isInstanceOf(ExpressionEvaluationException.class)
                .hasMessageContaining("exceeds 7 bytes");
    }

    @Test
    void normalizeNumberKeepsIntegralValuesAndTheExactDoubleBoundary() {
        assertThat(JsonValues.copyResult(3, 100)).isEqualTo(3L);
        assertThat(JsonValues.copyResult(3L, 100)).isEqualTo(3L);
        assertThat(JsonValues.copyResult((short) 4, 100)).isEqualTo(4L);
        assertThat(JsonValues.copyResult((byte) 5, 100)).isEqualTo(5L);
        assertThat(JsonValues.copyResult(1.5d, 100)).isEqualTo(1.5d);
        assertThat(JsonValues.copyResult(2.0d, 100)).isEqualTo(2L);
        assertThat(JsonValues.copyResult(-0.0d, 100)).isEqualTo(0L);
        assertThat(JsonValues.copyResult(9_007_199_254_740_991d, 100)).isEqualTo(9_007_199_254_740_991L);
        assertThat(JsonValues.copyResult(9_007_199_254_740_992d, 100)).isEqualTo(9_007_199_254_740_992d);
        assertThat(JsonValues.copyResult(1.0e308d, 100)).isEqualTo(1.0e308d);
        assertThat(JsonValues.copyResult(new BigDecimal("2.5"), 100)).isEqualTo(2.5d);
        assertThatThrownBy(() -> JsonValues.copyResult(Double.NaN, 100))
                .isInstanceOf(ExpressionEvaluationException.class)
                .hasMessageContaining("non-finite");
        assertThatThrownBy(() -> JsonValues.copyResult(Double.POSITIVE_INFINITY, 100))
                .isInstanceOf(ExpressionEvaluationException.class)
                .hasMessageContaining("non-finite");
    }

    @Test
    void thirtyTwoNestedMapsAreCopiedAndTheThirtyThirdIsRefused() {
        assertThat(nest(32)).isInstanceOf(Map.class);
        assertThatThrownBy(() -> nest(33))
                .isInstanceOf(ExpressionEvaluationException.class)
                .hasMessageContaining("nested too deeply (max 32)");
    }

    private static Object nest(int wraps) {
        Object value = 1;
        for (int i = 0; i < wraps; i++) {
            value = Map.of("n", value);
        }
        return JsonValues.copyResult(value, 100_000);
    }
}
