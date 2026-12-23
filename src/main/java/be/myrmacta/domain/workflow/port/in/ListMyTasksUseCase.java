package be.myrmacta.domain.workflow.port.in;

import be.myrmacta.domain.dossier.model.AccessContext;
import be.myrmacta.domain.shared.PageQuery;
import be.myrmacta.domain.shared.PageResult;
import be.myrmacta.domain.workflow.model.MyWorkflowTask;

public interface ListMyTasksUseCase {

    PageResult<MyWorkflowTask> listMine(String assigneeId, PageQuery query);

    /**
     * TODO §114 (D-GROUP-ASSIGN) — tâches de l'utilisateur, plus les tâches libres de ses groupes sur les dossiers qu'il peut
     * modifier (il peut alors les prendre, §92).
     */
    default PageResult<MyWorkflowTask> listMine(AccessContext.User actor, PageQuery query) {
        return listMine(actor.userId(), query);
    }

    /**
     * §179 — les tâches des groupes dont l'utilisateur est le responsable désigné (§177), libres ou prises par quiconque, sur les
     * dossiers qu'il peut modifier. Vide pour qui ne répond d'aucun groupe, administrateur compris.
     */
    PageResult<MyWorkflowTask> listTeam(AccessContext.User actor, PageQuery query);

    /** §179 — vrai si la tâche est candidate pour un groupe dont l'utilisateur est responsable ; le droit sur le dossier reste à vérifier. */
    boolean supervises(AccessContext.User actor, String taskId);

    /** §179 — vrai si, en plus, il est membre d'un de ces groupes : il peut alors se confier la tâche (§177). */
    boolean canTakeOver(AccessContext.User actor, String taskId);
}
