package be.myrmacta.infrastructure.storage;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** TODO §165 (D-EBOX-PURGE) — un fichier écrit pendant une transaction disparaît si elle est annulée. */
class StorageRollbackTest {

    @Test
    void aRolledBackTransactionDeletesTheStoredFile() throws Exception {
        Path root = Files.createTempDirectory("ebox-purge");
        try {
            FilesystemStorageAdapter storage = new FilesystemStorageAdapter(root.toString());
            TransactionSynchronizationManager.initSynchronization();
            String ref = storage.store("tenant_dev", "application/pdf", new byte[] {'%', 'P', 'D', 'F'});
            assertThat(storage.exists("tenant_dev", ref)).isTrue();
            for (TransactionSynchronization synchronization : TransactionSynchronizationManager.getSynchronizations()) {
                synchronization.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
            }
            assertThat(storage.exists("tenant_dev", ref)).isFalse();
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void aCommittedTransactionKeepsTheStoredFile() throws Exception {
        Path root = Files.createTempDirectory("ebox-keep");
        try {
            FilesystemStorageAdapter storage = new FilesystemStorageAdapter(root.toString());
            TransactionSynchronizationManager.initSynchronization();
            String ref = storage.store("tenant_dev", "application/pdf", new byte[] {'%', 'P', 'D', 'F'});
            for (TransactionSynchronization synchronization : TransactionSynchronizationManager.getSynchronizations()) {
                synchronization.afterCompletion(TransactionSynchronization.STATUS_COMMITTED);
            }
            assertThat(storage.exists("tenant_dev", ref)).isTrue();
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void withoutATransactionTheFileStays() throws Exception {
        Path root = Files.createTempDirectory("ebox-plain");
        FilesystemStorageAdapter storage = new FilesystemStorageAdapter(root.toString());
        String ref = storage.store("tenant_dev", "application/pdf", new byte[] {'%', 'P', 'D', 'F'});
        assertThat(storage.exists("tenant_dev", ref)).isTrue();
    }

    @Test
    void aPurgeFailureDoesNotEscapeTheRollbackAndLogsTheOrphanReference() {
        ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger)
                org.slf4j.LoggerFactory.getLogger(StorageRollback.class);
        var logs = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        logs.start();
        logger.addAppender(logs);
        TransactionSynchronizationManager.initSynchronization();
        try {
            StorageRollback.purgeOnRollback("tenant_dev/ref-orphan", () -> {
                throw new IllegalStateException("disk");
            });
            for (TransactionSynchronization synchronization : TransactionSynchronizationManager.getSynchronizations()) {
                synchronization.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
            }
            assertThat(logs.list).anySatisfy(event -> assertThat(event.getFormattedMessage())
                    .contains("tenant_dev/ref-orphan")
                    .contains("IllegalStateException"));
        } finally {
            logger.detachAppender(logs);
            TransactionSynchronizationManager.clearSynchronization();
        }
    }
}
