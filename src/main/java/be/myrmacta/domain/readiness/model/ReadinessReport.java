package be.myrmacta.domain.readiness.model;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/** §183 — bilan de mise en service d'un type de dossier : les blocages d'abord, puis les avertissements. */
public record ReadinessReport(String dossierTypeCode, String workflowKey, List<ReadinessFinding> findings) {

    public ReadinessReport {
        Objects.requireNonNull(dossierTypeCode, "dossierTypeCode");
        Objects.requireNonNull(workflowKey, "workflowKey");
        findings = findings.stream()
                .distinct()
                .sorted(Comparator.comparing((ReadinessFinding f) -> f.check().severity()))
                .toList();
    }

    /** Vrai quand rien n'empêche de traiter un dossier de ce type ; des avertissements peuvent rester. */
    public boolean ready() {
        return findings.stream().noneMatch(f -> f.check().severity() == ReadinessCheck.Severity.BLOCKER);
    }
}
