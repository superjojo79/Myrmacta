package be.myrmacta.domain.document.port.out;

import java.util.Set;

/**
 * §192 — champs du dossier cités par le contenu d'un modèle de document : {@code ${dossierFields.x}},
 * {@code *{dossierFields.x}}, {@code #vars.dossierFields.x}, y compris imbriqués dans les arguments d'un utilitaire,
 * entités HTML décodées. Seul le premier segment après {@code dossierFields} compte ; un texte littéral entre
 * guillemets n'est pas une référence.
 */
@FunctionalInterface
public interface TemplateFieldReferences {

    /**
     * Noms cités sous {@code dossierFields}. Un contenu illisible ne lève jamais : il ne cite rien, et le bilan qui
     * l'appelle ne fait pas échouer pour autant.
     */
    Set<String> dossierFieldsIn(String htmlContent);
}
