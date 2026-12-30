package be.myrmacta.infrastructure.document;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * §192 — champs du dossier cités par un modèle : l'analyseur des expressions sûres est réutilisé
 * ({@code ${…}}, {@code *{…}}, {@code #vars.…}, arguments d'utilitaires imbriqués, inline {@code [[${…}]]},
 * entités HTML décodées). Une expression dans un commentaire ou un texte non évalué compte ; un alias
 * {@code th:with} n'est pas suivi.
 */
class SafeThymeleafFieldReferencesTest {

    private final SafeThymeleafFieldReferences extractor = new SafeThymeleafFieldReferences();

    @Test
    void seesDollarAndSelectionExpressionsAndOnlyTheFirstSegmentAfterDossierFields() {
        assertThat(extractor.dossierFieldsIn("<p th:text=\"${dossierFields.motfi}\"/>")).containsExactly("motfi");
        assertThat(extractor.dossierFieldsIn("<p th:text=\"*{dossierFields.motfi}\"/>")).containsExactly("motfi");
        assertThat(extractor.dossierFieldsIn("<p th:text=\"${dossierFields.adresse.rue}\"/>")).containsExactly("adresse");
        assertThat(extractor.dossierFieldsIn("<p th:text=\"${dossierFields.motfi} et ${dossierFields.motif}\"/>"))
                .containsExactlyInAnyOrder("motfi", "motif");
    }

    @Test
    void seesVarsDottedAccessAndNestedUtilityArguments() {
        assertThat(extractor.dossierFieldsIn("<p th:text=\"${#vars.dossierFields.motfi}\"/>")).containsExactly("motfi");
        assertThat(extractor.dossierFieldsIn("<p th:text=\"${#strings.toUpperCase(dossierFields.motfi)}\"/>"))
                .containsExactly("motfi");
        assertThat(extractor.dossierFieldsIn("<p th:text=\"${#strings.replace(dossierFields.a, dossierFields.b, '-')}\"/>"))
                .containsExactlyInAnyOrder("a", "b");
    }

    @Test
    void seesInlinedExpressionsAndDecodedHtmlEntities() {
        assertThat(extractor.dossierFieldsIn("Texte [[${dossierFields.motfi}]] en inline")).containsExactly("motfi");
        assertThat(extractor.dossierFieldsIn("<p th:text=\"&#36;{dossierFields.motfi}\"/>")).containsExactly("motfi");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "<p th:text=\"${'dossierFields.motfi'}\"/>",
            "<p th:text=\"${dossierFields}\"/>",
            "<p th:text=\"${motif}\"/>",
            "<p th:text=\"${dossier.fields.motfi}\"/>",
            "<p>dossierFields.motfi</p>",
            "<p th:text=\"${#strings.toUpperCase('dossierFields.motfi')}\"/>",
    })
    void ignoresLiteralsAndOtherVariables(String html) {
        assertThat(extractor.dossierFieldsIn(html)).isEmpty();
    }

    @Test
    void anUnreadableTemplateCitesNothingAndNeverThrows() {
        assertThat(extractor.dossierFieldsIn("<p th:text=\"${dossierFields.motfi\"/>")).isEmpty();
        assertThat(extractor.dossierFieldsIn("<p th:text=\"${new dossierFields()}\"/>")).isEmpty();
        assertThat(extractor.dossierFieldsIn("${dossierFields.motfi} puis ${pas une expression")).containsExactly("motfi");
        assertThat(extractor.dossierFieldsIn(null)).isEmpty();
    }

    @Test
    void anExpressionTheAnalyzerRefusesCitesNothing() {
        assertThat(extractor.dossierFieldsIn("<p th:text=\"${dossierFields.motfi + 1}\">x</p>")).isEmpty();
        assertThat(extractor.dossierFieldsIn("<p th:text=\"${dossierFields.motfi + 1} ${dossierFields.autre}\">x</p>"))
                .containsExactly("autre");
    }

    @Test
    void aTooDeeplyNestedExpressionCitesNothingAndNeverThrows() {
        StringBuilder nested = new StringBuilder();
        for (int i = 0; i < 30_000; i++) {
            nested.append("#strings.toUpperCase(");
        }
        nested.append("dossierFields.motfi");
        for (int i = 0; i < 30_000; i++) {
            nested.append(")");
        }
        // Le HTML porte l'entité &#36; : l'activation lit le brut (aucune expression vue), le bilan lit le décodé.
        // L'imbrication lève StackOverflowError à l'analyse : cette expression ne cite rien, les autres restent lues.
        String html = "<p th:text=\"&#36;{" + nested + "}\">x</p><p th:text=\"${dossierFields.autre}\">y</p>";
        assertThat(extractor.dossierFieldsIn(html)).containsExactly("autre");
    }
}
