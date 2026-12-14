package be.myrmacta.infrastructure.web.promotion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import be.myrmacta.domain.promotion.port.out.UiAppRepository;
import be.myrmacta.infrastructure.security.SecurityHeadersCustomizer;
import be.myrmacta.support.OidcClientTestConfiguration;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/** Portail applicatif : chaîne de sécurité BFF réelle, CSP propre à {@code /app/**}, coquille, 404 uniforme. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(OidcClientTestConfiguration.class)
class UiPortalApiTest {

    private static final String TENANT = "tenant_dev";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UiAppRepository repository;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    @AfterEach
    void wipe() {
        jdbc.update("delete from ui_app");
    }

    private void install(String id) {
        repository.replace(TENANT, id, Map.of("app.yaml", "id: " + id + "\n"), "sha", "u1", Instant.parse("2026-12-14T10:00:00Z"));
    }

    private static RequestPostProcessor user() {
        return oidcLogin()
                .idToken(token -> token.claim("tenant_id", TENANT).claim("email", "ada@example.com").claim("name", "Ada"))
                .authorities(new SimpleGrantedAuthority("ROLE_WORKFLOW_ADMIN"));
    }

    @Test
    void anAuthenticatedUserGetsTheShellWithTheStrictPortalHeaders() throws Exception {
        install("demo");
        MockHttpServletResponse response = mockMvc.perform(get("/app/demo/").with(user())).andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentType()).startsWith("text/html");
        assertThat(response.getContentAsString()).contains("<base href=\"/tenant_dev/app/demo/\">").contains("data-app-id=\"demo\"")
                .doesNotContain("{{");
        assertPortalHeaders(response);
        assertThat(response.getHeader("Cache-Control")).contains("no-store");
    }

    @Test
    void everyRouteOfTheInterfaceGetsTheShellAndTheBareIdToo() throws Exception {
        install("demo");
        for (String path : new String[] {"/app/demo", "/app/demo/", "/app/demo/screens/arrivees", "/app/demo/a/b/c"}) {
            MockHttpServletResponse response = mockMvc.perform(get(path).with(user())).andReturn().getResponse();
            assertThat(response.getStatus()).as(path).isEqualTo(200);
            assertThat(response.getContentAsString()).as(path).contains("data-app-id=\"demo\"");
        }
    }

    @Test
    void anUnknownOrMalformedIdIsAnIdentical404WithTheSamePortalHeaders() throws Exception {
        install("demo");
        for (String path : new String[] {"/app/other/", "/app/Demo/", "/app/demo.evil/", "/app/_ui/x", "/app/"}) {
            MockHttpServletResponse response = mockMvc.perform(get(path).with(user())).andReturn().getResponse();
            assertThat(response.getStatus()).as(path).isEqualTo(404);
            assertThat(response.getContentAsString()).as(path).isEmpty();
            assertPortalHeaders(response);
        }
    }

    @Test
    void anAnonymousNavigationIsSentToTheLoginAndNeverSeesTheShell() throws Exception {
        install("demo");
        MockHttpServletResponse response = mockMvc.perform(get("/app/demo/")).andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(302);
        assertThat(response.getRedirectedUrl()).endsWith("/oauth2/authorization/oidc");
        assertThat(response.getContentAsString()).doesNotContain("data-app-id");
        // même réponse pour un identifiant inconnu : l'existence d'une interface ne fuit pas à un anonyme
        assertThat(mockMvc.perform(get("/app/nope/")).andReturn().getResponse().getStatus()).isEqualTo(302);
    }

    /** Un seul en-tête CSP par réponse, du portail pour /app et /app/**, de l'administration ailleurs, sous le context-path réel. */
    @Test
    void theCspFollowsThePathUnderTheRealContextPathToo() throws Exception {
        install("demo");
        String[] portal = {"/app", "/app/", "/app/x/y", "/app/demo/"};
        String[] other = {"/appx", "/APP/x", "/application", "/app-x/y", "/apps"};
        for (String prefix : new String[] {"", "/tenant_dev"}) {
            for (String path : portal) {
                MockHttpServletResponse r = mockMvc.perform(get(prefix + path).contextPath(prefix).with(user())).andReturn().getResponse();
                assertThat(r.getHeaders("Content-Security-Policy")).as(prefix + path).hasSize(1);
                assertThat(r.getHeader("Content-Security-Policy")).as(prefix + path)
                        .startsWith(SecurityHeadersCustomizer.APP_CONTENT_SECURITY_POLICY);
            }
            for (String path : other) {
                MockHttpServletResponse r = mockMvc.perform(get(prefix + path).contextPath(prefix).with(user())).andReturn().getResponse();
                assertThat(r.getHeaders("Content-Security-Policy")).as(prefix + path).hasSize(1);
                assertThat(r.getHeader("Content-Security-Policy")).as(prefix + path)
                        .startsWith(SecurityHeadersCustomizer.CONTENT_SECURITY_POLICY);
            }
        }
    }

    /** État assumé jusqu'en A3b : tout utilisateur connecté du tenant, sans groupe ni rôle, voit la coquille d'une interface existante. */
    @Test
    void untilGroupsApplyAnyAuthenticatedUserSeesTheShell() throws Exception {
        install("demo");
        RequestPostProcessor plain = oidcLogin().idToken(token -> token.claim("tenant_id", TENANT).claim("email", "x@example.org").claim("name", "X"));
        assertThat(mockMvc.perform(get("/app/demo/").with(plain)).andReturn().getResponse().getStatus()).isEqualTo(200);
        assertThat(mockMvc.perform(get("/app/nope/").with(plain)).andReturn().getResponse().getStatus()).isEqualTo(404);
    }

    @Test
    void aSubstitutedValueIsNeverReadAsANewField() throws Exception {
        install("demo");
        String html = mockMvc.perform(get("/app/demo/").with(user())).andReturn().getResponse().getContentAsString();
        assertThat(html).doesNotContain("{{").contains("data-ui-root=\"/tenant_dev/app/demo/_ui/\"");
    }

    @Test
    void onlyReadsAreServed() throws Exception {
        install("demo");
        assertThat(mockMvc.perform(post("/app/demo/").with(user()).with(org.springframework.security.test.web.servlet.request
                .SecurityMockMvcRequestPostProcessors.csrf())).andReturn().getResponse().getStatus()).isEqualTo(405);
    }

    @Test
    void theRestOfTheApplicationKeepsItsOwnCsp() throws Exception {
        MockHttpServletResponse response = mockMvc.perform(get("/api/auth/me").with(user())).andReturn().getResponse();
        assertThat(response.getHeaders("Content-Security-Policy")).hasSize(1);
        assertThat(response.getHeader("Content-Security-Policy")).startsWith(SecurityHeadersCustomizer.CONTENT_SECURITY_POLICY)
                .contains("style-src 'self' 'unsafe-inline'");
    }

    private static void assertPortalHeaders(MockHttpServletResponse response) {
        assertThat(response.getHeaders("Content-Security-Policy")).hasSize(1);
        String csp = response.getHeader("Content-Security-Policy");
        assertThat(csp).startsWith(SecurityHeadersCustomizer.APP_CONTENT_SECURITY_POLICY).doesNotContain("unsafe-inline")
                .doesNotContain("unsafe-eval").contains("; report-uri ").endsWith("; report-to csp-endpoint");
        assertThat(response.getHeader("X-Frame-Options")).isEqualTo("DENY");
        assertThat(response.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(response.getHeader("Referrer-Policy")).isEqualTo("strict-origin-when-cross-origin");
    }
}
