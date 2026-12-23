package be.myrmacta.domain.workflow.model;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * §183 — une activité d'un BPMN déployé, telle que le bilan de mise en service la lit : identité, affectation d'une tâche
 * humaine et attributs {@code flowable:} littéraux de la brique.
 */
public record ProcessActivity(
        String id,
        String name,
        boolean userTask,
        String assignee,
        List<String> candidateUsers,
        List<String> candidateGroups,
        String formKey,
        Map<String, String> attributes) {

    public ProcessActivity {
        Objects.requireNonNull(id, "id");
        candidateUsers = candidateUsers == null ? List.of() : List.copyOf(candidateUsers);
        candidateGroups = candidateGroups == null ? List.of() : List.copyOf(candidateGroups);
        attributes = attributes == null ? Map.of() : Map.copyOf(attributes);
    }

    /** Valeur littérale d'un attribut, ou {@code null} s'il est absent ou vide. */
    public String attribute(String key) {
        String value = attributes.get(key);
        return value == null || value.isBlank() ? null : value.strip();
    }
}
