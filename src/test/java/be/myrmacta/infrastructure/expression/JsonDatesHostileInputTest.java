package be.myrmacta.infrastructure.expression;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.domain.expression.model.ExpressionEvaluationException;
import be.myrmacta.domain.expression.model.ExpressionLimits;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** D-EXPR-DATE — entrées hostiles : ni valeur de donnée dans les messages, ni coût démesuré, ni exception brute. */
class JsonDatesHostileInputTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-09-30T10:15:30Z"), ZoneOffset.UTC);
    private final JsonataExpressionEngine engine = new JsonataExpressionEngine(ExpressionLimits.DEFAULTS, CLOCK);

    @Test
    void errorMessagesNeverCopyTheOffendingValue() {
        for (String function : new String[] {"$toMillis", "$date", "$dayOfWeek", "$dateTrunc(\"x\", \"d\")"}) {
            String expression = function.contains("(") ? function.replace("\"x\"", "dossier.secret")
                    : function + "(dossier.secret)";
            assertThatThrownBy(() -> engine.evaluate(expression, Map.of("dossier", Map.of("secret", "TOPSECRET-VALUE"))))
                    .isInstanceOf(ExpressionEvaluationException.class)
                    .satisfies(e -> assertThat(e.getMessage()).doesNotContain("TOPSECRET").hasSizeLessThan(100));
        }
        assertThatThrownBy(() -> engine.evaluate("$dateAdd(\"2026-12-07\", dossier.secret)",
                Map.of("dossier", Map.of("secret", "TOPSECRET-VALUE"))))
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain("TOPSECRET"));
        assertThatThrownBy(() -> engine.evaluate("$dateDiff(\"2026-12-07\", \"2026-12-08\", dossier.secret)",
                Map.of("dossier", Map.of("secret", "TOPSECRET-VALUE"))))
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain("TOPSECRET"));
        assertThatThrownBy(() -> engine.evaluate("$date(\"2026-12-07T00:00:00Z\", dossier.secret)",
                Map.of("dossier", Map.of("secret", "TOPSECRET-VALUE"))))
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain("TOPSECRET"));
    }

    @Test
    void hugeAndMalformedInputsAreRefusedQuicklyWithTheFixedMessage() {
        String huge = "9".repeat(60_000);
        String[] inputs = {huge, "2026-12-07T20:47:08." + huge + "Z", "2026-12-07T20:47:08Z" + huge, "P" + huge + "D",
            "P1D".repeat(20_000), "PT" + "1S".repeat(30_000), "\u0000", "2026-12-07T20:47:08Z\n", "😀"};
        long start = System.nanoTime();
        for (String input : inputs) {
            Map<String, Object> context = Map.of("v", input);
            assertThatThrownBy(() -> engine.evaluate("$toMillis(v)", context))
                    .isInstanceOf(ExpressionEvaluationException.class)
                    .hasMessage("$toMillis: argument 1 is not a valid instant");
            assertThatThrownBy(() -> engine.evaluate("$dateAdd(\"2026-12-07\", v)", context))
                    .isInstanceOf(ExpressionEvaluationException.class)
                    .hasMessage("$dateAdd: argument 2 is not a valid duration");
        }
        assertThat((System.nanoTime() - start) / 1_000_000L).as("durée en ms").isLessThan(2_000);
    }

    @Test
    void unicodeDigitsAndSignsAreNotDigits() {
        for (String input : new String[] {"2026-12-07T20:47:08Z".replace('2', '٢'), "+2026-12-07", "２０２６-12-07"}) {
            Map<String, Object> context = Map.of("v", input);
            assertThatThrownBy(() -> engine.evaluate("$date(v)", context))
                    .hasMessage("$date: argument 1 is not a valid instant or date");
        }
    }

    @Test
    void dateFunctionsStayBoundToTheEngineAndCannotBeReplacedByANativeOne() {
        // Un utilisateur peut lier $toMillis dans son expression (variable utilisateur) : il ne sort pas du moteur borné.
        assertThat(engine.evaluate("($toMillis := function($x){ 1 }; $toMillis(\"x\"))", Map.of()).value())
                .isEqualTo(1L);
        assertThat(engine.evaluate("$dateAdd(\"2026-01-31\", \"P1M\")", Map.of()).value()).isEqualTo("2026-02-28");
    }
}
