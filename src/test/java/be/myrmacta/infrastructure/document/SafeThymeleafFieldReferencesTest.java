package be.myrmacta.infrastructure.document;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * §192 — champs du dossier cités par un modèle : l'analyseur des expressions sûres est réutilisé, donc les formes vues
 * sont celles que le rendu évalue ({@code ${…}}, {@code *{…}}, {@code #vars.…}, arguments d'utilitaires imbriqués,
 * inline {@code [[${…}]]}, entités HTML décodées).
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
        assertThat(extractor.dossierFieldsIn("${dossierFields.motfi} puis ${pas une expression")).isEmpty();
        assertThat(extractor.dossierFieldsIn(null)).isEmpty();
    }
}
