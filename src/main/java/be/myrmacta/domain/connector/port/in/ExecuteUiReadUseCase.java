package be.myrmacta.domain.connector.port.in;

import java.util.Map;
import java.util.UUID;

/**
 * Lecture d'un service REST demandée par l'interface applicative : seulement une opération GET marquée {@code uiReads} sur
 * l'instance, seulement pour un utilisateur d'un groupe autorisé, avec la réponse réduite à son schéma 2xx.
 */
public interface ExecuteUiReadUseCase {

    /**
     * @param arguments {@code pathParams} et {@code query} seulement ; toute autre clé est refusée
     * @return {@code {status, body}} ; {@code body} est le texte JSON réduit
     * @throws be.myrmacta.domain.connector.contract.UiReadException refus, motif dans {@code reason()}
     */
    Map<String, Object> read(String tenantId, String userId, UUID instanceId, String operationId, Map<String, Object> arguments);
}
