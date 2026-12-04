package be.myrmacta.domain.connector.contract;

import java.util.Locale;

/**
 * Politique de validation d'un côté de l'appel (TODO §158, D-CONTRACT-MODES). {@code ENFORCE} : un écart fait échouer
 * l'activité ; {@code WARN} : l'écart est rapporté dans {@code connectorResult.contract} ; {@code OFF} : pas de validation.
 */
public enum ContractMode {
    ENFORCE,
    WARN,
    OFF;

    /** Valeur de configuration ({@code null} ou vide : {@code defaultMode}) ; une valeur inconnue est refusée à l'enregistrement. */
    public static ContractMode parse(Object raw, ContractMode defaultMode) {
        if (raw == null || raw.toString().isBlank()) {
            return defaultMode;
        }
        try {
            return valueOf(raw.toString().strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("contract mode must be ENFORCE, WARN or OFF");
        }
    }
}
