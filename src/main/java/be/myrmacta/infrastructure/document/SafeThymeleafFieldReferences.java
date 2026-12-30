package be.myrmacta.infrastructure.document;

import be.myrmacta.domain.document.port.out.TemplateFieldReferences;
import java.util.Set;
import org.springframework.stereotype.Component;
import org.unbescape.html.HtmlEscape;

/**
 * §192 — réutilise l'analyseur des expressions sûres ({@link SafeThymeleafExpressionSupport}) : les formes vues sont
 * exactement celles que le rendu évalue, pas une approximation par expressions régulières. Le contenu est décodé des
 * entités HTML comme le moteur le lit ({@code &#36;{x}} vaut {@code ${x}}).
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
