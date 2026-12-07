package be.myrmacta.support;

import static org.assertj.core.api.Assertions.assertThat;

import be.myrmacta.support.EmbeddedPostgresSupport.OrphanCandidate;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Sélection des PostgreSQL zonky orphelins, sans démarrer de serveur (TODO §160). */
class EmbeddedPostgresSupportOrphanTest {

    private static final Path TEMP = Path.of("/tmp");
    private static final String POSTMASTER =
            "/tmp/embedded-pg/PG-abc/bin/postgres -D /tmp/epg3068079525192549014 -c max_connections=800";

    @Test
    void orphanEmbeddedPg_isSelected() {
        OrphanCandidate orphan = candidate(POSTMASTER, false);
        assertThat(EmbeddedPostgresSupport.selectOrphans(List.of(orphan), TEMP)).containsExactly(orphan);
    }

    @Test
    void sameProcessWithLivingParent_isNotSelected() {
        assertThat(EmbeddedPostgresSupport.selectOrphans(List.of(candidate(POSTMASTER, true)), TEMP)).isEmpty();
    }

    @Test
    void postgresOutsideEmbeddedPg_isNeverSelected() {
        String installed = "/usr/lib/postgresql/17/bin/postgres -D /var/lib/postgresql/data";
        assertThat(EmbeddedPostgresSupport.selectOrphans(List.of(candidate(installed, false)), TEMP)).isEmpty();
    }

    @Test
    void blankOrMissingCommandLine_isNotSelected() {
        assertThat(EmbeddedPostgresSupport.selectOrphans(
                List.of(candidate(null, false), candidate("", false), candidate("   ", false)), TEMP)).isEmpty();
    }

    @Test
    void embeddedPgOutsideTempDir_isNotSelected() {
        String elsewhere = "/home/dev/embedded-pg/bin/postgres -D /home/dev/epg123";
        assertThat(EmbeddedPostgresSupport.selectOrphans(List.of(candidate(elsewhere, false)), TEMP)).isEmpty();
    }

    @Test
    void segmentThatOnlyStartsLikeTheMarker_isNotSelected() {
        String lookalike = "/tmp/embedded-pg-backup/bin/postgres -D /tmp/epg-tools";
        assertThat(EmbeddedPostgresSupport.selectOrphans(List.of(candidate(lookalike, false)), TEMP)).isEmpty();
    }

    @Test
    void windowsTempPath_isSelectedOnlyWhenTheParentJvmIsGone() {
        Path windowsTemp = Path.of("C:/Users/Benoit/AppData/Local/Temp");
        String command = "C:\\Users\\Benoit\\AppData\\Local\\Temp\\embedded-pg\\PG-x\\bin\\postgres.exe"
                + " -D C:\\Users\\Benoit\\AppData\\Local\\Temp\\epg42";
        assertThat(EmbeddedPostgresSupport.selectOrphans(List.of(candidate(command, false)), windowsTemp)).hasSize(1);
        assertThat(EmbeddedPostgresSupport.selectOrphans(List.of(candidate(command, true)), windowsTemp)).isEmpty();
        String otherDisk = "D:\\postgresql\\bin\\postgres.exe -D D:\\data";
        assertThat(EmbeddedPostgresSupport.selectOrphans(List.of(candidate(otherDisk, false)), windowsTemp)).isEmpty();
    }

    @Test
    void postmasterReparentedToInit_staysWhenTheDataDirLockIsHeld() {
        assertThat(EmbeddedPostgresSupport.owningJvmAlive(1, true, true, true)).isTrue();
        assertThat(EmbeddedPostgresSupport.owningJvmAlive(1, true, true, false)).isFalse();
    }

    @Test
    void childOfALivingPostmaster_isNotAnOrphan() {
        assertThat(EmbeddedPostgresSupport.owningJvmAlive(12822, true, false, false)).isTrue();
        assertThat(EmbeddedPostgresSupport.owningJvmAlive(1, true, false, false)).isFalse();
        assertThat(EmbeddedPostgresSupport.owningJvmAlive(-1, false, false, false)).isFalse();
    }

