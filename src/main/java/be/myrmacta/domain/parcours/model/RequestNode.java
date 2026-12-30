package be.myrmacta.domain.parcours.model;

import java.util.List;

/**
 * TODO #315 / registre §194 (D-PARCOURS-HTTP) — structure d'une requête de connecteur vue comme un objet JSONata
 * borné, <b>sans l'évaluer</b> : c'est ce que le domaine voit d'une expression de requête, pour y vérifier qu'aucun
 * secret n'y est écrit. Un littéral de chaîne ou de nombre arrive déjà dés-échappé (les séquences backslash-u sont
 * décodées par l'analyseur) ; une valeur lue dans le dossier ou dans une variable du parcours est un {@link Read} ;
 * tout le reste — un calcul, un appel, un bloc entre parenthèses, un objet littéral avec regroupement — est un
 * {@link Computed} qui <b>porte ses enfants</b> : un littéral n'est jamais caché au contrôle.
 */
public sealed interface RequestNode {

    /** Littéral de chaîne, de nombre ou de booléen ({@code 'texte'}, {@code 123}, {@code true}), déjà dés-échappé. */
    record Str(String value) implements RequestNode {}

    /**
     * Une valeur lue hors du parcours : un chemin enraciné dans une valeur du contexte — {@code dossier}, une
     * variable, {@code connectorResult} (résultat d'un appel précédent) ou {@code now} (horloge) — par exemple
     * {@code dossier.fields.pw}, {@code variables.token}, {@code connectorResult.json.token}. Le parcours ne la
     * porte pas.
     */
    record Read(String path) implements RequestNode {}

    /**
     * Tout ce qui n'est ni un littéral, ni une lecture, ni une concaténation, ni un objet littéral simple : une
     * variable, un appel, un bloc entre parenthèses, un objet avec regroupement. La valeur vient de l'exécution ;
     * ses {@code children} restent inspectés — un littéral dans un tableau, un appel ou un $merge reste visible.
     */
    record Computed(List<RequestNode> children) implements RequestNode {}

    /** Concaténation binary &amp;, aplatie en liste de parties dans l'ordre d'écriture. */
    record Concat(List<RequestNode> parts) implements RequestNode {}

    /** Objet littéral simple {@code {…}} : entrées dans l'ordre d'écriture, sans regroupement ni transformation. */
    record Obj(List<Entry> entries) implements RequestNode {}

    /** Une entrée {@code clé: valeur} d'un objet littéral ; la clé elle-même peut être calculée. */
    record Entry(RequestNode key, RequestNode value) {}
}
