package be.myrmacta.support;

import static org.assertj.core.api.Assertions.assertThat;

import be.myrmacta.support.EmbeddedPostgresReaper.Observed;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Sélection de fin de mesure, sans démarrer de serveur (TODO §161). */
class EmbeddedPostgresReaperTest {

    private static final Path TEMP = Path.of("C:/Users/x/AppData/Local/Temp");
    private static final String POSTMASTER = "\"C:/Users/x/AppData/Local/Temp/embedded-pg/PG-ab/bin/postgres.exe\" "
            + "-D \"C:/Users/x/AppData/Local/Temp/epg123\" -c max_connections=800";
    private static final String CHILD =
            "\"C:/Users/x/AppData/Local/Temp/embedded-pg/PG-ab/bin/postgres.exe\" --forkchild=\"bgwriter\" 1304";
    private static final String SHELL = "C:\\Windows\\System32\\cmd.exe";

    private static List<Long> select(Observed process, boolean lockHeld) {
        return EmbeddedPostgresReaper.selectOrphans(List.of(process), TEMP, directory -> lockHeld);
    }

    @Test
    void postmasterBehindALivingShellWithAFreeLock_isAnOrphan() {
        assertThat(select(new Observed(10, POSTMASTER, 9, true, SHELL), false)).containsExactly(10L);
    }

    @Test
    void postmasterWhoseDataDirLockIsHeld_isKept() {
        assertThat(select(new Observed(10, POSTMASTER, 9, true, SHELL), true)).isEmpty();
    }

    @Test
    void postmasterWithALivingNonShellParent_isKept() {
        assertThat(select(new Observed(10, POSTMASTER, 9, true, "C:\\jdk\\bin\\java.exe"), false)).isEmpty();
    }

    @Test
    void childOfALivingPostmaster_isKept_andIsAnOrphanOnceThePostmasterIsGone() {
        assertThat(select(new Observed(11, CHILD, 10, true, ""), false)).isEmpty();
        assertThat(select(new Observed(11, CHILD, -1, false, ""), false)).containsExactly(11L);
    }

    @Test
    void persistentClusterOutsideTemp_behindAShell_isKept() {
        String demo = "\"C:/Users/x/AppData/Local/Temp/embedded-pg/PG-ab/bin/postgres.exe\" -D \"C:/data/demo\"";
        assertThat(select(new Observed(12, demo, 9, true, SHELL), false)).isEmpty();
    }

    @Test
    void installedPostgres_isNeverSelected() {
        String installed = "\"C:/Program Files/PostgreSQL/17/bin/postgres.exe\" -D \"C:/pgdata\"";
        assertThat(select(new Observed(13, installed, -1, false, ""), false)).isEmpty();
    }
}
