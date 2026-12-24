package be.myrmacta.infrastructure.document;

import java.util.List;
import java.util.Optional;
import org.thymeleaf.exceptions.TemplateProcessingException;

/**
 * Registre §191 — la raison d'un rendu en échec, quand elle vient de notre évaluateur : elle cite l'expression écrite dans
 * le modèle, jamais une valeur. Les autres messages (Thymeleaf, bibliothèques) peuvent recopier des données ou le modèle.
 */
public final class TemplateFailureReason {

    private static final List<String> SAFE = List.of(
            "Unknown template variable: ",
            "Unknown template property: ",
            "Unsupported Thymeleaf expression: ",
            ExpressionLimits.COST_MESSAGE);

    private static final int MAX_DEPTH = 10;

    private TemplateFailureReason() {}

    public static Optional<String> of(Throwable failure) {
        Throwable cause = failure;
        for (int depth = 0; cause != null && depth < MAX_DEPTH; depth++, cause = cause.getCause()) {
            String message = cause.getMessage();
            if (cause instanceof TemplateProcessingException && message != null && SAFE.stream().anyMatch(message::startsWith)) {
                // Thymeleaf ajoute le modèle entier à la suite : on s'arrête avant.
                int template = message.indexOf(" (template: ");
                return Optional.of(template < 0 ? message : message.substring(0, template));
            }
        }
        return Optional.empty();
    }
}