    @Test
    void directJvmParent_isKeptEvenIfTheLockIsFree() {
        assertThat(EmbeddedPostgresSupport.owningJvmAlive(4481, true, true, false)).isTrue();
    }

    @Test
    void dataDirectoryOutsideTemp_isNotDeleted() {
        assertThat(EmbeddedPostgresSupport.mayDeleteDataDirectory(
                Path.of("/var/lib/postgresql"), Path.of("/var/lib/postgresql"), TEMP, false, false, false)).isFalse();
        assertThat(EmbeddedPostgresSupport.mayDeleteDataDirectory(
                Path.of("/tmp/epg1"), Path.of("/etc"), TEMP, false, false, false)).isFalse();
        assertThat(EmbeddedPostgresSupport.mayDeleteDataDirectory(
                Path.of("/tmp/embedded-pg"), Path.of("/tmp/embedded-pg"), TEMP, false, false, false)).isFalse();
        assertThat(EmbeddedPostgresSupport.mayDeleteDataDirectory(
                Path.of("/tmp/epg1/base"), Path.of("/tmp/epg1/base"), TEMP, false, false, false)).isFalse();
    }

    @Test
    void ephemeralDataDir_isDeletableOnlyWhenNothingHoldsIt() {
        Path data = Path.of("/tmp/epg42");
        assertThat(EmbeddedPostgresSupport.mayDeleteDataDirectory(data, data, TEMP, false, false, false)).isTrue();
        assertThat(EmbeddedPostgresSupport.mayDeleteDataDirectory(data, data, TEMP, true, false, false)).isFalse();
        assertThat(EmbeddedPostgresSupport.mayDeleteDataDirectory(data, data, TEMP, false, true, false)).isFalse();
        assertThat(EmbeddedPostgresSupport.mayDeleteDataDirectory(data, data, TEMP, false, false, true)).isFalse();
    }

    @Test
    void commandLineReference_doesNotMatchALongerDirectoryName() {
        Path data = Path.of("/tmp/epg123");
        assertThat(EmbeddedPostgresSupport.commandLineReferences("/tmp/epg1234/base", data)).isFalse();
        assertThat(EmbeddedPostgresSupport.commandLineReferences("postgres -D /tmp/epg123 -c fsync=off", data)).isTrue();
        assertThat(EmbeddedPostgresSupport.commandLineReferences(null, data)).isFalse();
    }

    @Test
    void symlinkDataDir_isNotDeletable() throws Exception {
        Path temp = Path.of(System.getProperty("java.io.tmpdir"));
        Path dataLink = temp.resolve("epg-link-probe");
        Files.deleteIfExists(dataLink);
        try {
            Files.createSymbolicLink(dataLink, Path.of("/etc"));
            assertThat(EmbeddedPostgresSupport.mayDeleteDataDirectory(
                    dataLink, dataLink.toRealPath(), temp.toRealPath(), false, false, false)).isFalse();
        } finally {
            Files.deleteIfExists(dataLink);
        }
    }

    @Test
    void lockHeldInThisJvm_isSeenAsHeld() throws Exception {
        Path directory = Files.createTempDirectory("pg-lock-probe");
        Path lockFile = directory.resolve("epg-lock");
        try (FileChannel channel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            assertThat(EmbeddedPostgresSupport.dataDirectoryLockHeld(directory)).isFalse();
            FileLock lock = channel.lock();
            try {
                assertThat(EmbeddedPostgresSupport.dataDirectoryLockHeld(directory)).isTrue();
            } finally {
                lock.release();
            }
            assertThat(EmbeddedPostgresSupport.dataDirectoryLockHeld(directory)).isFalse();
        } finally {
            Files.deleteIfExists(lockFile);
            Files.deleteIfExists(directory);
        }
    }

    private static OrphanCandidate candidate(String commandLine, boolean parentAlive) {
        return new OrphanCandidate(commandLine, parentAlive);
    }
}
