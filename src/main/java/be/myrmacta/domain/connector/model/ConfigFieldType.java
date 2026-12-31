package be.myrmacta.domain.connector.model;

public enum ConfigFieldType {
    STRING,
    PASSWORD,
    URL,
    INTEGER,
    BOOLEAN,
    SELECT,
    /** Multi-line secret (e.g. a PEM private key) — {@link #PASSWORD} renders a single-line input. */
    SECRET_TEXTAREA,
    /**
     * Structured JSON object (e.g. {@code mapping}, {@code defaultFields}): the admin screen edits it as
     * JSON text and sends an object, never a string. Distinct from JSON <em>text</em> fields such as
     * {@code customHeaders} or {@code uiReads}, whose contract is a string.
     */
    JSON
}
