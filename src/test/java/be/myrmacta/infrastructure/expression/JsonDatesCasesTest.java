package be.myrmacta.infrastructure.expression;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.domain.expression.model.ExpressionEvaluationException;
import be.myrmacta.domain.expression.model.ExpressionLimits;
import be.myrmacta.domain.expression.model.ExpressionResult;
import java.io.InputStream;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * D-EXPR-DATE — la batterie de cas partagée avec le portage JavaScript : même fichier, mêmes résultats, mêmes messages
 * d'erreur. Un cas ajouté ici sans l'être côté JavaScript (ou l'inverse) casse l'un des deux tests.
 */
class JsonDatesCasesTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-09-30T10:15:30Z"), ZoneOffset.UTC);
    private static final ObjectMapper JSON = new ObjectMapper();
    private final JsonataExpressionEngine engine = new JsonataExpressionEngine(ExpressionLimits.DEFAULTS, CLOCK);

    @TestFactory
    Stream<DynamicTest> sharedCases() throws Exception {
        JsonNode root;
        try (InputStream in = getClass().getResourceAsStream("/expression/date-cases.json")) {
            root = JSON.readTree(in);
        }
        assertThat(root.get("cases").size()).isGreaterThan(200);
        return java.util.stream.StreamSupport.stream(root.get("cases").spliterator(), false).map(c -> DynamicTest.dynamicTest(c.get("expr").asText(), () -> run(c)));
    }

    @SuppressWarnings("unchecked")
    private void run(JsonNode c) {
        Map<String, Object> context = c.has("context") ? JSON.convertValue(c.get("context"), Map.class) : Map.of();
        String expr = c.get("expr").asText();
        if (c.has("error")) {
            assertThatThrownBy(() -> engine.evaluate(expr, context))
                    .isInstanceOf(ExpressionEvaluationException.class)
                    .hasMessage(c.get("error").asText());
            return;
        }
        ExpressionResult result = engine.evaluate(expr, context);
        if (c.has("undefined")) {
            assertThat(result.defined()).isFalse();
            return;
        }
        assertThat(normalize(result.value())).isEqualTo(normalize(JSON.convertValue(c.get("result"), Object.class)));
    }

    /** Les nombres entiers se comparent par valeur (Integer, Long), pas par type Java. */
    private static Object normalize(Object value) {
        if (value instanceof Number n && n.doubleValue() == Math.rint(n.doubleValue())) {
            return n.longValue();
        }
        if (value instanceof List<?> list) {
            return list.stream().map(JsonDatesCasesTest::normalize).toList();
        }
        return value;
    }
}
