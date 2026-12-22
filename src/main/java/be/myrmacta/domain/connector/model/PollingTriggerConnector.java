package be.myrmacta.domain.connector.model;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * TODO §87 (revue adversariale D3c/D3d, H2) — connecteur TRIGGER qui <b>interroge</b> une source (boîte e-mail, bus) : chaque
 * événement est remis à {@code delivery} <em>avant</em> que le message ne soit rangé ou acquitté à la source. Si la remise échoue,
 * le message n'est pas acquitté comme traité : il est rendu à la source (bus) ou rangé à part (boîte « refusés ») — jamais perdu en
 * silence. {@link #onEvent} ne sert que de repli (tests) : il acquitte avant l'enregistrement, ce que le runtime n'utilise pas.
 */
public interface PollingTriggerConnector extends TriggerConnector {

    void poll(ConnectorInstanceData instance, EventDelivery delivery);

    @FunctionalInterface
    interface EventDelivery {
        /** @throws RuntimeException l'événement n'a pas pu être pris en charge (le message ne sera pas acquitté comme traité) */
        void deliver(WorkflowTriggerEvent event);

        /**
         * Issue #277 — remet l'événement et dit combien de ses pièces ont été écartées par les contrôles (type, contenu, antivirus,
         * stockage). Le runtime le compte ; une remise qui ne sait pas compter (repli, tests) n'en signale aucune.
         *
         * @throws RuntimeException comme {@link #deliver}
         */
        default Outcome deliverAndReport(WorkflowTriggerEvent event) {
            deliver(event);
            return new Outcome(0);
        }

        /**
         * Sort d'une remise : pièces écartées, dossier créé, références stockées à effacer si la transaction est annulée
         * (TODO §165, D-EBOX-PURGE), fichiers sans ligne de dossier qui n'ont pas pu être effacés (TODO §175).
         */
        record Outcome(int rejectedAttachments, UUID dossierId, List<String> storedRefs, List<String> orphanedRefs) {
            public Outcome {
                storedRefs = storedRefs == null ? List.of() : List.copyOf(storedRefs);
                orphanedRefs = orphanedRefs == null ? List.of() : List.copyOf(orphanedRefs);
            }

            public Outcome(int rejectedAttachments, UUID dossierId, List<String> storedRefs) {
                this(rejectedAttachments, dossierId, storedRefs, List.of());
            }

            public Outcome(int rejectedAttachments) {
                this(rejectedAttachments, null, List.of());
            }
        }
    }

    @Override
    default List<WorkflowTriggerEvent> onEvent(ConnectorInstanceData instance, Object rawPayload) {
        List<WorkflowTriggerEvent> events = new ArrayList<>();
        poll(instance, events::add);
        return List.copyOf(events);
    }
}
