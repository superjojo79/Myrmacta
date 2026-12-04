package be.myrmacta.domain.connector.contract;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Une opération d'un service REST : méthode, chemin et formes attendues (TODO §158, D-CONTRACT-OPERATIONS).
 *
 * <p>{@code pathParams}, {@code query} et {@code headers} sont des schémas JSON de type {@code object} (ou {@code null} :
 * aucune contrainte). {@code responses} est indexé par statut HTTP à trois chiffres ou {@code default}.
 */
public record ConnectorOperation(
        String operationId,
        String method,
        String pathTemplate,
        String summary,
        Map<String, Object> pathParams,
        Map<String, Object> query,
        Map<String, Object> headers,
        BodySpec requestBody,
        Map<String, BodySpec> responses) {

    public ConnectorOperation {
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(method, "method");
        Objects.requireNonNull(pathTemplate, "pathTemplate");
        responses = responses == null ? Map.of() : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(responses));
    }

    /** Corps décrit par un type de contenu et un schéma ({@code null} : réponse sans corps). */
    public record BodySpec(String contentType, Map<String, Object> schema) {}
}
