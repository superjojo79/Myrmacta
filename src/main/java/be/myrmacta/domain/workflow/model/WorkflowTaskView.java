package be.myrmacta.domain.workflow.model;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

public record WorkflowTaskView(
        String taskId,
        String name,
        String assignee,
        String taskDefinitionKey,
        Instant createTime,
        String formKey,
        /** Groupes candidats de la tâche (TODO §114), triés ; vide si aucun. */
        List<String> candidateGroups,
        /** §177 — l'utilisateur qui lit peut confier cette tâche à une personne. */
        boolean reassignable
) {
    public WorkflowTaskView {
        Objects.requireNonNull(taskId, "taskId");
        candidateGroups = candidateGroups == null ? List.of() : List.copyOf(candidateGroups);
    }

    public WorkflowTaskView(String taskId, String name, String assignee, String taskDefinitionKey, Instant createTime, String formKey,
            List<String> candidateGroups) {
        this(taskId, name, assignee, taskDefinitionKey, createTime, formKey, candidateGroups, false);
    }

    public WorkflowTaskView withReassignable(boolean value) {
        return new WorkflowTaskView(taskId, name, assignee, taskDefinitionKey, createTime, formKey, candidateGroups, value);
    }

    /** Convenience for callers built before {@code candidateGroups} existed (TODO §114). */
    public WorkflowTaskView(String taskId, String name, String assignee, String taskDefinitionKey, Instant createTime, String formKey) {
        this(taskId, name, assignee, taskDefinitionKey, createTime, formKey, List.of(), false);
    }

    /** Convenience for callers built before {@code formKey} existed (TODO §52) — defaults to no form. */
    public WorkflowTaskView(String taskId, String name, String assignee, String taskDefinitionKey, Instant createTime) {
        this(taskId, name, assignee, taskDefinitionKey, createTime, null, List.of(), false);
    }
}
