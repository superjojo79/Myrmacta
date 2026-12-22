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

    @Autowired
    private be.myrmacta.domain.user.port.in.UserGroupsUseCase userGroups;

    @Autowired
    private be.myrmacta.domain.user.port.out.KnownUserRepository knownUsers;

    @Autowired
    private be.myrmacta.domain.promotion.port.in.UiAppAccessUseCase accessUseCase;

    @BeforeEach
    @AfterEach
    void wipe() {
        jdbc.update("delete from ui_app_access");
        jdbc.update("delete from ui_app");
        for (var group : userGroups.list()) {
            if (group.code().startsWith("PORTAL_")) {
                userGroups.delete(group.code());
            }
        }
    }

    private void install(String id) {
        repository.replace(TENANT, id, Map.of("app.yaml", "id: " + id + "\n"), "sha", "u1", Instant.parse("2026-12-14T10:00:00Z"));
    }

    private void installFiles(String id, Map<String, String> files) {
        repository.replace(TENANT, id, files, "sha-" + files.hashCode(), "u1", Instant.parse("2026-12-14T10:00:00Z"));
    }

    private static RequestPostProcessor user() {
        return oidcLogin()
                .idToken(token -> token.claim("tenant_id", TENANT).claim("email", "ada@example.com").claim("name", "Ada"))
                .authorities(new SimpleGrantedAuthority("ROLE_TENANT_ADMIN"));
    }

    private static RequestPostProcessor member(String subject) {
        return oidcLogin()
                .idToken(token -> token.subject(subject).claim("tenant_id", TENANT).claim("email", subject + "@example.org").claim("name", subject))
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

    /** Un utilisateur connecté sans groupe ni rôle n'ouvre rien : l'accès est fermé par défaut (A3b.1). */
    @Test
    void anAuthenticatedUserWithoutGroupOpensNothing() throws Exception {
        install("demo");
        RequestPostProcessor plain = oidcLogin().idToken(token -> token.claim("tenant_id", TENANT).claim("email", "x@example.org").claim("name", "X"));
        assertThat(mockMvc.perform(get("/app/demo/").with(plain)).andReturn().getResponse().getStatus()).isEqualTo(404);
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

    // ---- fichiers de l'interface (A3a.2)

    @Test
    void aSpecFileIsServedWithItsTypeAnEtagAndPrivateRevalidation() throws Exception {
        installFiles("demo", Map.of("app.yaml", "id: demo\n", "screens/a.yaml", "id: a\n"));
        MockHttpServletResponse response = mockMvc.perform(get("/app/demo/_ui/screens/a.yaml").with(user())).andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentType()).isEqualTo("text/yaml;charset=UTF-8");
        assertThat(response.getContentAsString()).isEqualTo("id: a\n");
        assertThat(response.getHeader("ETag")).startsWith("\"").hasSize(66);
        assertThat(response.getHeader("Cache-Control")).contains("private").contains("no-cache");
        assertThat(response.getHeader("Cross-Origin-Resource-Policy")).isEqualTo("same-origin");
        assertThat(response.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(response.getHeaders("Content-Security-Policy")).hasSize(1);
        assertThat(response.getHeader("Content-Security-Policy")).startsWith(SecurityHeadersCustomizer.APP_CONTENT_SECURITY_POLICY);
        MockHttpServletResponse again = mockMvc.perform(get("/app/demo/_ui/screens/a.yaml").with(user())
                .header("If-None-Match", response.getHeader("ETag"))).andReturn().getResponse();
        assertThat(again.getStatus()).isEqualTo(304);
        assertThat(again.getContentAsString()).isEmpty();
        assertThat(again.getHeader("ETag")).isEqualTo(response.getHeader("ETag"));
        assertThat(again.getHeader("Cache-Control")).contains("private").contains("no-cache");
        assertThat(again.getHeader("Cross-Origin-Resource-Policy")).isEqualTo("same-origin");
        assertThat(again.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
        MockHttpServletResponse stale = mockMvc.perform(get("/app/demo/_ui/screens/a.yaml").with(user())
                .header("If-None-Match", "\"stale\"")).andReturn().getResponse();
        assertThat(stale.getStatus()).isEqualTo(200);
        assertThat(stale.getContentAsString()).isEqualTo("id: a\n");
    }

    @Test
    void aSvgIsServedInASandboxWithNoPermissionAtAll() throws Exception {
        installFiles("demo", Map.of("app.yaml", "id: demo\n", "assets/logo.svg", "<svg xmlns=\"http://www.w3.org/2000/svg\"/>"));
        MockHttpServletResponse response = mockMvc.perform(get("/app/demo/_ui/assets/logo.svg").with(user())).andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentType()).isEqualTo("image/svg+xml");
        assertThat(response.getHeaders("Content-Security-Policy")).containsExactly("sandbox; default-src 'none'; style-src 'none'; frame-ancestors 'none'");
        assertThat(response.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
        // la revalidation garde la CSP du SVG : un navigateur fusionne les en-têtes d'un 304 dans sa copie
        MockHttpServletResponse again = mockMvc.perform(get("/app/demo/_ui/assets/logo.svg").with(user())
                .header("If-None-Match", response.getHeader("ETag"))).andReturn().getResponse();
        assertThat(again.getStatus()).isEqualTo(304);
        assertThat(again.getHeaders("Content-Security-Policy")).containsExactly("sandbox; default-src 'none'; style-src 'none'; frame-ancestors 'none'");
        assertThat(again.getHeader("Cache-Control")).contains("private").contains("no-cache");
    }

    @Test
    void aChangedInterfaceIsServedAtOnceNotFromAStaleCopy() throws Exception {
        installFiles("demo", Map.of("app.yaml", "id: demo\nv: 1\n"));
        assertThat(mockMvc.perform(get("/app/demo/_ui/app.yaml").with(user())).andReturn().getResponse().getContentAsString()).contains("v: 1");
        installFiles("demo", Map.of("app.yaml", "id: demo\nv: 2\n"));
        assertThat(mockMvc.perform(get("/app/demo/_ui/app.yaml").with(user())).andReturn().getResponse().getContentAsString()).contains("v: 2");
    }

    @Test
    void theIndexListsTheServedFilesOnlyAndFollowsTheSameAccessRules() throws Exception {
        installFiles("demo", Map.of("app.yaml", "id: demo\n", "screens/a.yaml", "x: 1\n", "assets/logo.svg", "<svg/>", "evil.html", "x", "x.png", "x"));
        MockHttpServletResponse response = mockMvc.perform(get("/app/demo/_ui").with(user())).andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentType()).startsWith("application/json");
        assertThat(response.getContentAsString()).isEqualTo("{\"files\":[\"app.yaml\",\"assets/logo.svg\",\"screens/a.yaml\"]}");
        assertThat(response.getHeader("Cache-Control")).contains("no-store");
        assertThat(mockMvc.perform(get("/app/demo/_ui/").with(user())).andReturn().getResponse().getStatus()).isEqualTo(200);
        MockHttpServletResponse unknown = mockMvc.perform(get("/app/nope/_ui").with(user())).andReturn().getResponse();
        assertThat(unknown.getStatus()).isEqualTo(404);
        assertThat(unknown.getContentAsString()).isEmpty();
        assertThat(mockMvc.perform(get("/app/demo/_ui")).andReturn().getResponse().getStatus()).isEqualTo(302);
    }

    @Test
    void onlyAllowedTypesAndExactPathsAreServedAndEverythingElseIsTheSame404() throws Exception {
        installFiles("demo", Map.of("app.yaml", "id: demo\n", "evil.html", "<script>alert(1)</script>", "run.js", "alert(1)", "x.png", "png",
                "noext", "x"));
        for (String path : new String[] {"evil.html", "run.js", "x.png", "noext", "missing.yaml", "../app.yaml", "screens/../app.yaml",
                "%2e%2e/app.yaml", "%2e%2e%2fapp.yaml", "screens%2f..%2fapp.yaml", "screens%5c..%5capp.yaml", "screens;x/../app.yaml",
                "%C3%A9.yaml", ".git/config", "app.yaml/", "APP.yaml", "app.yaml%00.svg"}) {
            MockHttpServletResponse response = mockMvc.perform(get("/app/demo/_ui/" + path).with(user())).andReturn().getResponse();
            assertThat(response.getStatus()).as(path).isIn(400, 404);
            assertThat(response.getContentAsString()).as(path).doesNotContain("alert").doesNotContain("id: demo");
        }
        MockHttpServletResponse unknown = mockMvc.perform(get("/app/nope/_ui/app.yaml").with(user())).andReturn().getResponse();
        assertThat(unknown.getStatus()).isEqualTo(404);
        assertThat(unknown.getContentAsString()).isEmpty();
    }

    @Test
    void anAnonymousVisitorGetsNoFile() throws Exception {
        installFiles("demo", Map.of("app.yaml", "id: demo\n"));
        MockHttpServletResponse response = mockMvc.perform(get("/app/demo/_ui/app.yaml")).andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(302);
        assertThat(response.getContentAsString()).doesNotContain("id: demo");
    }

    @Test
    void theContentTypeComesFromTheExtensionOnly() {
        assertThat(UiPortalController.contentType("a.yaml")).isEqualTo("text/yaml;charset=UTF-8");
        assertThat(UiPortalController.contentType("a.YML")).isEqualTo("text/yaml;charset=UTF-8");
        assertThat(UiPortalController.contentType("i18n/fr.yaml")).isEqualTo("text/yaml;charset=UTF-8");
        assertThat(UiPortalController.contentType("a.json")).isEqualTo("application/json");
        assertThat(UiPortalController.contentType("a.svg")).isEqualTo("image/svg+xml");
        for (String other : new String[] {"a.html", "a.js", "a.png", "a.svgz", "a", ".yaml.bak", "yaml", "a.yaml.html"}) {
            assertThat(UiPortalController.contentType(other)).as(other).isNull();
        }
    }

    private void knownUser(String userId, String... idpGroups) {
        knownUsers.upsert(new be.myrmacta.domain.user.model.KnownUser(
                TENANT, userId, userId, null, java.util.Set.of("WORKFLOW_ADMIN"), java.util.Set.of(idpGroups), Instant.parse("2026-12-14T10:00:00Z")));
    }

    private void group(String code, String idpGroup) {
        userGroups.create(code, code, idpGroup);
    }

    @Test
    void aMemberOfAnAuthorizedGroupOpensTheShellAndTheFilesButAnOutsiderGetsTheUnknownInterface404() throws Exception {
        install("demo");
        group("PORTAL_RH", "idp-rh");
        group("PORTAL_IT", "idp-it");
        knownUser("u-rh-1", "idp-rh");
        knownUser("u-it-1", "idp-it");
        accessUseCase.setGroups("demo", java.util.Set.of("PORTAL_RH"));

        assertThat(mockMvc.perform(get("/app/demo/").with(member("u-rh-1"))).andReturn().getResponse().getStatus()).isEqualTo(200);
        assertThat(mockMvc.perform(get("/app/demo/_ui/app.yaml").with(member("u-rh-1"))).andReturn().getResponse().getStatus()).isEqualTo(200);

        // refusé = exactement ce que reçoit un identifiant inconnu (statut, corps, en-têtes)
        for (String path : new String[] {"/app/demo/", "/app/demo/screens/x", "/app/demo/_ui/app.yaml"}) {
            MockHttpServletResponse refused = mockMvc.perform(get(path).with(member("u-it-1"))).andReturn().getResponse();
            MockHttpServletResponse unknown = mockMvc.perform(get(path.replace("/app/demo", "/app/nope")).with(member("u-it-1"))).andReturn().getResponse();
            assertThat(refused.getStatus()).as(path).isEqualTo(404);
            assertThat(refused.getContentAsString()).as(path).isEmpty();
            assertThat(refused.getStatus()).isEqualTo(unknown.getStatus());
            assertThat(refused.getContentAsString()).isEqualTo(unknown.getContentAsString());
            assertThat(refused.getHeader("Cache-Control")).isEqualTo(unknown.getHeader("Cache-Control"));
            assertThat(refused.getHeader("Content-Security-Policy")).isEqualTo(unknown.getHeader("Content-Security-Policy"));
        }
    }

    @Test
    void anInterfaceWithoutGroupsIsClosedToMembersAndOpenToTheTenantAdministrator() throws Exception {
        install("demo");
        group("PORTAL_RH", "idp-rh");
        knownUser("u-rh-2", "idp-rh");
        assertThat(mockMvc.perform(get("/app/demo/").with(member("u-rh-2"))).andReturn().getResponse().getStatus()).isEqualTo(404);
        assertThat(mockMvc.perform(get("/app/demo/").with(user())).andReturn().getResponse().getStatus()).isEqualTo(200);
        assertThat(mockMvc.perform(get("/app/demo/_ui/app.yaml").with(user())).andReturn().getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void replacingTheFilesOfAnInterfaceKeepsItsAuthorizedGroups() throws Exception {
        install("demo");
        group("PORTAL_RH", "idp-rh");
        knownUser("u-rh-3", "idp-rh");
        accessUseCase.setGroups("demo", java.util.Set.of("PORTAL_RH"));
        installFiles("demo", Map.of("app.yaml", "id: demo\nv: 2\n"));
        assertThat(mockMvc.perform(get("/app/demo/_ui/app.yaml").with(member("u-rh-3"))).andReturn().getResponse().getContentAsString())
                .contains("v: 2");
    }

    @Test
    void aMemberWhoLeftTheGroupLosesTheAccess() throws Exception {
        install("demo");
        group("PORTAL_RH", "idp-rh");
        knownUser("u-rh-4", "idp-rh");
        accessUseCase.setGroups("demo", java.util.Set.of("PORTAL_RH"));
        knownUser("u-rh-4");   // le jeton ne porte plus le groupe
        assertThat(mockMvc.perform(get("/app/demo/").with(member("u-rh-4"))).andReturn().getResponse().getStatus()).isEqualTo(404);
    }

    @Test
    void headAndConditionalRequestsOfARefusedUserAreTheUnknownInterface404() throws Exception {
        install("demo");
        group("PORTAL_RH", "idp-rh");
        knownUser("u-it-5", "idp-it");
        accessUseCase.setGroups("demo", java.util.Set.of("PORTAL_RH"));
        String etag = mockMvc.perform(get("/app/demo/_ui/app.yaml").with(user())).andReturn().getResponse().getHeader("ETag");
        for (String path : new String[] {"/app/demo/", "/app/demo/_ui/app.yaml"}) {
            var refused = mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head(path).with(member("u-it-5")))
                    .andReturn().getResponse();
            assertThat(refused.getStatus()).as(path).isEqualTo(404);
        }
        var conditional = mockMvc.perform(get("/app/demo/_ui/app.yaml").header("If-None-Match", etag).with(member("u-it-5"))).andReturn().getResponse();
        assertThat(conditional.getStatus()).isEqualTo(404);
        assertThat(conditional.getHeader("ETag")).isNull();
    }
}
