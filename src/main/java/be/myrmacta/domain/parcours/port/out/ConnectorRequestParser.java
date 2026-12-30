package be.myrmacta.domain.parcours.port.out;

import be.myrmacta.domain.parcours.model.InvalidParcoursException;
import be.myrmacta.domain.parcours.model.RequestNode;

/**
 * TODO #315 / registre §194 (D-PARCOURS-HTTP) — port d'analyse d'une requête de connecteur : l'arbre syntaxique de
 * l'expression bornée, <b>sans l'évaluer</b>. Le domaine définit les règles (aucun secret dans un parcours) et ne
 * connaît pas le langage ; l'infrastructure sait lire l'arbre du moteur d'expressions ({@code AstInspector}).
 */
public interface ConnectorRequestParser {

    /**
     * Analyse l'expression d'une requête en structure d'objet.
     *
     * @throws InvalidParcoursException si l'expression est syntaxiquement invalide ; le message est <b>neutre</b> :
     *         il ne recopie ni la valeur ni l'expression fautive
     */
    RequestNode parse(String expression);
}
