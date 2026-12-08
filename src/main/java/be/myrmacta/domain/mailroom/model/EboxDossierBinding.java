package be.myrmacta.domain.mailroom.model;

import java.util.Objects;
import java.util.UUID;

/**
 * TODO §165 (D-EBOX-DOSSIER) — lien immuable entre un dossier et le message eBox qu'il a reçu. Le courrier et le dossier
 * métier ouvert par le routage portent le même message. Ce lien, et non les champs du dossier, désigne la cible d'une action.
 */
public record EboxDossierBinding(
        String tenantId, UUID dossierId, String enterpriseNumber, String registryId, String messageId) {

    public EboxDossierBinding {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(dossierId, "dossierId");
        Objects.requireNonNull(enterpriseNumber, "enterpriseNumber");
        Objects.requireNonNull(registryId, "registryId");
        Objects.requireNonNull(messageId, "messageId");
    }
}
