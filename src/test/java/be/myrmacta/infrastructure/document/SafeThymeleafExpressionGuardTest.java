package be.myrmacta.infrastructure.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;
import org.thymeleaf.context.IContext;
import org.thymeleaf.exceptions.TemplateProcessingException;

/**
 * Mutants de l'évaluateur borné : résultat exact, refus précis, et branches inatteignables par un gabarit
 * (conversions de types que Thymeleaf n'appelle pas) exercées directement pour qu'un retour remplacé échoue.
 */
@ExtendWith(BoundedTestExecution.class)
class SafeThymeleafExpressionGuardTest {

    private static final ExpressionLimits LIMITS = new ExpressionLimits(100, 100, 100_000L, 60_000L);

    @Test
    void digitsAtBothEndsOfTheRange_areStillAddedAsNumbers() {
        assertThat(rendered("${a}+${b}", Map.of("a", "0", "b", "1"))).contains(">1<");
        assertThat(rendered("${a}+${b}", Map.of("a", "9", "b", "1"))).contains(">10<");
        assertThat(rendered("${a}+${b}", Map.of("a", "+10", "b", "1"))).contains(">11<");
        assertThat(rendered("${a}+${b}", Map.of("a", "-3", "b", "1"))).contains(">-2<");
    }

    @Test
    void onlyARealNumber_staysAPlainString() {
        assertThat(SafeThymeleafExpressionSupport.evaluate(new Context(), "''", LIMITS)).isNotInstanceOf(String.class);
        assertThat(SafeThymeleafExpressionSupport.evaluate(new Context(), "'1a'", LIMITS)).isNotInstanceOf(String.class);
        assertThat(SafeThymeleafExpressionSupport.evaluate(new Context(), "'+'", LIMITS)).isNotInstanceOf(String.class);
        assertThat(SafeThymeleafExpressionSupport.evaluate(new Context(), "'0'", LIMITS)).isInstanceOf(String.class);
        assertThat(SafeThymeleafExpressionSupport.evaluate(new Context(), "'9'", LIMITS)).isInstanceOf(String.class);
    }

    @Test
    void aStringThatIsNotANumber_staysMetered_andIsNotAdded() {
        assertThat(rendered("${a}+${b}", Map.of("a", "1a", "b", "1"))).contains(">1a1<");
        assertThat(rendered("${a}+${b}", Map.of("a", "+", "b", "1"))).contains(">+1<");
        assertThat(rendered("${a}+${b}", Map.of("a", "", "b", "x"))).contains(">x<");
        assertThat(rendered("${a}+${b}", Map.of("a", " 1", "b", "2"))).contains("> 12<");
    }

    @Test
    void aMeteredText_exposesTheUnderlyingCharacters() {
        Object hello = SafeThymeleafExpressionSupport.evaluate(new Context(), "'hello'", LIMITS);
        Object again = SafeThymeleafExpressionSupport.evaluate(new Context(), "'hello'", LIMITS);
        Object other = SafeThymeleafExpressionSupport.evaluate(new Context(), "'world'", LIMITS);

        assertThat(hello).isNotInstanceOf(String.class);
        CharSequence text = (CharSequence) hello;
        assertThat(text.length()).isEqualTo(5);
        assertThat(text.charAt(1)).isEqualTo('e');
        assertThat(text.subSequence(1, 4)).isEqualTo("ell");
        assertThat(hello).isEqualTo(again).isEqualTo("hello").isNotEqualTo(other).isNotEqualTo(null);
        assertThat(hello.hashCode()).isEqualTo("hello".hashCode());
        assertThat(hello.toString()).isEqualTo("hello");
    }

    @Test
    void aLiteralNumber_keepsItsValue() {
        assertThat(SafeThymeleafExpressionSupport.evaluate(new Context(), "1.5")).isEqualTo(1.5d);
        assertThat(SafeThymeleafExpressionSupport.evaluate(new Context(), "5.25")).isEqualTo(5.25d);
        assertThat(SafeThymeleafExpressionSupport.evaluate(new Context(), "0")).isEqualTo(0);
        assertThat(SafeThymeleafExpressionSupport.evaluate(new Context(), "9")).isEqualTo(9);
        assertThatThrownBy(() -> SafeThymeleafExpressionSupport.evaluate(new Context(), "5."))
                .isInstanceOf(TemplateProcessingException.class)
                .hasMessage("Unsupported Thymeleaf expression: 5.");
    }

    @Test
    void escapesAndDoubledQuotes_decodeToTheExactText() {
        assertThat(SafeThymeleafExpressionSupport.evaluate(new Context(), "'a\\\\b'")).isEqualTo("a\\b");
        assertThat(SafeThymeleafExpressionSupport.evaluate(new Context(), "'it'''")).isEqualTo("it'");
        assertThat(SafeThymeleafExpressionSupport.evaluate(new Context(), "\"a\\\"b\"")).isEqualTo("a\"b");
    }

