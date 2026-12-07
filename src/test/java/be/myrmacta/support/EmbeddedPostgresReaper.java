package be.myrmacta.support;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;

/**
 * Arrête les PostgreSQL embarqués orphelins à la fin d'une mesure PIT (TODO §161, D-EMBEDDED-PG-REAP-END), lancé par
 * {@code scripts/mutation.sh}. Le nettoyage au démarrage (§160) ne voit pas les derniers orphelins d'une mesure, et
 * sous Windows {@link ProcessHandle} ne donne aucune ligne de commande : elle est lue par CIM.
 */
public final class EmbeddedPostgresReaper {

    private static final int PASSES = 5;

    private EmbeddedPostgresReaper() {
    }

    /** Processus observé. {@code parentCommand} : exécutable du parent, vide s'il est inconnu ou mort. */
    record Observed(long pid, String commandLine, long parentPid, boolean parentAlive, String parentCommand) {}

    public static void main(String[] args) throws IOException, InterruptedException {
        Path temp = Path.of(System.getProperty("java.io.tmpdir"));
        int stopped = 0;
        List<Long> orphans = orphans(temp);
        // Plusieurs passes : un fils du postmaster ne devient orphelin qu'après la mort de celui-ci.
        for (int pass = 0; pass < PASSES && !orphans.isEmpty(); pass++) {
            for (long pid : orphans) {
                if (ProcessHandle.of(pid).map(ProcessHandle::destroyForcibly).orElse(false)) {
                    stopped++;
                }
            }
            Thread.sleep(1_000);
            orphans = orphans(temp);
        }
        System.out.println("PostgreSQL embarqués orphelins : " + stopped + " arrêtés, " + orphans.size() + " restants");
        if (!orphans.isEmpty()) {
            System.exit(1);
        }
    }

    private static List<Long> orphans(Path temp) throws IOException, InterruptedException {
        return selectOrphans(observe(), temp, EmbeddedPostgresSupport::dataDirectoryLockHeld);
    }

    static List<Long> selectOrphans(List<Observed> processes, Path temp, Predicate<Path> lockHeld) {
        List<Long> selected = new ArrayList<>();
        for (Observed process : processes) {
            var dataDirectory = EmbeddedPostgresSupport.embeddedDataDirectory(process.commandLine(), temp);
            // Windows : pg_ctl laisse un cmd.exe parent qui survit à la JVM ; seul le verrou epg-lock dit alors vrai.
            boolean shimParent = dataDirectory.isPresent() && isShellShim(process.parentCommand());
            boolean owned = EmbeddedPostgresSupport.owningJvmAlive(
                    process.parentPid(),
                    process.parentAlive() && !shimParent,
                    dataDirectory.isPresent(),
                    dataDirectory.map(lockHeld::test).orElse(false));
            if (EmbeddedPostgresSupport.isOrphan(
                    new EmbeddedPostgresSupport.OrphanCandidate(process.commandLine(), owned), temp)) {
                selected.add(process.pid());
            }
        }
        return selected;
    }

    private static boolean isShellShim(String command) {
        return command != null && command.toLowerCase(Locale.ROOT).replace('\\', '/').endsWith("/cmd.exe");
    }

    private static List<Observed> observe() throws IOException, InterruptedException {
        if (!System.getProperty("os.name", "").startsWith("Windows")) {
            return ProcessHandle.allProcesses()
                    .map(handle -> observed(handle, handle.info().commandLine().orElse("")))
                    .toList();
        }
        Process cim = new ProcessBuilder(
                        "powershell", "-NoProfile", "-NonInteractive", "-Command",
                        "[Console]::OutputEncoding = [Text.Encoding]::UTF8; "
                                // Sans guillemets doubles : Windows les perd en passant les arguments.
                                + "Get-CimInstance Win32_Process -Filter 'Name=''postgres.exe''' | "
                                + "ForEach-Object { '{0}|{1}' -f $_.ProcessId, $_.CommandLine }")
                .redirectError(ProcessBuilder.Redirect.INHERIT)
                .start();
        cim.getOutputStream().close();
        List<Observed> found = new ArrayList<>();
        try (var reader = new BufferedReader(new InputStreamReader(cim.getInputStream(), StandardCharsets.UTF_8))) {
            for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                int separator = line.indexOf('|');
                if (separator <= 0) {
                    continue;
                }
                String commandLine = line.substring(separator + 1);
                ProcessHandle.of(Long.parseLong(line.substring(0, separator).trim()))
                        .ifPresent(handle -> found.add(observed(handle, commandLine)));
            }
        }
        if (cim.waitFor() != 0) {
            throw new IOException("Get-CimInstance a échoué : les orphelins ne peuvent pas être listés");
        }
        return found;
    }

    private static Observed observed(ProcessHandle handle, String commandLine) {
        var parent = handle.parent().filter(ProcessHandle::isAlive);
        return new Observed(
                handle.pid(),
                commandLine,
                parent.map(ProcessHandle::pid).orElse(-1L),
                parent.isPresent(),
                parent.flatMap(p -> p.info().command()).orElse(""));
    }
}
