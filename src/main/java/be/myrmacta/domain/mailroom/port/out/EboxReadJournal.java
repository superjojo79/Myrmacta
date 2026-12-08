package be.myrmacta.domain.mailroom.port.out;

import be.myrmacta.domain.mailroom.model.EboxDossierBinding;
import be.myrmacta.domain.mailroom.model.EboxMessageFailure;
import be.myrmacta.domain.mailroom.model.EboxTakenMessage;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * TODO §150 (D-EBOX-JOURNAL, D-EBOX-WINDOW) — journal de lecture de l'eBox Enterprise : messages déjà pris en charge (par eBox,
 * quelle que soit l'instance qui les a lus) et curseur de lecture de chaque instance.
 */
public interface EboxReadJournal {

    /** Parmi {@code messageIds}, ceux que cette eBox a déjà pris en charge pour ce registre. */
    Set<String> alreadyTaken(String tenantId, String enterpriseNumber, String registryId, Collection<String> messageIds);

    /**
     * TODO §151 (D-EBOX-MOVE) — l'inscription d'un message : la partition d'où il a été lu et l'instance qui l'a remis ; vide si
     * cette eBox ne l'a pas pris en charge.
     */
    Optional<EboxTakenMessage> taken(String tenantId, String enterpriseNumber, String registryId, String messageId);

    /**
     * Inscrit le message, dans la transaction de l'appelant. Faux s'il était déjà inscrit (une autre instance l'a pris entre la
     * lecture et la remise) : l'appelant annule alors sa remise.
     */
    boolean recordTaken(EboxTakenMessage message);

    /** Dernier jour lu entièrement par cette instance, pour ce registre et cette partition. */
    Optional<LocalDate> readUntil(UUID connectorInstanceId, String registryId, String partition);

    void advance(UUID connectorInstanceId, String registryId, String partition, LocalDate readUntil);

    /**
     * TODO §164 (D-EBOX-DOSSIER) — le message lié à ce dossier, s'il en a un. Le lien est écrit à la prise en charge et recopié
     * vers le dossier métier au routage ; il ne se lit pas dans les champs du dossier.
     */
    Optional<EboxDossierBinding> bindingOf(String tenantId, UUID dossierId);

    /**
     * Recopie le lien du dossier source vers le dossier cible. Rien à faire si la source n'a pas de lien. Échoue si la cible est
     * déjà liée à un autre message.
     */
    void copyBinding(String tenantId, UUID sourceDossierId, UUID targetDossierId);

    /**
     * TODO §164 (D-EBOX-FAILURE) — compte un échec de prise en charge de ce message pour cette instance. {@code reason} est un
     * code court, pas un message libre.
     */
    void recordFailure(String tenantId, UUID connectorInstanceId, String enterpriseNumber, String registryId, String messageId,
            String reason, Instant at);

    /** Oublie les échecs de ce message : il a été pris en charge. */
    void clearFailure(String tenantId, UUID connectorInstanceId, String registryId, String messageId);

    /** Les échecs de cette instance, les plus nombreux d'abord, au plus {@code limit} lignes (plafonné par l'adaptateur). */
    List<EboxMessageFailure> failures(String tenantId, UUID connectorInstanceId, int limit);
}
