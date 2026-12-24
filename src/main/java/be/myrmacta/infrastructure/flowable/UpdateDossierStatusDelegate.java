package be.myrmacta.infrastructure.flowable;

import be.myrmacta.domain.dossier.model.AccessContext;
import be.myrmacta.domain.dossier.model.DossierStatus;
import be.myrmacta.domain.dossier.port.in.UpdateDossierStatusUseCase;
import be.myrmacta.domain.dossier.port.out.DossierRepository;
import java.util.UUID;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.JavaDelegate;
import org.springframework.stereotype.Component;

@Component("updateDossierStatusTask")
class UpdateDossierStatusDelegate implements JavaDelegate {

    private final UpdateDossierStatusUseCase useCase;
    private final DossierRepository dossierRepository;

    UpdateDossierStatusDelegate(UpdateDossierStatusUseCase useCase, DossierRepository dossierRepository) {
        this.useCase = useCase;
        this.dossierRepository = dossierRepository;
    }

    @Override
    public void execute(DelegateExecution execution) {
        Object dossierId = execution.getVariable("dossierId");
        Object status = DeployedActivityParameters.get(execution, "targetDossierStatus");
        if (dossierId == null || status == null) {
            throw new IllegalArgumentException("dossierId and targetDossierStatus variables are required");
        }
        DossierStatus target = DossierStatus.valueOf(status.toString());
        // « Clore » un dossier déjà clos n'est pas une erreur : un parcours peut le clore à une étape puis à sa fin.
        if (target == DossierStatus.CLOTURE && dossierRepository.findById(UUID.fromString(dossierId.toString()))
                .map(dossier -> dossier.status().blocksMutation())
                .orElse(false)) {
            return;
        }
        useCase.update(
                new UpdateDossierStatusUseCase.UpdateDossierStatusCommand(
                        UUID.fromString(dossierId.toString()),
                        target,
                        "workflow",
                        null),
                AccessContext.system("flowable-delegate"));
    }
}
