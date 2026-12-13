package be.myrmacta.infrastructure.connector.builtin;

import be.myrmacta.domain.connector.contract.UiReads;
import be.myrmacta.domain.connector.port.out.UiReadsReader;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;

/**
 * Lit la clé {@code uiReads} de la configuration d'une instance http-rest : un TEXTE JSON, comme {@code customHeaders}. Un objet
 * imbriqué est refusé : les clés d'un objet imbriqué sont soumises aux contrôles de secrets de l'export, de l'import et de
 * l'assistant (un identifiant d'opération comme {@code getClientSecret} serait retiré ou refusé), pas un texte.
 */
public final class UiReadsConfig implements UiReadsReader {

    public static final String KEY = "uiReads";
    public static final int MAX_JSON_CHARS = 8_000;

    private final ObjectReader reader;

    public UiReadsConfig(ObjectMapper mapper) {
        // les doublons de clés sont refusés : un autre lecteur du texte promu pourrait retenir l'autre valeur
        this.reader = Objects.requireNonNull(mapper, "mapper").readerFor(Object.class).with(StreamReadFeature.STRICT_DUPLICATE_DETECTION);
    }

    @Override
    public UiReads of(Map<String, Object> instanceConfig) {
        return parse(instanceConfig == null ? null : instanceConfig.get(KEY));
    }

    /** @throws IllegalArgumentException valeur illisible ou marquage invalide (le message ne recopie aucune valeur) */
    public UiReads parse(Object raw) {
        if (raw == null || (raw instanceof String text && text.isBlank())) {
            return UiReads.none();
        }
        if (!(raw instanceof String json)) {
            throw new IllegalArgumentException("uiReads must be a JSON text");
        }
        if (json.length() > MAX_JSON_CHARS) {
            throw new IllegalArgumentException("uiReads is too large (at most " + MAX_JSON_CHARS + " characters)");
        }
        Object value;
        try {
            value = reader.readValue(json);
        } catch (JacksonException e) {
            throw new IllegalArgumentException("uiReads is not valid JSON");
        }
        if (!(value instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("uiReads must be a JSON object");
        }
        Map<String, Object> checked = new LinkedHashMap<>();
        map.forEach((key, entry) -> checked.put(String.valueOf(key), entry)); // les clés d'un objet JSON sont des textes
        return UiReads.parse(checked);
    }
}
