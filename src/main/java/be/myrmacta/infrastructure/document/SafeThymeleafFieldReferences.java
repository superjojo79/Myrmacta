package be.myrmacta.infrastructure.document;

import be.myrmacta.domain.document.port.out.TemplateFieldReferences;
import java.util.Set;
import org.springframework.stereotype.Component;
import org.unbescape.html.HtmlEscape;

/**
 * §192 — réutilise l'analyseur des expressions sûres ({@link SafeThymeleafExpressionSupport}), pas une approximation
 * par expressions régulières. Le contenu est décodé des entités HTML comme le moteur le lit
 * ({@code &#36;{x}} vaut {@code ${x}}). Une expression dans un commentaire HTML ou un texte non évalué compte ; un
 * alias {@code th:with} n'est pas suivi.
 */
@Component
public class SafeThymeleafFieldReferences implements TemplateFieldReferences {

    @Override
    public Set<String> dossierFieldsIn(String htmlContent) {
        if (htmlContent == null || htmlContent.isBlank()) {
            return Set.of();
        }
        return SafeThymeleafExpressionSupport.dossierFieldReferences(HtmlEscape.unescapeHtml(htmlContent));
    }
}
