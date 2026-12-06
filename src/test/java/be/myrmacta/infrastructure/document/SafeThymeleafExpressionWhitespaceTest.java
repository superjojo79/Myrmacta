package be.myrmacta.infrastructure.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.thymeleaf.context.Context;

/** Les blancs tolérés par l'analyseur borné : chacun a une assertion exacte, aucun ne dépend d'un délai (issue #189). */
@ExtendWith(BoundedTestExecution.class)
class SafeThymeleafExpressionWhitespaceTest {

    private static Context context() {
        Context context = new Context();
        context.setVariable("title", "ab");
        context.setVariable("bean", Map.of("key", "v", "inner", Map.of("deep", 7)));
        context.setVariable("items", List.of("a"));
        return context;
    }

    private static Object eval(String raw) {
        return SafeThymeleafExpressionSupport.evaluate(context(), raw);
    }

    @Test
    void leadingAndTrailingBlanksAroundALiteralAreIgnored() {
        assertThat(eval("  'a'")).isEqualTo("a");
        assertThat(eval("'a'  ")).isEqualTo("a");
        assertThat(eval("\t42 \n")).isEqualTo(42);
        assertThat(eval(" title ")).isEqualTo("ab");
    }

    @Test
    void blanksAroundThePropertyDotsAreIgnored() {
        assertThat(eval("bean . key")).isEqualTo("v");
        assertThat(eval("bean.\n key")).isEqualTo("v");
        assertThat(eval("bean .inner. deep ")).isEqualTo(7);
        assertThat(eval("#vars . title")).isEqualTo("ab");
    }

    @Test
    void blanksInsideAUtilityCallAreIgnored() {
        assertThat(eval("#strings.concat( 'x' , title )")).isEqualTo("xab");
        assertThat(eval("#strings . concat ( 'x' ,   title )")).isEqualTo("xab");
        assertThat(eval("#lists.isEmpty( items )")).isEqualTo(false);
    }

    @Test
    void aTrailingGarbageAfterTheExpressionIsRefused() {
        assertThatThrownBy(() -> eval("'a' b")).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> eval("title .")).isInstanceOf(RuntimeException.class);
    }
}