    @Test
    void aTypeAccess_isRefusedBeforeAnyLookup() {
        assertThatThrownBy(() -> SafeThymeleafExpressionSupport.evaluate(new Context(), "T(java.lang.Runtime)"))
                .isInstanceOf(TemplateProcessingException.class)
                .hasMessage("Unsupported Thymeleaf expression: T(java.lang.Runtime)");
        Context context = new Context();
        context.setVariable("T", Map.of("x", "t-variable"));
        assertThat(SafeThymeleafExpressionSupport.evaluate(context, "T.x")).isEqualTo("t-variable");
    }

    @Test
    void utilityMethodsThatReachTheRuntime_areRefused() {
        for (String raw : List.of(
                "#strings.getClass()",
                "#strings.wait()",
                "#strings.notify()",
                "#strings.notifyAll()",
                "#strings.class()",
                "#dates.getClass()")) {
            String blocked = raw.substring(raw.indexOf('.') + 1, raw.length() - 2);
            assertThatThrownBy(() -> SafeThymeleafExpressionSupport.evaluate(new Context(), raw))
                    .as(raw)
                    .isInstanceOf(TemplateProcessingException.class)
                    .hasMessage("Unsupported Thymeleaf expression: " + blocked);
        }
    }

    @Test
    void aNullLocale_isReadAsRoot() {
        IContext context = new IContext() {
            @Override
            public Locale getLocale() {
                return null;
            }

            @Override
            public boolean containsVariable(String name) {
                return false;
            }

            @Override
            public Set<String> getVariableNames() {
                return Set.of();
            }

            @Override
            public Object getVariable(String name) {
                return null;
            }
        };

        assertThat(SafeThymeleafExpressionSupport.evaluate(context, "#strings.toUpperCase('ab')")).isEqualTo("AB");
    }

    @Test
    void repeatOfZero_isEmpty_andALongerReplacement_staysWithinTheExactCeiling() {
        assertThat(SafeThymeleafExpressionSupport.evaluate(new Context(), "#strings.repeat('a',0)", LIMITS))
                .isEqualTo("");
        ExpressionLimits tight = new ExpressionLimits(100, 6, 100_000L, 60_000L);
        assertThat(SafeThymeleafExpressionSupport.evaluate(new Context(), "#strings.replace('aaaa','aa','bbb')", tight))
                .isEqualTo("bbbbbb");
        Context items = new Context();
        items.setVariable("items", List.of("a", "b", "c", "d", "e", "f"));
        assertThatThrownBy(() -> SafeThymeleafExpressionSupport.evaluate(
                        items, "#lists.sort(items)", new ExpressionLimits(100, 5, 100_000L, 60_000L)))
                .isInstanceOf(TemplateProcessingException.class)
                .hasMessageContaining("collection larger than 5 elements");
    }

    @Test
    void aKeywordWithASpaceBeforeTheDot_isAProperty() {
        Context context = new Context();
        context.setVariable("true", Map.of("x", "from-variable"));
        assertThat(SafeThymeleafExpressionSupport.evaluate(context, "true .x")).isEqualTo("from-variable");
    }

    @Test
    void aBackslashOutsideAString_doesNotSwallowTheClosingBrace() {
        assertThat(SafeThymeleafExpressionSupport.extractVariableExpressions("${a\\}x}")).containsExactly("a\\");
    }

    @Test
    void anIntegerArgument_isNotReplacedByZero() {
        assertThat(SafeThymeleafExpressionSupport.evaluate(new Context(), "#strings.substring('abcdef', 2)"))
                .isEqualTo("cdef");
        assertThat(SafeThymeleafExpressionSupport.evaluate(new Context(), "#strings.substring('abcdef', 1, 3)"))
                .isEqualTo("bc");
        assertThat((Object[]) SafeThymeleafExpressionSupport.evaluate(
                        new Context(), "#numbers.sequence(1,4)", LIMITS))
                .containsExactly(1, 2, 3, 4);
    }

    @Test
    void bothExpressions_areExtractedInOrder() {
        assertThat(SafeThymeleafExpressionSupport.extractVariableExpressions("${a}${b}")).containsExactly("a", "b");
        assertThat(SafeThymeleafExpressionSupport.extractVariableExpressions("${a} *{b}")).containsExactly("a", "b");
    }

