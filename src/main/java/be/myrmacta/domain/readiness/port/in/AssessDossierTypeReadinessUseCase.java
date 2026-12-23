package be.myrmacta.domain.readiness.port.in;

import be.myrmacta.domain.dossier.model.AccessContext;
import be.myrmacta.domain.readiness.model.ReadinessReport;

/** §183 — calcule, depuis l'état réel, ce qui manque pour mettre un type de dossier en service ({@code TENANT_ADMIN}). */
public interface AssessDossierTypeReadinessUseCase {

    ReadinessReport assess(String dossierTypeCode, AccessContext.User actor);
}
