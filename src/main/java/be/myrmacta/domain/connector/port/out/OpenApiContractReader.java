package be.myrmacta.domain.connector.port.out;

import be.myrmacta.domain.connector.contract.OpenApiImportResult;
import java.util.Set;

/**
 * Lit un document OpenAPI 3.0/3.1 (JSON ou YAML) et en tire un contrat. Aucune ressource externe n'est lue : un
 * {@code $ref} distant refuse l'import entier (TODO §158, D-CONTRACT-NO-FETCH).
 */
public interface OpenApiContractReader {

    /** Plafond de taille du document, en octets. */
    int MAX_BYTES = 2 * 1024 * 1024;

    /**
     * @param tag retient seulement les opérations portant ce tag ({@code null} : toutes)
     * @param operationIds retient seulement ces {@code operationId} (vide : toutes)
     * @throws be.myrmacta.domain.connector.model.ConnectorValidationException document illisible ou refusé
     */
    OpenApiImportResult read(byte[] document, String tag, Set<String> operationIds);
}