    @Test
    void boxingAndNarrowing_coverEveryPrimitive() throws Exception {
        Class<?> parser = parserClass();
        Method box = method(parser, "box", Class.class);
        assertThat(call(box, int.class)).isEqualTo(Integer.class);
        assertThat(call(box, long.class)).isEqualTo(Long.class);
        assertThat(call(box, double.class)).isEqualTo(Double.class);
        assertThat(call(box, float.class)).isEqualTo(Float.class);
        assertThat(call(box, short.class)).isEqualTo(Short.class);
        assertThat(call(box, byte.class)).isEqualTo(Byte.class);
        assertThat(call(box, boolean.class)).isEqualTo(Boolean.class);
        assertThat(call(box, char.class)).isEqualTo(Character.class);
        assertThat(call(box, String.class)).isEqualTo(String.class);
        assertThat(call(box, void.class)).isEqualTo(void.class);

        Method narrow = method(parser, "narrow", Number.class, int.class, int.class);
        assertThat(call(narrow, 0, 0, 10)).isEqualTo(0);
        assertThat(call(narrow, 10, 0, 10)).isEqualTo(10);
        assertThatThrownBy(() -> call(narrow, -1, 0, 10))
                .isInstanceOf(TemplateProcessingException.class)
                .hasMessageContaining("numeric argument out of range");
        assertThatThrownBy(() -> call(narrow, 11, 0, 10))
                .isInstanceOf(TemplateProcessingException.class)
                .hasMessageContaining("numeric argument out of range");

        Method coerce = method(parser, "coerce", Class.class, Object.class);
        assertThat(call(coerce, long.class, 5)).isEqualTo(5L);
        assertThat(call(coerce, double.class, 2)).isEqualTo(2.0d);
        assertThat(call(coerce, float.class, 1.25d)).isEqualTo(1.25f);
        assertThat(call(coerce, short.class, 3)).isEqualTo((short) 3);
        assertThat(call(coerce, byte.class, 4)).isEqualTo((byte) 4);
        assertThat(call(coerce, int.class, 6)).isEqualTo(6);
        assertThat(call(coerce, Integer.class, 7)).isEqualTo(7);
        assertThat(call(coerce, String.class, "ab")).isEqualTo("ab");
        assertThat(call(coerce, Object.class, "obj")).isEqualTo("obj");
        assertThat(call(coerce, List.class, List.of("a"))).isEqualTo(List.of("a"));
        Date date = Date.from(Instant.parse("2026-06-15T12:00:00Z"));
        assertThat(call(coerce, Date.class, date)).isEqualTo(date);
        assertThat(call(coerce, Date.class, Instant.parse("2026-06-15T12:00:00Z"))).isEqualTo(date);
        assertThat(call(coerce, String.class, null)).isNull();
        assertThatThrownBy(() -> call(coerce, int.class, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("null primitive");
        assertThatThrownBy(() -> call(coerce, String.class, 5))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Cannot coerce");
        assertThatThrownBy(() -> call(coerce, Integer.class, "abc"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Cannot coerce");
        assertThatThrownBy(() -> call(coerce, String.class, List.of("a")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Cannot coerce");
        assertThat(call(coerce, java.util.ArrayList.class, List.of("a"))).isEqualTo(List.of("a"));

        Method intArg = method(parser, "intArg", List.class, int.class);
        assertThatThrownBy(() -> call(intArg, List.of(1), 1))
                .isInstanceOf(TemplateProcessingException.class)
                .hasMessageContaining("numeric argument expected");

        Method readProperty = SafeThymeleafExpressionSupport.class.getDeclaredMethod(
                "readProperty", Object.class, String.class, String.class);
        readProperty.setAccessible(true);
        assertThatThrownBy(() -> call(readProperty, Map.of("class", "x"), "class", "a.class"))
                .isInstanceOf(TemplateProcessingException.class)
                .hasMessage("Unsupported Thymeleaf expression: class");
    }

    @Test
    void aParenthesisedProperty_isRefusedBeforeTheGetterRuns() {
        Context context = new Context();
        context.setVariable("bean", new Object() {
            public String getName() {
                throw new IllegalStateException("getter-ran");
            }
        });

        assertThatThrownBy(() -> SafeThymeleafExpressionSupport.evaluate(context, "bean.name ()"))
                .isInstanceOf(TemplateProcessingException.class)
                .hasMessage("Unsupported Thymeleaf expression: bean.name ()")
                .hasMessageNotContaining("getter-ran");
    }

    private static String rendered(String expression, Map<String, Object> model) {
        TemplateEngine engine = SafeHtmlTemplateEngineFactory.htmlStringEngine(LIMITS);
        Context context = new Context();
        context.setVariables(model);
        return engine.process("<p th:text=\"" + expression + "\">x</p>", context);
    }

    private static Class<?> parserClass() {
        for (Class<?> type : SafeThymeleafExpressionSupport.class.getDeclaredClasses()) {
            if ("Parser".equals(type.getSimpleName())) {
                return type;
            }
        }
        throw new IllegalStateException("Parser introuvable");
    }

    private static Method method(Class<?> type, String name, Class<?>... parameters) throws NoSuchMethodException {
        Method found = type.getDeclaredMethod(name, parameters);
        found.setAccessible(true);
        return found;
    }

    private static Object call(Method method, Object... args) {
        try {
            return method.invoke(null, args);
        } catch (InvocationTargetException ex) {
            if (ex.getCause() instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (ex.getCause() instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException(ex.getCause());
        } catch (IllegalAccessException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
