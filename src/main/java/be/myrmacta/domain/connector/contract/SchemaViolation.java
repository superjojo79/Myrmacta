package be.myrmacta.domain.connector.contract;

/**
 * Un écart entre une valeur et un schéma : chemin dans la valeur et règle violée. Jamais la valeur elle-même : elle peut venir
 * d'un champ du dossier ou d'une réponse qui contient des données personnelles (TODO §158, D-CONTRACT-NO-VALUE).
 */
public record SchemaViolation(String path, String rule) {}
