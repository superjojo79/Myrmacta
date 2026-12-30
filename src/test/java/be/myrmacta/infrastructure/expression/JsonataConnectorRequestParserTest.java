package be.myrmacta.infrastructure.expression;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.domain.expression.model.ExpressionLimits;
import be.myrmacta.domain.parcours.model.InvalidParcoursException;
import be.myrmacta.domain.parcours.model.RequestNode;
import com.dashjoin.jsonata.Jsonata;
import java.time.Clock;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * TODO #315 / registre §194 (D-PARCOURS-HTTP) — l'adaptateur du port d'analyse d'une requête : l'arbre JSONata est
 * relevé sans évaluation, les littéraux sont dés-échappés, les concatérations aplaties, les clés calculées restent
 * calculées, les valeurs calculées portent leurs enfants (un littéral n'est jamais caché). Une erreur de syntaxe
 * est refusée avec un message neutre (jamais la valeur ni l'expression).
 */
class JsonataConnectorRequestParserTest {

    private final JsonataConnectorRequestParser parser = new JsonataConnectorRequestParser();
    /** Avec la validation bornée du moteur (relecture #315, N8) : regex et profondeur refusées ici aussi. */
    private final JsonataConnectorRequestParser bounded =
            new JsonataConnectorRequestParser(new JsonataExpressionEngine(ExpressionLimits.DEFAULTS, Clock.systemUTC()));

    @Test
    void anObjectLiteralGivesItsEntriesInOrderWithUnescapedLiterals() {
        RequestNode.Obj obj = (RequestNode.Obj) parser.parse(
                "{'headers': {'Author\\u0069zation': 'Bearer x'}, 'path': '/users/' & id}");
        assertThat(obj.entries()).hasSize(2);
        RequestNode.Entry headers = obj.entries().get(0);
        assertThat(headers.key()).isEqualTo(new RequestNode.Str("headers"));
        RequestNode.Obj headerNames = (RequestNode.Obj) headers.value();
        // l'échappement backslash-u est décodé par l'analyseur lexical : la clé est un littéral lisible
        assertThat(headerNames.entries().get(0).key()).isEqualTo(new RequestNode.Str("Authorization"));
        RequestNode.Entry path = obj.entries().get(1);
        RequestNode.Concat concat = (RequestNode.Concat) path.value();
        assertThat(concat.parts().get(0)).isEqualTo(new RequestNode.Str("/users/"));
        assertThat(concat.parts().get(1)).isInstanceOf(RequestNode.Computed.class);
    }

    @Test
    void computedKeysAndValuesStayComputedAndCarryTheirChildren() {
        RequestNode.Obj obj = (RequestNode.Obj) parser.parse("{'hea' & 'ders': (dossier.headers), 'url': dossier.url}");
        assertThat(obj.entries().get(0).key()).isInstanceOf(RequestNode.Concat.class);
        // un bloc entre parenthèses reste calculé, mais son contenu reste visible
        RequestNode.Computed block = (RequestNode.Computed) obj.entries().get(0).value();
        assertThat(block.children()).isNotEmpty();
        // un chemin enraciné dans le dossier est une lecture : la valeur ne vient pas du parcours
        assertThat(obj.entries().get(1).value()).isEqualTo(new RequestNode.Read("dossier.url"));
        // un littéral dans un tableau reste visible (relecture #315, point 4)
        RequestNode.Computed array = (RequestNode.Computed) ((RequestNode.Obj) parser.parse("{'body': ['x']}"))
                .entries().get(0).value();
        assertThat(array.children()).containsExactly(new RequestNode.Str("x"));
        // un objet littéral dans un $merge garde ses paires, un littéral dans un appel reste visible
        RequestNode.Computed merge = (RequestNode.Computed) ((RequestNode.Obj) parser.parse("{'body': $merge([{'password': 'x'}])}"))
                .entries().get(0).value();
        assertThat(merge.children().stream().anyMatch(c -> c instanceof RequestNode.Obj)).isTrue();
        RequestNode.Computed call = (RequestNode.Computed) ((RequestNode.Obj) ((RequestNode.Obj) parser
                .parse("{'body': {'password': $string('x')}}")).entries().get(0).value()).entries().get(0).value();
        assertThat(call.children()).isNotEmpty();
    }

    @Test
    void aCommentDoesNotShiftTheTreeAndAnInvalidExpressionIsRefusedWithANeutralMessage() {
        // le contournement prouvé par la revue : l'apostrophe d'un commentaire ne décale plus rien
        RequestNode.Obj obj = (RequestNode.Obj) parser.parse("/* l'appel */ {'headers': {'Authorization': 'Bearer x'}}");
        RequestNode.Obj headers = (RequestNode.Obj) obj.entries().get(0).value();
        assertThat(headers.entries().get(0).key()).isEqualTo(new RequestNode.Str("Authorization"));

        assertThatThrownBy(() -> parser.parse("{'headers': {'X': }"))
                .isInstanceOf(InvalidParcoursException.class)
                .hasMessageContaining("not a valid expression")
                .hasMessageNotContaining("headers");
    }

    /**
     * Relecture #315 (N1) — contre-vérification : pour chaque contournement connu, soit la forme est refusée par le
     * contrôle « aucun secret » (racine non objet littéral simple, ou clé de premier niveau calculée), soit toutes
     * les clés que le moteur produit en évaluant l'expression sont vues par l'analyse. L'analyse peut en voir
     * davantage (un regroupement évalué écrase une clé) : c'est un sur-ensemble, jamais un trou.
     */
    @Test
    void theAnalysisSeesEveryKeyTheEngineProducesOnKnownBypasses() {
        for (String expression : List.of(
                "{'a':'b'}{'headers': {'Authorization': 'x'}}", // regroupement à la racine
                "{'headers': {'A':'b'}{'Authorization': 'x'}}", // regroupement sous headers
                "{'head' & 'ers': {'Authorization': 'x'}}", // clé de premier niveau calculée
                "{'body': {'password': ('x')}}", // littéral entre parenthèses
                "{'body': {'password': ['x']}}", // littéral dans un tableau
                "{'body': $merge([{'password': 'x'}])}", // objet dans un $merge
                "c ? {'body': {'password': 'x'}} : {}", // racine choisie par une condition
                "{'body': {'password': $string('x')}}", // littéral dans un appel
                "{'query': [{'api_key': 'x'}]}", // objet dans un tableau de query
                "{'body': {'pass' & 'word': 'x'}}")) { // clé calculée au fond de l'arbre
            RequestNode parsed = parser.parse(expression);
            boolean refusedShape = !(parsed instanceof RequestNode.Obj obj)
                    || obj.entries().stream().anyMatch(entry -> !(entry.key() instanceof RequestNode.Str))
                    || hasComputedKey(parsed);
            if (refusedShape) {
                continue; // la forme est refusée par ConnectorRequestSecrets : aucune clé ne peut y échapper
            }
            Set<String> analyzed = new LinkedHashSet<>();
            collectKeys(parsed, analyzed);
            Set<String> produced = new LinkedHashSet<>();
            collectKeys(evaluate(expression), produced);
            assertThat(analyzed).as("clés vues par l'analyse pour : %s", expression).containsAll(produced);
        }
    }

    /** Relecture #315 (N8/N3) : la validation bornée du moteur s'applique à la requête, sans dupliquer ses règles. */
    @Test
    void theBoundedEngineValidationAppliesToRequests() {
        assertThatThrownBy(() -> bounded.parse("{'a': /x/}"))
                .isInstanceOf(InvalidParcoursException.class)
                .hasMessageContaining("not an accepted expression")
                .hasMessageContaining("regular expression");
        // une imbrication trop profonde est refusée proprement : jamais un débordement de pile, jamais un 500
        assertThatThrownBy(() -> bounded.parse("[".repeat(999) + "]".repeat(999)))
                .isInstanceOf(InvalidParcoursException.class)
                .hasMessageContaining("too complex");
    }

    // ---- assistants ---------------------------------------------------------------------------------------------

    private static Object evaluate(String expression) {
        Jsonata jsonata = Jsonata.jsonata(expression);
        return jsonata.evaluate(Map.of(), jsonata.createFrame());
    }

    /** Vrai si un objet de l'arbre (à n'importe quelle profondeur) porte une clé calculée : forme refusée. */
    private static boolean hasComputedKey(RequestNode node) {
        return switch (node) {
            case RequestNode.Obj(var entries) -> entries.stream()
                    .anyMatch(entry -> !(entry.key() instanceof RequestNode.Str) || hasComputedKey(entry.value()));
            case RequestNode.Concat(var parts) -> parts.stream().anyMatch(JsonataConnectorRequestParserTest::hasComputedKey);
            case RequestNode.Computed(var children) -> children.stream().anyMatch(JsonataConnectorRequestParserTest::hasComputedKey);
            default -> false;
        };
    }

    /** Les clés littérales vues par l'analyse, partout dans l'arbre (y compris les enfants d'un calcul). */
    private static void collectKeys(RequestNode node, Set<String> keys) {
        switch (node) {
            case RequestNode.Obj(var entries) -> {
                for (RequestNode.Entry entry : entries) {
                    if (entry.key() instanceof RequestNode.Str(var key)) {
                        keys.add(key);
                    }
                    collectKeys(entry.value(), keys);
                }
            }
            case RequestNode.Concat(var parts) -> parts.forEach(part -> collectKeys(part, keys));
            case RequestNode.Computed(var children) -> children.forEach(child -> collectKeys(child, keys));
            default -> { }
        }
    }

    /** Les clés que le moteur produit, partout dans le résultat évalué. */
    private static void collectKeys(Object value, Set<String> keys) {
        if (value instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                keys.add(String.valueOf(entry.getKey()));
                collectKeys(entry.getValue(), keys);
            }
        } else if (value instanceof List<?> list) {
            list.forEach(item -> collectKeys(item, keys));
        }
    }
}
