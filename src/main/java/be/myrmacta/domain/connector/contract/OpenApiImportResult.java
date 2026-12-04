package be.myrmacta.domain.connector.contract;

import java.util.List;

/**
 * Résultat de la lecture d'un document OpenAPI (TODO §158, D-CONTRACT-OPENAPI-SUBSET) : le contrat proposé et ce qui n'a
 * pas pu être repris. Le rapport ne contient ni valeur d'exemple ni extrait du document, seulement des chemins et des
 * mots-clés.
 */
public record OpenApiImportResult(
        ContractDraft draft,
        List<SkippedOperation> skipped,
        List<String> warnings,
        int ignoredServers,
        int ignoredSecuritySchemes) {

    public OpenApiImportResult {
        skipped = skipped == null ? List.of() : List.copyOf(skipped);
        warnings = warnings == null ? List.of() : List.copyOf(warnings);
    }

    /** Opération du document qui n'entre pas dans le contrat, avec la raison. */
    public record SkippedOperation(String method, String path, String reason) {}
}
