package be.myrmacta.domain.connector.port.in;

import be.myrmacta.domain.connector.contract.ConnectorContract;
import be.myrmacta.domain.connector.contract.ContractDraft;
import be.myrmacta.domain.dossier.model.AccessContext;
import java.util.List;
import java.util.UUID;

/** Gestion du contrat d'une instance {@code http-rest} (TODO §158). Réservée à {@code TENANT_ADMIN} comme les instances. */
public interface ManageConnectorContractUseCase {

    /** Pose une nouvelle révision active (validée) et renvoie-la. */
    ConnectorContract replace(UUID instanceId, String tenantId, ContractDraft draft, AccessContext.User actor);

    /** Révision active ; {@code ConnectorContractNotFoundException} s'il n'y en a pas. */
    ConnectorContract get(UUID instanceId, String tenantId, AccessContext.User actor);

    ConnectorContract getRevision(UUID instanceId, String tenantId, int revision, AccessContext.User actor);

    /** Révisions de la plus récente à la plus ancienne. */
    List<ConnectorContract> history(UUID instanceId, String tenantId, AccessContext.User actor);

    /**
     * Opérations exposées à l'interface applicative ({@code uiReads} de l'instance) que ce contrat redéfinirait par rapport au
     * contrat actif : à relire avant de l'activer. Vide s'il n'y a pas de contrat actif ou si rien n'est exposé.
     */
    List<String> exposedReadsRedefinedBy(UUID instanceId, String tenantId, ContractDraft draft, AccessContext.User actor);

    /** Valide sans enregistrer. */
    void validate(UUID instanceId, String tenantId, ContractDraft draft, AccessContext.User actor);
}
