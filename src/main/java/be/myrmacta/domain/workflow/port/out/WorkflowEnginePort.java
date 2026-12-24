package be.myrmacta.domain.workflow.port.out;

import java.util.Map;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface WorkflowEnginePort {

    String start(String processDefinitionKey, String tenantId, String businessKey, Map<String, Object> variables);

    void completeTask(String taskId, Map<String, Object> variables);

    Optional<String> findProcessInstanceIdByTaskId(String taskId);

    Optional<String> findProcessInstanceIdByBusinessKey(String businessKey);

    /** Vrai si le processus est arrivé à son terme (ni annulé, ni supprimé). */
    boolean hasCompletedNormally(String processInstanceId);

    Optional<String> findDossierIdVariable(String processInstanceId);

    /**
     * Server-side read of {@code flowable:formKey} for the given task — used by
     * {@code CompleteTaskUseCaseImpl} (kind {@code user-question}, TODO §55) to resolve which
     * {@code TaskQuestionSchema} to validate against without trusting a value submitted by the
     * client (D-USERQ-FORMKEY-PARSING; see {@code TaskQuestionFormKeys}).
     */
    Optional<String> findFormKeyByTaskId(String taskId);

    /**
     * §178 — les identifiants de dossier (variable {@code dossierId}) des tâches actives assignées à cet utilisateur ; vide s'il
     * en a plus de {@code max} (jamais de résultat tronqué).
     */
    Optional<List<String>> findDossierIdsByAssignee(String userId, int max);

    /**
     * Assignee of an active task, empty if the task is missing or unassigned.
     */
    Optional<String> findAssigneeByTaskId(String taskId);

    /**
     * Best-effort runtime process-instance delete. Missing PI is a no-op. Failures must not
     * propagate (ACT_HI residual is acceptable).
     */
    void deleteProcessInstanceBestEffort(String processInstanceId);

    /**
     * Resumes the single process execution subscribed to {@code messageName} whose process
     * variable {@code correlationKey} equals {@code correlationValue}, injecting {@code variables}
     * on resume.
     *
     * @throws be.myrmacta.domain.connector.model.CallbackNoMatchingInstanceException
     *     if no execution matches (D-CALLBACK-RACE)
     * @throws be.myrmacta.domain.connector.model.CallbackAmbiguousCorrelationException
     *     if more than one execution matches (D-CALLBACK-MULTI-MATCH) -- never resolved silently
     */
    void correlateMessage(
            String messageName, String correlationKey, Object correlationValue, Map<String, Object> variables);

    /**
     * Same as {@link #correlateMessage} but matches the variable on the <em>subscribed execution itself</em>
     * (a variable set with {@code setVariableLocal}), so that several waits of the same process — parallel
     * branches — can each be correlated without overwriting one another.
     */
    void correlateMessageOnExecution(
            String messageName, String correlationKey, Object correlationValue, Map<String, Object> variables);

    /**
     * TODO §113 (D-MAILROOM-REACT, mode 2) — remet le message {@code messageName} à TOUTES les exécutions abonnées des process
     * du dossier ({@code dossierId}, variable de plateforme). Aucune exécution n'attend : rien ne se passe, ce n'est pas une
     * erreur. Renvoie le nombre d'exécutions reprises.
     */
    default int correlateMessageToAllWaiting(String messageName, String dossierId, Map<String, Object> variables) {
        return 0;
    }
}
