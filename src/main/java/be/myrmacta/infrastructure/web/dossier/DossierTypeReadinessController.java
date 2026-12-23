package be.myrmacta.infrastructure.web.dossier;

import be.myrmacta.domain.readiness.model.ReadinessFinding;
import be.myrmacta.domain.readiness.model.ReadinessReport;
import be.myrmacta.domain.readiness.port.in.AssessDossierTypeReadinessUseCase;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** §183 — bilan de mise en service d'un type de dossier. */
@RestController
@RequestMapping("/api/dossier-types/{code}/readiness")
@PreAuthorize("hasRole('TENANT_ADMIN')")
public class DossierTypeReadinessController {

    private final AssessDossierTypeReadinessUseCase useCase;
    private final AccessContextFactory accessContextFactory;

    public DossierTypeReadinessController(
            AssessDossierTypeReadinessUseCase useCase, AccessContextFactory accessContextFactory) {
        this.useCase = useCase;
        this.accessContextFactory = accessContextFactory;
    }

    @GetMapping
    public ReadinessResponse getDossierTypeReadiness(@PathVariable String code, Authentication authentication) {
        return ReadinessResponse.from(useCase.assess(code, accessContextFactory.user(authentication)));
    }

    record ReadinessResponse(String dossierTypeCode, String workflowKey, boolean ready, List<FindingResponse> findings) {

        static ReadinessResponse from(ReadinessReport report) {
            return new ReadinessResponse(report.dossierTypeCode(), report.workflowKey(), report.ready(),
                    report.findings().stream().map(FindingResponse::from).toList());
        }
    }

    record FindingResponse(String check, String severity, String stepId, String stepName, String value, String source) {

        static FindingResponse from(ReadinessFinding finding) {
            return new FindingResponse(finding.check().name(), finding.check().severity().name(), finding.stepId(),
                    finding.stepName(), finding.value(), finding.source());
        }
    }
}
