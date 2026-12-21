package be.myrmacta.infrastructure.web.overlay;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import be.myrmacta.support.OidcClientTestConfiguration;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.util.Base64;
import java.util.HexFormat;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * TODO §163 (D-OVERLAY-ADMIN) — administration des overlays par la vraie chaîne HTTP, sécurité et base : relecture du répertoire,
 * retrait, révocation persistée, droits, CSRF, messages sans écho de la valeur saisie.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(OidcClientTestConfiguration.class)
class OverlayAdminApiTest {

    private static final String TENANT = "tenant_dev";
    private static final KeyPair KEY = key();
    private static final Path DIRECTORY = directory();

    @DynamicPropertySource
    static void overlays(DynamicPropertyRegistry registry) {
        registry.add("app.overlays.enabled", () -> "true");
        registry.add("app.overlays.directory", DIRECTORY::toString);
        registry.add("app.overlays.trusted-keys[0].id", () -> "acme");
        registry.add("app.overlays.trusted-keys[0].public-key", () -> Base64.getEncoder().encodeToString(KEY.getPublic().getEncoded()));
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;

    @BeforeEach
    @AfterEach
    void reset() throws Exception {
        jdbc.update("delete from overlay_revocation");
        deleteTree(DIRECTORY.resolve("probe"));
        mockMvc.perform(post("/api/overlays/rescan").with(admin()).with(csrf())).andExpect(status().isOk());
    }

    private static RequestPostProcessor admin() {
        return oidcLogin().idToken(t -> t.claim("tenant_id", TENANT).claim("email", "admin@example.org"))
                .authorities(new SimpleGrantedAuthority("ROLE_TENANT_ADMIN"));
    }

    private static RequestPostProcessor plain() {
        return oidcLogin().idToken(t -> t.claim("tenant_id", TENANT).claim("email", "ada@example.org"))
                .authorities(new SimpleGrantedAuthority("ROLE_WORKFLOW_ADMIN"));
    }

    @Test
    void anAdminRescansListsUnloadsAndRevokes() throws Exception {
        String hash = installProbe();

        mockMvc.perform(post("/api/overlays/rescan").with(admin()).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.loaded[0]").value("probe"));
        mockMvc.perform(post("/api/overlays/rescan").with(admin()).with(csrf()))
                .andExpect(jsonPath("$.loaded").isEmpty())
                .andExpect(jsonPath("$.unchanged[0]").value("probe"));
        mockMvc.perform(get("/api/overlays").with(admin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.installed[0].id").value("probe"))
                .andExpect(jsonPath("$.installed[0].wasmSha256").value(hash))
                .andExpect(jsonPath("$.revokedHashes").isEmpty());

        mockMvc.perform(delete("/api/overlays/probe").with(admin()).with(csrf())).andExpect(status().isNoContent());
        mockMvc.perform(delete("/api/overlays/probe").with(admin()).with(csrf())).andExpect(status().isNotFound());

        mockMvc.perform(post("/api/overlays/rescan").with(admin()).with(csrf()))
                .andExpect(jsonPath("$.loaded[0]").value("probe"));
        mockMvc.perform(post("/api/overlays/revocations").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"kind\":\"hash\",\"value\":\"" + hash + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unloaded[0]").value("probe"));
        assertThat(jdbc.queryForList("select revoked_value from overlay_revocation where kind = 'HASH'", String.class)).containsExactly(hash);
        mockMvc.perform(get("/api/overlays").with(admin()))
                .andExpect(jsonPath("$.installed").isEmpty())
                .andExpect(jsonPath("$.revokedHashes[0]").value(hash));
        mockMvc.perform(post("/api/overlays/rescan").with(admin()).with(csrf()))
                .andExpect(jsonPath("$.loaded").isEmpty())
                .andExpect(jsonPath("$.rejected.probe").value("HASH_REVOKED"));
    }

    @Test
    void revokingTheSigningKeyUnloadsAndPersists() throws Exception {
        installProbe();
        mockMvc.perform(post("/api/overlays/rescan").with(admin()).with(csrf())).andExpect(status().isOk());
        mockMvc.perform(post("/api/overlays/revocations").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"kind\":\"key\",\"value\":\"acme\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unloaded[0]").value("probe"));
        assertThat(jdbc.queryForList("select revoked_value from overlay_revocation where kind = 'KEY'", String.class)).containsExactly("acme");
        mockMvc.perform(get("/api/overlays").with(admin())).andExpect(jsonPath("$.revokedKeys[0]").value("acme"));
    }

    @Test
    void badRequestsGetAFixedMessageThatNeverEchoesTheInput() throws Exception {
        for (String body : new String[] {
            "{\"kind\":\"hash\",\"value\":\"<script>x</script>\"}",
            "{\"kind\":\"key\",\"value\":\"not-a-trusted-key\"}",
            "{\"kind\":\"other\",\"value\":\"x\"}",
            "{\"kind\":\"hash\"}",
            "{}"}) {
            mockMvc.perform(post("/api/overlays/revocations").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error").value("invalid overlay request"));
        }
        mockMvc.perform(delete("/api/overlays/Bad_Id").with(admin()).with(csrf()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid overlay request"));
        assertThat(jdbc.queryForObject("select count(*) from overlay_revocation", Integer.class)).isZero();
    }

    @Test
    void onlyATenantAdminWithCsrfCanUseIt() throws Exception {
        mockMvc.perform(get("/api/overlays").with(plain())).andExpect(status().isForbidden());
        mockMvc.perform(post("/api/overlays/rescan").with(plain()).with(csrf())).andExpect(status().isForbidden());
        mockMvc.perform(delete("/api/overlays/probe").with(plain()).with(csrf())).andExpect(status().isForbidden());
        mockMvc.perform(post("/api/overlays/revocations").with(plain()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"kind\":\"key\",\"value\":\"acme\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/overlays/rescan").with(admin())).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/overlays")).andExpect(status().is4xxClientError());
    }

    private static String installProbe() throws IOException {
        byte[] wasm = probe();
        String hash = sha256(wasm);
        byte[] manifest = ("{\"id\":\"probe\",\"version\":\"1.0.0\",\"apiVersion\":1,\"signer\":\"acme\",\"wasmSha256\":\"" + hash + "\"}")
                .getBytes(StandardCharsets.UTF_8);
        Path dir = Files.createDirectories(DIRECTORY.resolve("probe"));
        Files.write(dir.resolve("overlay.json"), manifest);
        Files.write(dir.resolve("overlay.wasm"), wasm);
        Files.write(dir.resolve("overlay.sig"), sign(manifest));
        return hash;
    }

    private static byte[] sign(byte[] manifest) {
        try {
            byte[] domain = "myrmacta-overlay-v1\0".getBytes(StandardCharsets.UTF_8);
            Signature s = Signature.getInstance("Ed25519");
            s.initSign(KEY.getPrivate());
            s.update(domain);
            s.update(manifest);
            return s.sign();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String sha256(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] probe() throws IOException {
        try (InputStream in = OverlayAdminApiTest.class.getResourceAsStream("/overlay/probe.wasm")) {
            return in.readAllBytes();
        }
    }

    private static KeyPair key() {
        try {
            return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Path directory() {
        try {
            return Files.createTempDirectory("overlays-api-test");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void deleteTree(Path dir) throws IOException {
        if (Files.isDirectory(dir)) {
            try (var files = Files.list(dir)) {
                for (Path f : files.toList()) {
                    Files.delete(f);
                }
            }
            Files.delete(dir);
        }
    }
}
