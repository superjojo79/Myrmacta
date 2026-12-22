package be.myrmacta.infrastructure.connector.sftp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.domain.connector.model.SftpConnectionConfig;
import be.myrmacta.domain.connector.model.SftpConnectionException;
import be.myrmacta.domain.connector.model.SftpFileTooLargeException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Arrays;
import java.util.Base64;
import net.schmizz.sshj.SSHClient;
import net.schmizz.sshj.common.KeyType;
import org.junit.jupiter.api.Test;

/**
 * No real SFTP server (D-SFTP-TEST = mocké uniquement, requirements) — only the
 * connection-failure wrapping is exercised here (fast: connection refused on an unused local
 * port, no network round-trip). Behavior against a real server is proven indirectly through
 * {@code BatchImportConnectorTest} against the {@code SftpClientPort} contract this adapter
 * implements.
 */
class SshjSftpClientAdapterTest {

    private final SshjSftpClientAdapter adapter = new SshjSftpClientAdapter();

    // Port 1 is a well-known privileged port with nothing listening in any CI/dev environment —
    // connection is refused immediately, no timeout wait.
    private static final SftpConnectionConfig UNREACHABLE =
            new SftpConnectionConfig("127.0.0.1", 1, "user", "password", null, "PASSWORD", "SHA256:unused");

    @Test
    void listFiles_connectionFailure_wrapsAsSftpConnectionException() {
        assertThatThrownBy(() -> adapter.listFiles(UNREACHABLE, "/in", "*.csv"))
                .isInstanceOf(SftpConnectionException.class);
    }

    @Test
    void download_connectionFailure_wrapsAsSftpConnectionException() {
        assertThatThrownBy(() -> adapter.download(UNREACHABLE, "/in/a.csv", 1_000L))
                .isInstanceOf(SftpConnectionException.class);
    }

    @Test
    void archive_connectionFailure_wrapsAsSftpConnectionException() {
        assertThatThrownBy(() -> adapter.archive(UNREACHABLE, "/in/a.csv", "/archive"))
                .isInstanceOf(SftpConnectionException.class);
    }

    // --- readBounded (revue adversariale, connecteurs-cible lot B1 : TOCTOU sur maxFileBytes) ---
    //
    // Un serveur SFTP peut annoncer une taille au listing puis servir davantage d'octets réels au
    // download — readBounded doit détecter ce dépassement sans jamais matérialiser plus que
    // maxBytes + 1 octets en mémoire (pas de readAllBytes() sans limite). Testé directement en
    // isolation sur un InputStream simple : pas besoin d'un vrai serveur SSH (D-SFTP-TEST).

    @Test
    void readBounded_streamWithinLimit_returnsAllBytes() throws Exception {
        byte[] data = "hello".getBytes(StandardCharsets.UTF_8);
        byte[] result = SshjSftpClientAdapter.readBounded(new ByteArrayInputStream(data), 10L, "/in/a.csv");
        assertThat(result).isEqualTo(data);
    }

    @Test
    void readBounded_streamExceedingLimit_throwsWithoutBufferingTheWholeStream() {
        byte[] data = "this is way more than the limit allows".getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() ->
                        SshjSftpClientAdapter.readBounded(new ByteArrayInputStream(data), 4L, "/in/lying.csv"))
                .isInstanceOf(SftpFileTooLargeException.class)
                .hasMessageContaining("/in/lying.csv");
    }

    // --- Format de la clé privée. Clés générées à la volée : aucune clé dans le dépôt. ---

    @Test
    void loadPrivateKey_openSshFormat_readsTheKey() throws Exception {
        KeyPair pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        try (SSHClient ssh = new SSHClient()) {
            var key = SshjSftpClientAdapter.loadPrivateKey(ssh, openSshEd25519(pair));
            assertThat(key.getType()).isEqualTo(KeyType.ED25519);
            assertThat(key.getPrivate()).isNotNull();
        }
    }

    @Test
    void loadPrivateKey_pemFormat_readsTheKey() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        String pem = pem("PRIVATE KEY", generator.generateKeyPair().getPrivate().getEncoded());
        try (SSHClient ssh = new SSHClient()) {
            var key = SshjSftpClientAdapter.loadPrivateKey(ssh, pem);
            assertThat(key.getType()).isEqualTo(KeyType.RSA);
            assertThat(key.getPrivate()).isNotNull();
        }
    }

    @Test
    void loadPrivateKey_notAKey_failsWithIOException() throws Exception {
        try (SSHClient ssh = new SSHClient()) {
            assertThatThrownBy(() -> SshjSftpClientAdapter.loadPrivateKey(ssh, "not a key").getPrivate())
                    .isInstanceOf(IOException.class);
        }
    }

    private static String pem(String label, byte[] der) {
        return "-----BEGIN " + label + "-----\n"
                + Base64.getMimeEncoder(70, new byte[] {'\n'}).encodeToString(der)
                + "\n-----END " + label + "-----\n";
    }

    /** Format {@code openssh-key-v1} non chiffré, celui que {@code ssh-keygen} écrit par défaut. */
    private static String openSshEd25519(KeyPair pair) throws IOException {
        byte[] publicKey = last32(pair.getPublic().getEncoded());
        byte[] seed = last32(pair.getPrivate().getEncoded());
        byte[] publicBlob = fields("ssh-ed25519".getBytes(StandardCharsets.US_ASCII), publicKey);

        var secret = new ByteArrayOutputStream();
        var out = new DataOutputStream(secret);
        out.writeInt(42);
        out.writeInt(42);
        out.write(publicBlob);
        byte[] seedAndPublic = Arrays.copyOf(seed, 64);
        System.arraycopy(publicKey, 0, seedAndPublic, 32, 32);
        out.write(fields(seedAndPublic, new byte[0]));
        for (int pad = 1; secret.size() % 8 != 0; pad++) {
            secret.write(pad);
        }

        var file = new ByteArrayOutputStream();
        file.write("openssh-key-v1\0".getBytes(StandardCharsets.US_ASCII));
        byte[] none = "none".getBytes(StandardCharsets.US_ASCII);
        file.write(fields(none, none, new byte[0]));
        new DataOutputStream(file).writeInt(1);
        file.write(fields(publicBlob, secret.toByteArray()));
        return pem("OPENSSH PRIVATE KEY", file.toByteArray());
    }

    private static byte[] fields(byte[]... values) throws IOException {
        var bytes = new ByteArrayOutputStream();
        var out = new DataOutputStream(bytes);
        for (byte[] value : values) {
            out.writeInt(value.length);
            out.write(value);
        }
        return bytes.toByteArray();
    }

    private static byte[] last32(byte[] encoded) {
        return Arrays.copyOfRange(encoded, encoded.length - 32, encoded.length);
    }
}
