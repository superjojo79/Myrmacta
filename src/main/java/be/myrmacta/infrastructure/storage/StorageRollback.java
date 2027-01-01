package be.myrmacta.infrastructure.storage;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * TODO §165 (D-EBOX-PURGE) — un objet écrit dans le stockage pendant une transaction est effacé si elle est annulée. Le
 * stockage n'est pas transactionnel : sans cela, un rollback (course eBox, pièce refusée) laisse le fichier.
 */
final class StorageRollback {

    private static final Logger log = LoggerFactory.getLogger(StorageRollback.class);

    private StorageRollback() {}

    static void purgeOnRollback(String storageReference, Runnable purge) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status != STATUS_ROLLED_BACK) {
                    return;
                }
                try {
                    purge.run();
                } catch (RuntimeException failure) {
                    // Référence de stockage opaque (aucun nom ni contenu) pour réconcilier l'orphelin.
                    log.warn("stored object left after rollback (storageRef={}, cause={})",
                            storageReference, failure.getClass().getSimpleName());
                }
            }
        });
    }
}
