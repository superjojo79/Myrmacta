package be.myrmacta.infrastructure.security.oidc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import be.myrmacta.support.OidcClientTestConfiguration;
import java.time.Instant;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Issue #185 (§176, lot 4) : appels machine et MCP avec un jeton d'application à la forme d'Entra ID ({@code tid},
 * {@code azp}, {@code idtyp}, app roles, pas de {@code tenant_id}), contre un fournisseur simulé et la vraie chaîne HTTP.
 */
@SpringBootTest(properties = {
    "app.security.m2m.audience=api-app-id",
    "app.security.m2m.tenant-claim=tid",
    "app.security.m2m.tenant-claim-value=3f1c2b9a-1111-2222-3333-444444444444",
    "app.security.m2m.trusted-client-ids=daemon-app-id"
})
@AutoConfigureMockMvc
@Import(OidcClientTestConfiguration.class)
class M2mEntraShapeTokenTest {

    private static final String DIRECTORY = "3f1c2b9a-1111-2222-3333-444444444444";
    static final FakeOidcProvider PROVIDER = new FakeOidcProvider();

    @DynamicPropertySource
    static void issuer(DynamicPropertyRegistry registry) {
        registry.add("app.security.m2m.issuer-uri", PROVIDER::issuer);
    }

    @Autowired
    MockMvc mockMvc;

    /** Jeton d'application valide, où {@code changes} remplace ou (valeur nulle) retire une claim. */
    private static String token(Map<String, Object> changes) {
        var claims = new HashMap<String, Object>(Map.of(
                "aud", "api-app-id",
                "tid", DIRECTORY,
                "azp", "daemon-app-id",
                "sub", "service-principal-id",
                "idtyp", "app",
                "roles", List.of("API_SERVICE")));
        changes.forEach((name, value) -> {
            if ("".equals(value)) {
                claims.remove(name);
            } else {
                claims.put(name, value);
            }
        });
        return PROVIDER.accessToken(claims);
    }

    private MockHttpServletResponse mcp(String token, String session, String method, String params) throws Exception {
        var request = post("/api/m2m/mcp")
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .header("Accept", "application/json, text/event-stream")
                .content("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"" + method + "\",\"params\":" + params + "}");
        if (session != null) {
            request.header("Mcp-Session-Id", session);
        }
        return mockMvc.perform(request).andReturn().getResponse();
    }

    private MockHttpServletResponse initialize(String token) throws Exception {
        return mcp(token, null, "initialize", """
                {"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"t","version":"1"}}""");
    }

    private void assertStatus(int status, Map<String, Object> changes) throws Exception {
        assertThat(initialize(token(changes)).getStatus()).as(changes.toString()).isEqualTo(status);
    }

    @Test
    void anApplicationTokenReachesTheMcpServerAndItsTools() throws Exception {
        String token = token(Map.of());
        var initialized = initialize(token);
        assertThat(initialized.getStatus()).isEqualTo(200);

        var called = mcp(token, initialized.getHeader("Mcp-Session-Id"), "tools/call",
                "{\"name\":\"list_dossier_types\",\"arguments\":{}}");

        assertThat(called.getContentAsString()).contains("\"isError\":false");
    }

    @Test
    void aTokenForAnotherApiIsRefused() throws Exception {
        assertStatus(401, Map.of("aud", "another-api"));
        assertStatus(401, Map.of("aud", ""));
    }

    @Test
    void aTokenFromAnotherIssuerOrExpiredIsRefused() throws Exception {
        assertStatus(401, Map.of("iss", "https://sts.windows.net/" + DIRECTORY + "/"));
        assertStatus(401, Map.of("exp", Date.from(Instant.now().minusSeconds(600))));
    }

    @Test
    void aTokenThatIsNotProvablyAnApplicationTokenIsRefused() throws Exception {
        assertStatus(401, Map.of("idtyp", ""));
        assertStatus(401, Map.of("idtyp", "user"));
        assertStatus(401, Map.of("scp", "access_as_user"));
        assertStatus(401, Map.of("scope", "openid"));
    }

    @Test
    void anUnlistedClientIsRefusedOnEveryMachineRoute() throws Exception {
        assertStatus(401, Map.of("azp", ""));
        assertStatus(401, Map.of("azp", "rogue-app-id"));
        // Ni « sub » ni « client_id » ne remplacent « azp » : la liste désigne des applications clientes.
        assertStatus(401, Map.of("azp", "rogue-app-id", "sub", "daemon-app-id", "client_id", "daemon-app-id"));

        var execute = mockMvc.perform(post("/api/m2m/connectors/00000000-0000-0000-0000-000000000000/execute")
                        .header("Authorization", "Bearer " + token(Map.of("azp", "rogue-app-id"))))
                .andReturn().getResponse();
        assertThat(execute.getStatus()).isEqualTo(401);
    }

    @Test
    void anotherDirectoryIsForbidden() throws Exception {
        assertStatus(403, Map.of("tid", "another"));
        assertStatus(403, Map.of("tid", ""));
        assertStatus(403, Map.of("tid", "", "tenant_id", "tenant_dev"));
    }

    @Test
    void anApplicationWithoutTheRoleIsForbidden() throws Exception {
        assertStatus(403, Map.of("roles", ""));
        assertStatus(403, Map.of("roles", List.of("TENANT_ADMIN")));
    }
}
