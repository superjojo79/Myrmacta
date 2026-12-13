package be.myrmacta.domain.connector.port.out;

import java.util.Map;

/**
 * Réduit une réponse JSON aux seules propriétés déclarées par un schéma du contrat : tout ce que le schéma ne nomme pas est
 * supprimé, à toute profondeur.
 */
public interface ResponseProjector {

    int MAX_DEPTH = 16;
    int MAX_NODES = 20_000;

    /**
     * @param named schémas nommés du contrat (cibles des {@code #/schemas/Nom})
     * @return le JSON réduit
     * @throws ResponseTooComplexException réponse ou schéma au-delà des bornes (profondeur, nombre de nœuds)
     * @throws IllegalArgumentException texte qui n'est pas du JSON
     */
    String project(Map<String, Map<String, Object>> named, Map<String, Object> schema, String json);
}
