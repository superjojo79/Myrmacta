package be.myrmacta.support;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import liquibase.Liquibase;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;

/**
 * PostgreSQL réel pour les tests — remplace H2 (émulation) et Testcontainers (Docker requis).
 *
 * <p>Une instance zonky ({@code embedded-postgres}, binaires PostgreSQL 17 alignés sur
 * docker-compose) est démarrée une seule fois par JVM de test et réutilisée par tous les tests.
 * Chaque contexte Spring obtient sa propre <em>base</em> ({@link #newApplicationDatabase()}),
 * initialisée avec le script réel {@code docker/postgres/init/01-init-tenant-schema.sql} : schéma
 * {@code tenant_dev} + rôle applicatif non-superuser, comme en production.
 *
 * <p>Pour utiliser un PostgreSQL externe à la place (poste sans binaires embarqués, par exemple
 * lorsque les tests tournent sous root, qu'initdb refuse), définir {@code MYRMACTA_TEST_PG_URL}
 * ({@code jdbc:postgresql://hôte:port/base}), {@code MYRMACTA_TEST_PG_USER} et {@code MYRMACTA_TEST_PG_PASSWORD}
 * (anciens noms {@code FLOWFORGE_TEST_PG_*} et {@code TEST_PG_*} encore lus, flowforge-legacy) :
 * le rôle doit pouvoir {@code CREATE DATABASE} et {@code CREATE ROLE}.
 *
 * <p>Le schéma applicatif n'est pas créé par du code de production (le bootstrap décrit dans
 * {@code docs/specs/02-multi-tenant.md} est de la responsabilité de l'infra) : cette classe le
 * reproduit explicitement pour les besoins du test.
 */
public final class EmbeddedPostgresSupport {

    public static final String APP_ROLE = "myrmacta_tenant_dev";
    public static final String APP_PASSWORD = "myrmacta";

    private static final String CHANGELOG = "db/changelog/db.changelog-master.yaml";
    private static final Path INIT_SQL = Path.of("docker/postgres/init/01-init-tenant-schema.sql");

    /** Connexion JDBC prête à l'emploi vers une base fraîche initialisée comme en production. */
    public record ApplicationDatabase(String jdbcUrl, String username, String password) {}

    private record Server(String host, int port, String adminDatabase, String adminUser, String adminPassword) {
        String urlFor(String database) {
            return "jdbc:postgresql://" + host + ":" + port + "/" + database;
        }
    }

    private static Server server;
    private static EmbeddedPostgres embedded;

    private EmbeddedPostgresSupport() {
    }

    private static synchronized Server server() {
        if (server == null) {
            String externalUrl = env(null, "MYRMACTA_TEST_PG_URL", "FLOWFORGE_TEST_PG_URL", "TEST_PG_URL"); // flowforge-legacy
            server = externalUrl != null && !externalUrl.isBlank() ? external(externalUrl) : startEmbedded();
        }
        return server;
    }

    private static Server startEmbedded() {
        // TODO §160, D-EMBEDDED-PG-ORPHAN : une JVM tuée (PIT) laisse le postmaster. Le parent OS
        // est déjà le pid 1 pendant que la JVM vit ; le verrou epg-lock distingue un cluster encore servi.
        reapOrphanedEmbeddedPostgres();
        try {
            embedded = EmbeddedPostgres.builder()
                    // Nombreux contextes Spring en cache, chacun avec son pool : large marge.
                    .setServerConfig("max_connections", "800")
                    // Données jetables : durabilité inutile, démarrage et DDL plus rapides.
                    .setServerConfig("fsync", "off")
                    .setServerConfig("synchronous_commit", "off")
                    .setServerConfig("full_page_writes", "off")
                    .start();
        } catch (IOException | RuntimeException e) {
            throw new IllegalStateException(
                    "Impossible de démarrer PostgreSQL embarqué (zonky). Si les tests tournent sous root, "
                            + "initdb refuse de démarrer : les lancer avec un utilisateur non-root, ou fournir "
                            + "MYRMACTA_TEST_PG_URL / _USER / _PASSWORD (ancien nom FLOWFORGE_TEST_PG_* encore lu, flowforge-legacy ; voir docs/guides/GETTING-STARTED.md).",
                    e);
        }
        // Arrêt : zonky enregistre son propre shutdown hook et supprime le répertoire de données.
        return new Server("localhost", embedded.getPort(), "postgres", "postgres", "postgres");
    }

