package be.myrmacta.domain.connector.port.out;

import java.util.Map;

/**
 * Réduit une réponse JSON aux seules propriétés déclarées par un schéma du contrat : tout ce que le schéma ne nomme pas est
 * supprimé, à toute profondeur. Seuls {@code properties} et {@code items} (schéma objet) déclarent des champs : un objet décrit par
 * {@code additionalProperties} ou {@code patternProperties} devient {@code {}}, un tableau décrit par {@code prefixItems} devient
 * {@code []} (limite assumée : on perd des données plutôt que d'en laisser passer).
 */
public interface ResponseProjector {

    int MAX_DEPTH = 16;
    int MAX_NODES = 20_000;
    /** Schémas dépliés ({@code $ref}, {@code allOf}…) pour un même nœud : borne le coût de la réduction. */
    int MAX_SCHEMA_PARTS = 256;

    /**
     * @param named schémas nommés du contrat (cibles des {@code #/schemas/Nom})
     * @return le JSON réduit
     * @throws ResponseTooComplexException réponse ou schéma au-delà des bornes (profondeur, nombre de nœuds)
     * @throws IllegalArgumentException texte qui n'est pas du JSON
     */
    String project(Map<String, Map<String, Object>> named, Map<String, Object> schema, String json);
}
