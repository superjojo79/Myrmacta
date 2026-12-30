package be.myrmacta.infrastructure.expression;

import be.myrmacta.domain.expression.model.InvalidExpressionException;
import be.myrmacta.domain.expression.port.out.ExpressionEnginePort;
import be.myrmacta.domain.parcours.model.InvalidParcoursException;
import be.myrmacta.domain.parcours.model.RequestNode;
import be.myrmacta.domain.parcours.port.out.ConnectorRequestParser;
import com.dashjoin.jsonata.AstInspector;
import com.dashjoin.jsonata.JException;
import java.util.ArrayList;
import java.util.List;

/**
 * TODO #315 / registre §194 (D-PARCOURS-HTTP) — implémentation du port d'analyse d'une requête de connecteur :
 * l'arbre syntaxique JSONata, relevé par {@link AstInspector#snapshot} <b>sans évaluer l'expression</b>. Les
 * littéraux arrivent déjà dés-échappés par l'analyseur lexical (un échappement backslash-u ne masque plus une clé) ;
 * un objet littéral simple porte ses paires clé/valeur dans l'ordre d'écriture ; une concatération binary &amp; est
 * aplatie ; un chemin enraciné dans une valeur du contexte ({@code dossier}, une variable, {@code connectorResult},
 * {@code now}) devient une lecture ({@code Read}) ; tout le
 * reste est calculé mais <b>porte ses enfants</b> : un littéral dans un tableau, un appel, une condition ou un
 * {@code $merge} reste visible pour le contrôle « aucun secret » (relecture #315, point 4).
 *
 * <p>La validation bornée du moteur d'expressions ({@link ExpressionEnginePort#validate}) est appelée d'abord, sans
 * être dupliquée (relecture #315, N8) : une regex littérale ou une imbrication trop profonde est refusée ici comme
 * elle l'est partout ailleurs — y compris par la même borne de profondeur, sans attendre un débordement de pile.
 * Une erreur de syntaxe est refusée avec un message neutre : ni la valeur ni l'expression fautive ne sont recopiées.
 */
public final class JsonataConnectorRequestParser implements ConnectorRequestParser {

    private final ExpressionEnginePort engine;

    /** Sans moteur : les tests du domaine n'ont pas besoin de la validation bornée, seulement de l'analyse de l'arbre. */
    public JsonataConnectorRequestParser() {
        this(null);
    }

    public JsonataConnectorRequestParser(ExpressionEnginePort engine) {
        this.engine = engine;
    }

    @Override
    public RequestNode parse(String expression) {
        if (engine != null) {
            try {
                engine.validate(expression);
            } catch (InvalidExpressionException e) {
                throw new InvalidParcoursException("connectorRequest is not an accepted expression (" + e.getMessage() + ")");
            }
        }
        try {
            return toNode(AstInspector.snapshot(expression));
        } catch (JException e) {
            throw new InvalidParcoursException(
                    "connectorRequest is not a valid expression (" + AstInspector.neutralMessage(e) + ")");
        } catch (StackOverflowError e) {
            // même message que la borne de profondeur du moteur (relecture #315, N3) : refus propre, pas un 500
            throw new InvalidParcoursException("connectorRequest is too complex (expression is nested too deeply)");
        }
    }

    private static RequestNode toNode(AstInspector.Snapshot node) {
        if (node == null) {
            return new RequestNode.Computed(List.of());
        }
        // objet littéral simple : uniquement des paires clé/valeur — aucun regroupement {…}{…}, prédicat ou tri
        if (isPlainObject(node)) {
            return new RequestNode.Obj(entries(node));
        }
        // littéral de chaîne, de nombre ou de booléen
        if ("string".equals(node.type()) || "number".equals(node.type()) || "value".equals(node.type())) {
            return new RequestNode.Str(node.value());
        }
        // un chemin enraciné dans une valeur du contexte : une valeur lue, pas portée par le parcours
        if ("path".equals(node.type()) && rootedAtContextValue(node)) {
            String text = pathText(node);
            if (text != null) {
                return new RequestNode.Read(text);
            }
        }
        // concaténation : aplatie en liste de parties, l'ordre d'écriture est conservé
        if ("binary".equals(node.type()) && "&".equals(node.value()) && node.children().size() == 2) {
            List<RequestNode> parts = new ArrayList<>();
            flattenConcat(node, parts);
            return new RequestNode.Concat(parts);
        }
        // tout le reste : calculé, mais son contenu reste inspecté, à plat — un calcul imbriqué (un appel dans un
        // tableau, un objet dans un $merge) n'y cache rien : ses propres enfants remontent d'un niveau
        List<RequestNode> children = new ArrayList<>();
        for (AstInspector.Snapshot child : node.children()) {
            RequestNode parsed = toNode(child);
            if (parsed instanceof RequestNode.Computed nested) {
                children.addAll(nested.children());
            } else {
                children.add(parsed);
            }
        }
        if (!node.objectEntries().isEmpty()) {
            children.add(new RequestNode.Obj(entries(node)));
        }
        return new RequestNode.Computed(children);
    }

    /** Un objet littéral sans autre attribut que ses paires : pas de regroupement, prédicat, étape ni tri. */
    private static boolean isPlainObject(AstInspector.Snapshot node) {
        return "unary".equals(node.type()) && "{".equals(node.value())
                && node.attributes().stream().allMatch(a -> a.equals("lhsObject"));
    }

    private static List<RequestNode.Entry> entries(AstInspector.Snapshot node) {
        return node.objectEntries().stream()
                .map(pair -> new RequestNode.Entry(toNode(pair[0]), toNode(pair[1])))
                .toList();
    }

    private static void flattenConcat(AstInspector.Snapshot node, List<RequestNode> parts) {
        if ("binary".equals(node.type()) && "&".equals(node.value()) && node.children().size() == 2) {
            flattenConcat(node.children().get(0), parts);
            flattenConcat(node.children().get(1), parts);
        } else {
            parts.add(toNode(node));
        }
    }

    /**
     * Le premier segment du chemin est-il une valeur du contexte — {@code dossier}, une variable
     * ({@code variables.…}), le résultat d'un appel précédent ({@code connectorResult.json…}) ou l'horloge
     * ({@code now}) ? Aucune de ces valeurs n'est portée par le parcours (relecture #315, point 3).
     */
    private static boolean rootedAtContextValue(AstInspector.Snapshot node) {
        if (node.children().isEmpty() || !"name".equals(node.children().get(0).type())) {
            return false;
        }
        String root = node.children().get(0).value();
        return "dossier".equals(root) || "variables".equals(root) || "connectorResult".equals(root) || "now".equals(root);
    }

    /** Le texte du chemin ({@code dossier.fields.pw}), ou {@code null} s'il n'est pas fait de segments nommés. */
    private static String pathText(AstInspector.Snapshot node) {
        StringBuilder text = new StringBuilder();
        for (AstInspector.Snapshot child : node.children()) {
            if (!"name".equals(child.type()) || child.value() == null) {
                return null;
            }
            if (text.length() > 0) {
                text.append('.');
            }
            text.append(child.value());
        }
        return text.toString();
    }
}
