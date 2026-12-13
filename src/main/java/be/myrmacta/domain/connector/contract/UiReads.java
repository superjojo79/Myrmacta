package be.myrmacta.domain.connector.contract;

import be.myrmacta.domain.user.model.UserGroup;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Lectures d'un service REST exposées à l'interface applicative : pour chaque opération du contrat, les codes des groupes
 * d'utilisateurs autorisés à la lire. Le marquage est porté par la configuration de l'instance (donc promu avec le bundle) ; il
 * ne dit rien de l'opération elle-même : qu'elle existe, soit un GET et déclare une réponse est contrôlé à l'appel.
 */
public final class UiReads {

    public static final int MAX_OPERATIONS = 50;
    public static final int MAX_ROLES = 20;

    private static final UiReads NONE = new UiReads(Map.of());

    private final Map<String, List<String>> roles;

    private UiReads(Map<String, List<String>> roles) {
        this.roles = roles;
    }

    public static UiReads none() {
        return NONE;
    }

    /**
     * @param raw objet {@code {operationId: [codes de groupes]}} déjà lu ; {@code null} ou vide : rien n'est exposé
     * @throws IllegalArgumentException forme, bornes ou identifiants invalides (le message ne recopie aucune valeur)
     */
    public static UiReads parse(Map<String, Object> raw) {
        if (raw == null || raw.isEmpty()) {
            return NONE;
        }
        if (raw.size() > MAX_OPERATIONS) {
            throw new IllegalArgumentException("uiReads exposes at most " + MAX_OPERATIONS + " operations");
        }
        Map<String, List<String>> parsed = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : raw.entrySet()) {
            if (entry.getKey() == null || !ContractRules.OPERATION_ID.matcher(entry.getKey()).matches()) {
                throw new IllegalArgumentException("uiReads: an operation identifier is invalid");
            }
            parsed.put(entry.getKey(), roles(entry.getValue()));
        }
        return new UiReads(Collections.unmodifiableMap(parsed));
    }

    private static List<String> roles(Object value) {
        if (!(value instanceof List<?> list) || list.isEmpty()) {
            throw new IllegalArgumentException("uiReads: each operation lists at least one group code");
        }
        if (list.size() > MAX_ROLES) {
            throw new IllegalArgumentException("uiReads: an operation lists at most " + MAX_ROLES + " group codes");
        }
        Set<String> codes = new LinkedHashSet<>();
        for (Object item : list) {
            if (!(item instanceof String code) || !UserGroup.isValidCode(code)) {
                throw new IllegalArgumentException("uiReads: a group code is invalid");
            }
            if (!codes.add(code)) {
                throw new IllegalArgumentException("uiReads: a group code is listed twice for an operation");
            }
        }
        return Collections.unmodifiableList(new ArrayList<>(codes));
    }

    public boolean isEmpty() {
        return roles.isEmpty();
    }

    /** Les opérations exposées. */
    public Set<String> operations() {
        return Collections.unmodifiableSet(roles.keySet());
    }

    /** Les codes de groupes autorisés pour une opération ; vide si elle n'est pas exposée. */
    public List<String> rolesOf(String operationId) {
        return roles.getOrDefault(operationId, List.of());
    }
}
