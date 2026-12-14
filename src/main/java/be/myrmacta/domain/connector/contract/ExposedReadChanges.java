package be.myrmacta.domain.connector.contract;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * Compare deux révisions d'un contrat pour les opérations exposées à l'interface applicative ({@link UiReads}) : le marquage
 * désigne un {@code operationId}, pas une définition ; un nouveau contrat qui redéfinit la même opération (autre chemin, autre
 * méthode, entrées ou réponse élargies) serait donc servi aux mêmes groupes. Une opération est « changée » si sa méthode, son
 * chemin, ses schémas d'entrée ou ses réponses diffèrent, ou si un schéma nommé qu'elles atteignent diffère. Une opération
 * absente d'une des deux révisions n'est pas comparée (retirée : l'appel est refusé ; ajoutée : elle n'était pas servie).
 */
public final class ExposedReadChanges {

    private static final String REF_PREFIX = "#/schemas/";
    private static final int MAX_REFERENCED_SCHEMAS = 500;
    private static final String OVERFLOW = "\u0000overflow";

    private ExposedReadChanges() {}

    /** @return les identifiants des opérations exposées dont la définition change, triés ; vide s'il n'y a pas de révision précédente */
    public static List<String> of(UiReads reads, ContractDraft before, ContractDraft after) {
        Objects.requireNonNull(reads, "reads");
        Objects.requireNonNull(after, "after");
        if (before == null || reads.isEmpty()) {
            return List.of();
        }
        Set<String> changed = new TreeSet<>();
        for (String operationId : reads.operations()) {
            Optional<ConnectorOperation> previous = find(before, operationId);
            Optional<ConnectorOperation> next = find(after, operationId);
            if (previous.isPresent() && next.isPresent() && !fingerprint(previous.get(), before).equals(fingerprint(next.get(), after))) {
                changed.add(operationId);
            }
        }
        return new ArrayList<>(changed);
    }

    private static Optional<ConnectorOperation> find(ContractDraft draft, String operationId) {
        return draft.operations().stream().filter(op -> op.operationId().equals(operationId)).findFirst();
    }

    /** Tout ce qui définit le comportement servi (le résumé, texte libre, n'en fait pas partie). */
    private static Map<String, Object> fingerprint(ConnectorOperation op, ContractDraft contract) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("method", op.method());
        out.put("path", op.pathTemplate());
        out.put("pathParams", op.pathParams());
        out.put("query", op.query());
        Map<String, Object> responses = new LinkedHashMap<>();
        op.responses().forEach((status, spec) -> responses.put(status, spec == null ? null : Map.of(
                "contentType", String.valueOf(spec.contentType()),
                "schema", spec.schema() == null ? Map.of() : spec.schema())));
        out.put("responses", responses);
        Set<String> names = new LinkedHashSet<>();
        for (Object source : new Object[] {op.pathParams(), op.query(), responses}) {
            collectRefs(source, contract.schemas(), names);
        }
        if (names.remove(OVERFLOW)) {
            out.put("overflow", new Object()); // trop de schémas atteints pour être comparés : jamais égal, donc signalé (au plus sûr)
        }
        Map<String, Object> referenced = new LinkedHashMap<>();
        new TreeSet<>(names).forEach(name -> referenced.put(name, contract.schemas().get(name)));
        out.put("schemas", referenced);
        return out;
    }

    /** Suit les {@code $ref} {@code #/schemas/Nom} (récursivement, sans boucler sur un schéma circulaire). */
    private static void collectRefs(Object node, Map<String, Map<String, Object>> schemas, Set<String> names) {
        if (names.size() > MAX_REFERENCED_SCHEMAS) {
            names.add(OVERFLOW);
            return;
        }
        if (node instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if ("$ref".equals(entry.getKey()) && entry.getValue() instanceof String ref && ref.startsWith(REF_PREFIX)) {
                    String name = ref.substring(REF_PREFIX.length());
                    if (names.add(name) && schemas.get(name) != null) {
                        collectRefs(schemas.get(name), schemas, names);
                    }
                } else {
                    collectRefs(entry.getValue(), schemas, names);
                }
            }
        } else if (node instanceof List<?> list) {
            list.forEach(item -> collectRefs(item, schemas, names));
        }
    }
}
