package be.myrmacta.domain.document.port.out;

import be.myrmacta.domain.document.model.TemplateProcessingException;
import java.util.Map;

@FunctionalInterface
public interface HtmlTemplateProcessor {

    /**
     * Merges Thymeleaf HTML with variables (full evaluation).
     *
     * @throws TemplateProcessingException when evaluation fails
     */
    String process(String htmlContent, Map<String, Object> variables) throws TemplateProcessingException;

    /** @param locale langue du gabarit (étiquette BCP 47), ou {@code null} pour celle du tenant : elle écrit les montants. */
    default String process(String htmlContent, Map<String, Object> variables, String locale) throws TemplateProcessingException {
        return process(htmlContent, variables);
    }
}
