package be.myrmacta.infrastructure.connector.builtin;

import be.myrmacta.domain.connector.contract.UiReads;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/** Lit la clé {@code uiReads} de la configuration d'une instance http-rest : un texte JSON (formulaire) ou déjà un objet (API, bundle). */
public final class UiReadsConfig {

    public static final String KEY = "uiReads";
    public static final int MAX_JSON_CHARS = 8_000;

    private final ObjectMapper mapper;

    public UiReadsConfig(ObjectMapper mapper) {
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    /** @throws IllegalArgumentException valeur illisible ou marquage invalide (le message ne recopie aucune valeur) */
    public UiReads parse(Object raw) {
        if (raw == null || (raw instanceof String text && text.isBlank())) {
            return UiReads.none();
        }
        Object value = raw;
        if (raw instanceof String json) {
            if (json.length() > MAX_JSON_CHARS) {
                throw new IllegalArgumentException("uiReads is too large (at most " + MAX_JSON_CHARS + " characters)");
            }
            try {
                value = mapper.readValue(json, Object.class);
            } catch (JacksonException e) {
                throw new IllegalArgumentException("uiReads is not valid JSON");
            }
        }
        if (!(value instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("uiReads must be a JSON object");
        }
        Map<String, Object> checked = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (!(entry.getKey() instanceof String key)) {
                throw new IllegalArgumentException("uiReads: an operation identifier is invalid");
            }
            checked.put(key, entry.getValue());
        }
        return UiReads.parse(checked);
    }
}
