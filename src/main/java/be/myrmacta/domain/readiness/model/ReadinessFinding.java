package be.myrmacta.domain.readiness.model;

import java.util.Objects;

/**
 * §183 — un écart. {@code stepId} et {@code stepName} désignent l'étape du processus quand il y en a une ; {@code value} est
 * la ressource en cause (clé, code, nom) ; {@code source} dit de quelle sorte de ressource il s'agit. Jamais de
 * configuration ni de secret.
 */
public record ReadinessFinding(ReadinessCheck check, String stepId, String stepName, String value, String source) {

    public ReadinessFinding {
        Objects.requireNonNull(check, "check");
    }

    public static ReadinessFinding of(ReadinessCheck check, String value) {
        return new ReadinessFinding(check, null, null, value, null);
    }
}
