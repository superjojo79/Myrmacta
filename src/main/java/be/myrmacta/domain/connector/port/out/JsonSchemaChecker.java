package be.myrmacta.domain.connector.port.out;

import be.myrmacta.domain.connector.contract.ContractDraft;

/**
 * Contrôle qu'un contrat est bien un JSON Schema compilable (TODO §158, D-CONTRACT-SUBSET). Complète
 * {@code ContractRules}, qui borne le contenu mais ne sait pas si {@code "type": "strng"} est un schéma valide.
 */
public interface JsonSchemaChecker {

    /** @throws be.myrmacta.domain.connector.model.ConnectorValidationException si un schéma est invalide */
    void check(ContractDraft draft);
}