    private static String env(String defaultValue, String... names) {
        for (String name : names) {
            String value = System.getenv(name);
            if (value != null && !value.isEmpty()) {
                return value;
            }
        }
        return defaultValue;
    }

    private static Server external(String jdbcUrl) {
        // jdbc:postgresql://hôte:port/base
        java.net.URI uri = java.net.URI.create(jdbcUrl.substring("jdbc:".length()));
        int port = uri.getPort() > 0 ? uri.getPort() : 5432;
        String database = uri.getPath() == null || uri.getPath().length() < 2 ? "postgres" : uri.getPath().substring(1);
        String user = env("postgres", "MYRMACTA_TEST_PG_USER", "FLOWFORGE_TEST_PG_USER", "TEST_PG_USER"); // flowforge-legacy
        String password = env("", "MYRMACTA_TEST_PG_PASSWORD", "FLOWFORGE_TEST_PG_PASSWORD", "TEST_PG_PASSWORD"); // flowforge-legacy
        return new Server(uri.getHost(), port, database, user, password);
    }

    /**
     * Crée une base fraîche, y exécute le script d'initialisation réel du dépôt (schéma tenant +
     * rôle applicatif) et renvoie les coordonnées de connexion du rôle applicatif.
     */
    public static ApplicationDatabase newApplicationDatabase() {
        Server s = server();
        String database = "ff_" + UUID.randomUUID().toString().replace("-", "");
        try (Connection connection = adminConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + statement.enquoteIdentifier(database, true));
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot create database " + database, e);
        }
        try (Connection connection = DriverManager.getConnection(
                        s.urlFor(database), s.adminUser(), s.adminPassword());
                Statement statement = connection.createStatement()) {
            statement.execute(Files.readString(INIT_SQL, StandardCharsets.UTF_8));
        } catch (SQLException | IOException e) {
            throw new IllegalStateException("Cannot initialise database " + database + " from " + INIT_SQL, e);
        }
        return new ApplicationDatabase(s.urlFor(database), APP_ROLE, APP_PASSWORD);
    }

    public static void createSchema(String schemaName) {
        try (Connection connection = adminConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("CREATE SCHEMA IF NOT EXISTS " + statement.enquoteIdentifier(schemaName, true));
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot create schema " + schemaName, e);
        }
    }

    public static void dropSchema(String schemaName) {
        try (Connection connection = adminConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("DROP SCHEMA IF EXISTS " + statement.enquoteIdentifier(schemaName, true) + " CASCADE");
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot drop schema " + schemaName, e);
        }
    }

    /** Migre le schéma via le changelog applicatif réel (parité avec la prod). */
    public static void migrateSchema(String schemaName) {
        try (Connection connection = schemaConnection(schemaName)) {
            Database database = DatabaseFactory.getInstance()
                    .findCorrectDatabaseImplementation(new JdbcConnection(connection));
            database.setDefaultSchemaName(schemaName);
            Liquibase liquibase = new Liquibase(CHANGELOG, new ClassLoaderResourceAccessor(), database);
            liquibase.update();
        } catch (Exception e) {
            throw new IllegalStateException("Cannot migrate schema " + schemaName, e);
        }
    }

    /**
     * DataSource dont chaque connexion fixe search_path sur ce schéma — mirroir de
     * {@code application.yml}. Type concret {@link HikariDataSource} (pas {@code DataSource})
     * pour que l'appelant puisse la fermer explicitement ({@link HikariDataSource#close()}) et
     * éviter d'accumuler des pools de connexions non fermés sur l'instance partagée.
     */
    public static HikariDataSource dataSourceForSchema(String schemaName) {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(jdbcUrl());
        config.setUsername(adminUsername());
        config.setPassword(adminPassword());
        config.setConnectionInitSql("SET search_path TO " + schemaName + ", public");
        config.setMaximumPoolSize(5);
        return new HikariDataSource(config);
    }

    public static String jdbcUrl() {
        Server s = server();
        return s.urlFor(s.adminDatabase());
    }

    public static String adminUsername() {
        return server().adminUser();
    }

    public static String adminPassword() {
        return server().adminPassword();
    }

    private static Connection adminConnection() throws SQLException {
        return DriverManager.getConnection(jdbcUrl(), adminUsername(), adminPassword());
    }

    private static Connection schemaConnection(String schemaName) throws SQLException {
        Connection connection = adminConnection();
        try (Statement statement = connection.createStatement()) {
            statement.execute("SET search_path TO " + statement.enquoteIdentifier(schemaName, true) + ", public");
        }
        return connection;
    }

    /**
     * Processus candidat au nettoyage. {@code parentAlive} signifie que la JVM qui a lancé ce
     * PostgreSQL est encore là (pas seulement qu'un processus parent existe : le postmaster est
     * rattaché au pid 1 dès son démarrage).
     */
    record OrphanCandidate(String commandLine, boolean parentAlive) {}

    /** Processus dont la ligne de commande désigne un PostgreSQL zonky sous {@code tempDirectory} et dont la JVM est morte. */
    static List<OrphanCandidate> selectOrphans(List<OrphanCandidate> candidates, Path tempDirectory) {
        List<OrphanCandidate> selected = new ArrayList<>();
        for (OrphanCandidate candidate : candidates) {
            if (isOrphan(candidate, tempDirectory)) {
                selected.add(candidate);
            }
        }
        return selected;
    }

    static boolean isOrphan(OrphanCandidate candidate, Path tempDirectory) {
        if (candidate == null || candidate.parentAlive()) {
            return false;
        }
        return referencesEmbeddedTemp(candidate.commandLine(), tempDirectory);
    }

    /**
     * @param parentPid pid du parent, ou une valeur négative s'il n'existe pas
     * @param parentStillThere le parent renvoyé par l'OS existe encore
     * @param hasDataDirectory la ligne de commande porte un répertoire {@code epg} + chiffres sous le temporaire
     * @param dataDirectoryLockHeld le fichier {@code epg-lock} de ce répertoire est tenu, illisible, ou déjà verrouillé ici
     */
    static boolean owningJvmAlive(
            long parentPid, boolean parentStillThere, boolean hasDataDirectory, boolean dataDirectoryLockHeld) {
        if (hasDataDirectory && dataDirectoryLockHeld) {
            return true;
        }
        // Un parent autre que le pid 1 (JVM, pg_ctl, initdb, ou le postmaster d'un fils) est encore le propriétaire.
        return parentStillThere && parentPid > 1;
    }

    static boolean referencesEmbeddedTemp(String commandLine, Path tempDirectory) {
        return !zonkyPaths(commandLine, tempDirectory, false).isEmpty();
    }

    static Optional<Path> embeddedDataDirectory(String commandLine, Path tempDirectory) {
        List<Path> paths = zonkyPaths(commandLine, tempDirectory, true);
        return paths.isEmpty() ? Optional.empty() : Optional.of(paths.get(0));
    }

    /** Répertoire de données zonky, enfant direct du temporaire, après résolution du chemin réel. */
    static boolean mayDeleteDataDirectory(
            Path original,
            Path realPath,
            Path realTempDirectory,
            boolean referencedByLivingProcess,
            boolean lockHeld,
            boolean postmasterAlive) {
        if (referencedByLivingProcess || lockHeld || postmasterAlive || original == null || realPath == null) {
            return false;
        }
        // Un lien epgN → un autre dossier (même sous le temporaire) ne doit pas faire effacer la cible.
        // Le nom du dernier élément reste celui du répertoire réel : /tmp → /private/tmp sur macOS passe.
        if (Files.isSymbolicLink(original) || original.getFileName() == null || realPath.getFileName() == null
                || !original.getFileName().equals(realPath.getFileName())) {
            return false;
        }
        return isDirectEphemeralDataDirectory(realPath, realTempDirectory);
    }

    static boolean isDirectEphemeralDataDirectory(Path realPath, Path realTempDirectory) {
        if (realPath == null || realTempDirectory == null) {
            return false;
        }
        Path path = realPath.normalize();
        Path temp = realTempDirectory.normalize();
        if (path.equals(temp) || !path.startsWith(temp)) {
            return false;
        }
        Path relative = temp.relativize(path);
        return relative.getNameCount() == 1 && isEphemeralDataDirName(relative.getFileName().toString());
    }

    static boolean commandLineReferences(String commandLine, Path directory) {
        if (commandLine == null || commandLine.isBlank() || directory == null) {
            return false;
        }
        String haystack = commandLine.replace('\\', '/');
        String needle = directory.toString().replace('\\', '/');
        if (needle.endsWith("/")) {
            needle = needle.substring(0, needle.length() - 1);
        }
        if (needle.length() < 2) {
            return false;
        }
        boolean ignoreCase = needle.indexOf(':') >= 0;
        int from = 0;
        while (from < haystack.length()) {
            int index = indexOfPath(haystack, needle, from, ignoreCase);
            if (index < 0) {
                return false;
            }
            int end = index + needle.length();
            boolean boundary = index == 0 || isBoundary(haystack.charAt(index - 1));
            boolean ended = end >= haystack.length() || isSegmentEnd(haystack.charAt(end));
            if (boundary && ended) {
                return true;
            }
            from = index + 1;
        }
        return false;
    }

    /** Vrai si une autre JVM tient {@code epg-lock}, ou si le fichier n'est pas lisible. Fichier absent : libre. */
    static boolean dataDirectoryLockHeld(Path dataDirectory) {
        Path lockFile = dataDirectory.resolve("epg-lock");
        if (!Files.isRegularFile(lockFile)) {
            return false;
        }
        try (FileChannel channel = FileChannel.open(lockFile, java.nio.file.StandardOpenOption.WRITE)) {
            FileLock lock = channel.tryLock();
            if (lock == null) {
                return true;
            }
            lock.release();
            return false;
        } catch (OverlappingFileLockException heldHere) {
            return true;
        } catch (IOException unreadable) {
            return true;
        }
    }

    private static void reapOrphanedEmbeddedPostgres() {
        Path tempDirectory = Path.of(System.getProperty("java.io.tmpdir", ""));
        signalOrphans(tempDirectory, false);
        waitForExit(Duration.ofSeconds(5));
        signalOrphans(tempDirectory, true);
        waitForExit(Duration.ofSeconds(1));
        deleteOrphanDataDirectories(tempDirectory);
    }

    private static void signalOrphans(Path tempDirectory, boolean force) {
        for (ProcessHandle handle : ProcessHandle.allProcesses().toList()) {
            String commandLine = handle.info().commandLine().orElse("");
            if (!isOrphan(new OrphanCandidate(commandLine, owningJvmAlive(handle, commandLine, tempDirectory)), tempDirectory)) {
                continue;
            }
            if (!handle.isAlive()) {
                continue;
            }
            if (force) {
                handle.destroyForcibly();
            } else {
                handle.destroy();
            }
        }
    }

    private static boolean owningJvmAlive(ProcessHandle handle, String commandLine, Path tempDirectory) {
        Optional<ProcessHandle> parent = handle.parent();
        long parentPid = parent.map(ProcessHandle::pid).orElse(-1L);
        boolean parentStillThere = parent.filter(ProcessHandle::isAlive).isPresent();
        Optional<Path> dataDirectory = embeddedDataDirectory(commandLine, tempDirectory);
        boolean lockHeld = dataDirectory.map(EmbeddedPostgresSupport::dataDirectoryLockHeld).orElse(false);
        return owningJvmAlive(parentPid, parentStillThere, dataDirectory.isPresent(), lockHeld);
    }

    private static void waitForExit(Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (livingOrphans(Path.of(System.getProperty("java.io.tmpdir", ""))).isEmpty()) {
                return;
            }
            try {
                Thread.sleep(100);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private static List<ProcessHandle> livingOrphans(Path tempDirectory) {
        List<ProcessHandle> living = new ArrayList<>();
        for (ProcessHandle handle : ProcessHandle.allProcesses().toList()) {
            if (!handle.isAlive()) {
                continue;
            }
            String commandLine = handle.info().commandLine().orElse("");
            if (isOrphan(new OrphanCandidate(commandLine, owningJvmAlive(handle, commandLine, tempDirectory)), tempDirectory)) {
                living.add(handle);
            }
        }
        return living;
    }

    private static void deleteOrphanDataDirectories(Path tempDirectory) {
        if (!Files.isDirectory(tempDirectory)) {
            return;
        }
        List<ProcessHandle> remaining = livingOrphans(tempDirectory);
        if (remaining.stream().anyMatch(handle -> !mappedToDataDirectory(handle, tempDirectory))) {
            return;
        }
        try (DirectoryStream<Path> directories = Files.newDirectoryStream(tempDirectory, "epg*")) {
            for (Path directory : directories) {
                if (!Files.isDirectory(directory) || Files.isSymbolicLink(directory)) {
                    continue;
                }
                if (remaining.stream().anyMatch(handle -> usesDirectory(handle, directory, tempDirectory))) {
                    continue;
                }
                deleteIfOrphanData(directory, tempDirectory);
            }
        } catch (IOException ignored) {
            // le temporaire est illisible : on n'efface rien
        }
    }

    private static boolean mappedToDataDirectory(ProcessHandle handle, Path tempDirectory) {
        String commandLine = handle.info().commandLine().orElse("");
        return embeddedDataDirectory(commandLine, tempDirectory).isPresent() || workingDirectory(handle) != null;
    }

    private static boolean usesDirectory(ProcessHandle handle, Path directory, Path tempDirectory) {
        String commandLine = handle.info().commandLine().orElse("");
        if (embeddedDataDirectory(commandLine, tempDirectory).filter(path -> samePath(path, directory)).isPresent()) {
            return true;
        }
        Path cwd = workingDirectory(handle);
        return cwd != null && samePath(cwd, directory);
    }

    private static void deleteIfOrphanData(Path directory, Path tempDirectory) {
        try {
            Path real = directory.toRealPath();
            Path realTemp = tempDirectory.toRealPath();
            if (!mayDeleteDataDirectory(
                    directory,
                    real,
                    realTemp,
                    referencedByLivingProcess(directory),
                    lockHeldOrTooYoung(directory),
                    postmasterStillRunning(directory))) {
                return;
            }
            deleteTree(real);
        } catch (IOException ignored) {
            // chemin illisible ou déjà retiré par un autre démarrage
        }
    }

    private static boolean referencedByLivingProcess(Path directory) {
        for (ProcessHandle handle : ProcessHandle.allProcesses().toList()) {
            if (!handle.isAlive()) {
                continue;
            }
            String commandLine = handle.info().commandLine().orElse("");
            if (commandLineReferences(commandLine, directory)) {
                return true;
            }
            Path cwd = workingDirectory(handle);
            if (cwd != null && samePath(cwd, directory)) {
                return true;
            }
        }
        return false;
    }

    private static boolean lockHeldOrTooYoung(Path directory) {
        if (dataDirectoryLockHeld(directory)) {
            return true;
        }
        if (Files.isRegularFile(directory.resolve("epg-lock"))) {
            return false;
        }
        try {
            Duration age = Duration.between(Files.getLastModifiedTime(directory).toInstant(), Instant.now());
            return age.isNegative() || age.compareTo(Duration.ofSeconds(2)) < 0;
        } catch (IOException unreadable) {
            return true;
        }
    }

    private static boolean postmasterStillRunning(Path directory) {
        Path pidFile = directory.resolve("postmaster.pid");
        if (!Files.isRegularFile(pidFile)) {
            return false;
        }
        try {
            String first = Files.readString(pidFile).lines().findFirst().orElse("").trim();
            if (first.isEmpty()) {
                return false;
            }
            long pid = Long.parseLong(first);
            return ProcessHandle.of(pid)
                    .filter(ProcessHandle::isAlive)
                    .map(handle -> commandLineReferences(handle.info().commandLine().orElse(""), directory)
                            || (workingDirectory(handle) != null && samePath(workingDirectory(handle), directory)))
                    .orElse(false);
        } catch (IOException | NumberFormatException unreadable) {
            return true;
        }
    }

    private static Path workingDirectory(ProcessHandle handle) {
        Path link = Path.of("/proc", Long.toString(handle.pid()), "cwd");
        try {
            if (!Files.exists(link)) {
                return null;
            }
            return Files.readSymbolicLink(link);
        } catch (IOException | UnsupportedOperationException unavailable) {
            return null;
        }
    }

    private static boolean samePath(Path left, Path right) {
        return left.toAbsolutePath().normalize().equals(right.toAbsolutePath().normalize());
    }

    private static void deleteTree(Path root) throws IOException {
        if (Files.isSymbolicLink(root)) {
            return;
        }
        try (var walk = Files.walk(root)) {
            for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    private static List<Path> zonkyPaths(String commandLine, Path tempDirectory, boolean dataDirectoryOnly) {
        if (commandLine == null || commandLine.isBlank() || tempDirectory == null) {
            return List.of();
        }
        String haystack = commandLine.replace('\\', '/');
        String temp = tempDirectory.toString().replace('\\', '/');
        if (temp.endsWith("/")) {
            temp = temp.substring(0, temp.length() - 1);
        }
        if (temp.length() < 2 || "/".equals(temp)) {
            return List.of();
        }
        boolean ignoreCase = temp.indexOf(':') >= 0;
        List<Path> found = new ArrayList<>();
        int from = 0;
        while (from < haystack.length()) {
            int index = indexOfPath(haystack, temp, from, ignoreCase);
            if (index < 0) {
                break;
            }
            int after = index + temp.length();
            boolean boundary = index == 0 || isBoundary(haystack.charAt(index - 1));
            if (boundary && after < haystack.length() && haystack.charAt(after) == '/') {
                int segmentEnd = after + 1;
                while (segmentEnd < haystack.length() && !isSegmentEnd(haystack.charAt(segmentEnd))) {
                    segmentEnd++;
                }
                String segment = haystack.substring(after + 1, segmentEnd);
                if (zonkySegment(segment, dataDirectoryOnly)) {
                    found.add(tempDirectory.resolve(segment));
                }
            }
            from = index + 1;
        }
        return found;
    }

    private static boolean zonkySegment(String segment, boolean dataDirectoryOnly) {
        if (!dataDirectoryOnly && "embedded-pg".equals(segment)) {
            return true;
        }
        return isEphemeralDataDirName(segment);
    }

    private static boolean isEphemeralDataDirName(String name) {
        if (name.length() <= 3 || !name.startsWith("epg")) {
            return false;
        }
        for (int i = 3; i < name.length(); i++) {
            if (!Character.isDigit(name.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static int indexOfPath(String haystack, String needle, int from, boolean ignoreCase) {
        int last = haystack.length() - needle.length();
        for (int index = Math.max(0, from); index <= last; index++) {
            if (haystack.regionMatches(ignoreCase, index, needle, 0, needle.length())) {
                return index;
            }
        }
        return -1;
    }

    private static boolean isBoundary(char character) {
        return Character.isWhitespace(character) || character == '"' || character == '\'' || character == '=';
    }

    private static boolean isSegmentEnd(char character) {
        return character == '/' || Character.isWhitespace(character) || character == '"' || character == '\'';
    }
}
