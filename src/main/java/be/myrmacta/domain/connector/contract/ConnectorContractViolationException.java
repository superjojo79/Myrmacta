package be.myrmacta.domain.connector.contract;

import java.util.List;

/** Requête ou réponse hors contrat en mode {@code ENFORCE} (TODO §158). Le message nomme les chemins, pas les valeurs. */
public class ConnectorContractViolationException extends RuntimeException {

    private final List<SchemaViolation> violations;

    public ConnectorContractViolationException(String side, String operationId, List<SchemaViolation> violations) {
        super("contract " + side + " violation on operation " + operationId + ": " + summary(violations));
        this.violations = List.copyOf(violations);
    }

    public List<SchemaViolation> violations() {
        return violations;
    }

    private static String summary(List<SchemaViolation> violations) {
        return violations.stream()
                .limit(5)
                .map(v -> v.path() + " " + v.rule())
                .reduce((a, b) -> a + "; " + b)
                .orElse("invalid")
                + (violations.size() > 5 ? " (+" + (violations.size() - 5) + " more)" : "");
    }
}
