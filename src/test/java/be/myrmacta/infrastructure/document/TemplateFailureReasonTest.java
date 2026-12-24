package be.myrmacta.infrastructure.document;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.thymeleaf.exceptions.TemplateProcessingException;

/** Registre §191 : seule la raison de notre évaluateur est recopiée, sans le modèle que Thymeleaf y ajoute. */
class TemplateFailureReasonTest {

    @Test
    void keepsTheExpressionAndDropsTheTemplate() {
        var failure = new TemplateProcessingException("Unknown template variable: x (template: \"<p/>\" - line 1, col 4)");

        assertThat(TemplateFailureReason.of(failure)).contains("Unknown template variable: x");
    }

    @Test
    void keepsAReasonWithoutTemplateAsItIs() {
        var failure = new TemplateProcessingException("Unknown template property: a.b");

        assertThat(TemplateFailureReason.of(failure)).contains("Unknown template property: a.b");
    }

    @Test
    void ignoresAnotherMessageOrAnotherKindOfException() {
        assertThat(TemplateFailureReason.of(new TemplateProcessingException("valeur-sensible"))).isEmpty();
        assertThat(TemplateFailureReason.of(new IllegalStateException("Unknown template variable: x"))).isEmpty();
        assertThat(TemplateFailureReason.of(new TemplateProcessingException(null))).isEmpty();
        assertThat(TemplateFailureReason.of(null)).isEmpty();
    }

    @Test
    void looksDownTheCausesUpToTheBound() {
        assertThat(TemplateFailureReason.of(wrapped(9))).contains("Unknown template variable: x");
        assertThat(TemplateFailureReason.of(wrapped(10))).isEmpty();
    }

    private static Throwable wrapped(int wrappers) {
        Throwable failure = new TemplateProcessingException("Unknown template variable: x");
        for (int i = 0; i < wrappers; i++) {
            failure = new IllegalStateException("enveloppe", failure);
        }
        return failure;
    }
}
