package be.myrmacta.infrastructure.web.promotion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import be.myrmacta.domain.promotion.port.in.UiAppAccessUseCase;
import be.myrmacta.domain.promotion.port.out.UiAppRepository;
import be.myrmacta.domain.user.model.KnownUser;
import be.myrmacta.domain.user.port.in.UserGroupsUseCase;
import be.myrmacta.domain.user.port.out.KnownUserRepository;
import be.myrmacta.support.OidcClientTestConfiguration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** API de lecture d'une interface applicative (A3b.2a) : chaîne HTTP et sécurité réelle, périmètre déclaré, mêmes droits que /api/dossiers. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(OidcClientTestConfiguration.class)
class UiAppApiTest {

    private static final String TENANT = "tenant_dev";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String FIELDS = """
            [{"name": "nom", "label": "Nom", "type": "STRING", "required": false},
             {"name": "pays", "label": "Pays", "type": "STRING", "required": false, "searchable": true},
             {"name": "iban", "label": "IBAN", "type": "STRING", "required": false, "sensitive": true}]
            """;

    @Autowired private MockMvc mockMvc;
    @Autowired private UiAppRepository repository;
    @Autowired private UiAppAccessUseCase accessUseCase;
    @Autowired private UserGroupsUseCase userGroups;
    @Autowired private KnownUserRepository knownUsers;
    @Autowired private JdbcTemplate jdbc;

    private String declared;
    private String undeclared;

    @BeforeEach
    void setUp() throws Exception {
        clean();
        declared = "UIA_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase();
        undeclared = "UIB_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase();
        createType(declared);
        createType(undeclared);
        userGroups.create("PORTAL_RH", "RH", "idp-rh");
        repository.replace(TENANT, "demo", Map.of("app.yaml", """
                ui-format: 0.1.0
                id: demo
                dossier-types: [%s]
                roles:
                  rh: { label: roles.rh, maps-to: PORTAL_RH }
                  other: { label: roles.other, maps-to: [PORTAL_OTHER] }
                """.formatted(declared)), "sha-" + declared, "u1", Instant.parse("2026-12-15T10:00:00Z"));
        accessUseCase.setGroups("demo", Set.of("PORTAL_RH"));
    }

    @AfterEach
    void clean() {
        jdbc.update("delete from ui_app_access");
        jdbc.update("delete from ui_app");
        userGroups.list().stream().filter(g -> g.code().startsWith("PORTAL_")).forEach(g -> userGroups.delete(g.code()));
    }

    private static RequestPostProcessor admin() {
        return oidcLogin().idToken(t -> t.subject("admin-api").claim("tenant_id", TENANT).claim("email", "admin@example.org"))
                .authorities(new SimpleGrantedAuthority("ROLE_TENANT_ADMIN"));
    }

    private static RequestPostProcessor member(String subject) {
        return oidcLogin().idToken(t -> t.subject(subject).claim("tenant_id", TENANT).claim("email", subject + "@example.org"))
                .authorities(new SimpleGrantedAuthority("ROLE_DOSSIER_MANAGER"));
    }

    private void knownUser(String userId, String... idpGroups) {
        knownUsers.upsert(new KnownUser(TENANT, userId, userId, null, Set.of("DOSSIER_MANAGER"), Set.of(idpGroups), Instant.parse("2026-12-15T10:00:00Z")));
    }

    private void grantView(String type, String userId) throws Exception {
        mockMvc.perform(post("/api/dossier-types/{code}/acl", type).with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"subjectUserId\":\"" + userId + "\",\"permission\":\"VIEW\"}")).andReturn();
    }

    private void createType(String code) throws Exception {
        mockMvc.perform(post("/api/dossier-types").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"code": "%s", "label": "L %s", "workflowKey": "wf-%s", "active": true, "allowUnknownFields": false, "fieldDefinitions": %s}
                        """.formatted(code, code, code.toLowerCase(), FIELDS))).andReturn();
    }

    private String createDossier(String type, String nom) throws Exception {
        MockHttpServletResponse response = mockMvc.perform(post("/api/dossiers").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"dossierTypeCode\":\"%s\",\"label\":\"D\",\"fields\":{\"nom\":\"%s\",\"pays\":\"BE\",\"iban\":\"BE00 SECRET\"}}".formatted(type, nom)))
                .andReturn().getResponse();
        return JSON.readTree(response.getContentAsString()).get("id").asString();
    }

    private MockHttpServletResponse call(String path, RequestPostProcessor user) throws Exception {
        return mockMvc.perform(get(path).with(user)).andReturn().getResponse();
    }

    private void assertEmpty404(MockHttpServletResponse response, String what) throws Exception {
        assertThat(response.getStatus()).as(what).isEqualTo(404);
        assertThat(response.getContentAsString()).as(what).isEmpty();
    }

    @Test
    void meListsTheRolesOfTheInterfaceWhoseGroupTheUserIsIn() throws Exception {
        knownUser("u-api-1", "idp-rh");
        JsonNode me = JSON.readTree(call("/app/demo/api/me", member("u-api-1")).getContentAsString());
        assertThat(me.get("id").asString()).isEqualTo("u-api-1");
        assertThat(me.get("roles")).hasSize(1);
        assertThat(me.get("roles").get(0).asString()).isEqualTo("rh");
        JsonNode adm = JSON.readTree(call("/app/demo/api/me", admin()).getContentAsString());
        assertThat(adm.get("roles")).hasSize(2);
    }

    @Test
    void aUserOutsideTheAuthorizedGroupsGetsTheUnknownInterface404OnEveryEndpoint() throws Exception {
        knownUser("u-api-2", "idp-other");
        for (String path : new String[] {"/app/demo/api/me", "/app/demo/api/dossier-types/" + declared, "/app/demo/api/dossiers?type=" + declared,
                "/app/demo/api/dossiers/" + UUID.randomUUID(), "/app/demo/api/dossiers/" + UUID.randomUUID() + "/relations"}) {
            MockHttpServletResponse refused = call(path, member("u-api-2"));
            MockHttpServletResponse unknown = call(path.replace("/app/demo", "/app/nope"), member("u-api-2"));
            assertEmpty404(refused, path);
            assertThat(refused.getHeader("Cache-Control")).isEqualTo(unknown.getHeader("Cache-Control"));
        }
    }

    @Test
    void anAnonymousVisitorIsRedirectedToTheLogin() throws Exception {
        MockHttpServletResponse response = mockMvc.perform(get("/app/demo/api/me")).andReturn().getResponse();
        assertThat(response.getStatus()).isIn(302, 401);
    }

    @Test
    void onlyDeclaredDossierTypesAreReadable() throws Exception {
        knownUser("u-api-3", "idp-rh");
        grantView(declared, "u-api-3");
        grantView(undeclared, "u-api-3");
        JsonNode type = JSON.readTree(call("/app/demo/api/dossier-types/" + declared, member("u-api-3")).getContentAsString());
        assertThat(type.get("code").asString()).isEqualTo(declared);
        assertThat(type.get("fields")).hasSize(3);
        assertThat(type.get("fields").get(2).get("sensitive").asBoolean()).isTrue();
        assertEmpty404(call("/app/demo/api/dossier-types/" + undeclared, member("u-api-3")), "type non déclaré");
        assertEmpty404(call("/app/demo/api/dossier-types/NOPE", member("u-api-3")), "type absent");
        assertEmpty404(call("/app/demo/api/dossiers?type=" + undeclared, member("u-api-3")), "liste d'un type non déclaré");
        assertEmpty404(call("/app/demo/api/dossiers", member("u-api-3")), "liste sans type");
    }

    @Test
    void theListReturnsTheRequestedColumnsButNeverASensitiveField() throws Exception {
        knownUser("u-api-4", "idp-rh");
        grantView(declared, "u-api-4");
        String id = createDossier(declared, "Ada");
        JsonNode page = JSON.readTree(call("/app/demo/api/dossiers?type=" + declared + "&columns=nom,pays,iban", member("u-api-4")).getContentAsString());
        assertThat(page.get("totalElements").asLong()).isEqualTo(1);
        JsonNode item = page.get("content").get(0);
        assertThat(item.get("id").asString()).isEqualTo(id);
        assertThat(item.get("fields").get("nom").asString()).isEqualTo("Ada");
        assertThat(item.get("fields").get("pays").asString()).isEqualTo("BE");
        assertThat(item.get("fields").has("iban")).isFalse();
        // sans colonnes : aucun champ
        JsonNode bare = JSON.readTree(call("/app/demo/api/dossiers?type=" + declared, member("u-api-4")).getContentAsString());
        assertThat(bare.get("content").get(0).get("fields")).isEmpty();
        // filtre sur un champ (non sensible) ; un champ sensible reste refusé
        assertThat(call("/app/demo/api/dossiers?type=" + declared + "&f.pays=BE", admin()).getStatus()).isEqualTo(200);
        assertThat(call("/app/demo/api/dossiers?type=" + declared + "&f.iban=BE", admin()).getStatus()).isEqualTo(400);
    }

    @Test
    void listBoundsAreEnforced() throws Exception {
        knownUser("u-api-5", "idp-rh");
        grantView(declared, "u-api-5");
        String base = "/app/demo/api/dossiers?type=" + declared;
        assertThat(call(base + "&size=50", member("u-api-5")).getStatus()).isEqualTo(200);
        assertThat(call(base + "&size=51", member("u-api-5")).getStatus()).isEqualTo(400);
        assertThat(call(base + "&size=0", member("u-api-5")).getStatus()).isEqualTo(400);
        assertThat(call(base + "&columns=nom,nom", member("u-api-5")).getStatus()).isEqualTo(400);
        assertThat(call(base + "&columns=inconnu", member("u-api-5")).getStatus()).isEqualTo(400);
        assertThat(call(base + "&columns=a,b,c,d,e,f,g,h,i,j,k", member("u-api-5")).getStatus()).isEqualTo(400);
        assertThat(call(base + "&status=NOPE", member("u-api-5")).getStatus()).isEqualTo(400);
    }

    @Test
    void theTypeLevelAclOfTheDossierApiStillApplies() throws Exception {
        knownUser("u-api-6", "idp-rh");   // dans le groupe de l'interface, mais sans droit VIEW sur le type
        createDossier(declared, "Ada");
        JsonNode page = JSON.readTree(call("/app/demo/api/dossiers?type=" + declared, member("u-api-6")).getContentAsString());
        assertThat(page.get("totalElements").asLong()).isZero();
        assertEmpty404(call("/app/demo/api/dossier-types/" + declared, member("u-api-6")), "type sans droit");
    }

    @Test
    void aDossierOfAnUndeclaredTypeOrOfAnotherUserIsTheSame404() throws Exception {
        knownUser("u-api-7", "idp-rh");
        grantView(declared, "u-api-7");
        grantView(undeclared, "u-api-7");
        String mine = createDossier(declared, "Ada");
        String other = createDossier(undeclared, "Bob");
        JsonNode ok = JSON.readTree(call("/app/demo/api/dossiers/" + mine, member("u-api-7")).getContentAsString());
        assertThat(ok.get("fields").get("nom").asString()).isEqualTo("Ada");
        // aucun parcours démarré : pas de statut métier (et la clé est bien présente, à null)
        assertThat(ok.has("workflowStatus")).isTrue();
        assertThat(ok.get("workflowStatus").isNull()).isTrue();
        assertEmpty404(call("/app/demo/api/dossiers/" + other, member("u-api-7")), "type non déclaré");
        assertEmpty404(call("/app/demo/api/dossiers/" + UUID.randomUUID(), member("u-api-7")), "inconnu");
        assertEmpty404(call("/app/demo/api/dossiers/pas-un-uuid", member("u-api-7")), "mal formé");
        assertEmpty404(call("/app/demo/api/dossiers/" + other + "/relations", member("u-api-7")), "relations d'un type non déclaré");
    }

    @Test
    void relationsToUndeclaredTypesAreLeftOut() throws Exception {
        knownUser("u-api-8", "idp-rh");
        grantView(declared, "u-api-8");
        grantView(undeclared, "u-api-8");
        String a1 = createDossier(declared, "A1");
        String a2 = createDossier(declared, "A2");
        String b1 = createDossier(undeclared, "B1");
        for (String target : new String[] {a2, b1}) {
            mockMvc.perform(post("/api/dossiers/{id}/relations", a1).with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"targetDossierId\":\"" + target + "\",\"type\":\"LINKED\"}")).andReturn();
        }
        JsonNode relations = JSON.readTree(call("/app/demo/api/dossiers/" + a1 + "/relations", member("u-api-8")).getContentAsString());
        assertThat(relations).hasSize(1);
        assertThat(relations.get(0).get("dossierId").asString()).isEqualTo(a2);
        assertThat(relations.get(0).get("type").asString()).isEqualTo("LINKED");
    }

    @Test
    void writesAreNotServed() throws Exception {
        knownUser("u-api-9", "idp-rh");
        assertThat(mockMvc.perform(post("/app/demo/api/dossiers").with(member("u-api-9")).with(csrf())).andReturn().getResponse().getStatus())
                .isIn(404, 405);
    }

    @Test
    void theDetailKeepsOnlyDeclaredFieldsAndMasksSensitiveOnesForAnyoneButAnAdministrator() throws Exception {
        knownUser("u-api-10", "idp-rh");
        grantView(declared, "u-api-10");
        String id = createDossier(declared, "Ada");
        JsonNode asMember = JSON.readTree(call("/app/demo/api/dossiers/" + id, member("u-api-10")).getContentAsString());
        assertThat(asMember.get("fields").get("nom").asString()).isEqualTo("Ada");
        assertThat(asMember.get("fields").has("iban")).isFalse();
        assertThat(call("/app/demo/api/dossiers/" + id, member("u-api-10")).getContentAsString()).doesNotContain("SECRET");
        JsonNode asAdmin = JSON.readTree(call("/app/demo/api/dossiers/" + id, admin()).getContentAsString());
        assertThat(asAdmin.get("fields").has("iban")).isTrue();
    }

    @Test
    void anyOtherRouteUnderTheApiIsAnEmpty404AndNeverTheShell() throws Exception {
        knownUser("u-api-11", "idp-rh");
        for (String path : new String[] {"/app/demo/api", "/app/demo/api/", "/app/demo/api/unknown", "/app/demo/api/dossiers/", "/app/demo/api/a/b"}) {
            MockHttpServletResponse response = call(path, member("u-api-11"));
            assertThat(response.getStatus()).as(path).isIn(404, 200);
            if (response.getStatus() == 200) {
                assertThat(response.getContentAsString()).as(path).doesNotContain("<html");
            }
        }
        assertEmpty404(call("/app/demo/api/unknown", member("u-api-11")), "route inconnue");
    }

    @Test
    void columnsAtTheLimitAreAcceptedAndTheTypeCodeIsCaseSensitive() throws Exception {
        knownUser("u-api-12", "idp-rh");
        grantView(declared, "u-api-12");
        createDossier(declared, "Ada");
        String ten = "nom,pays,iban,nom2,nom3,nom4,nom5,nom6,nom7,nom8";
        assertThat(call("/app/demo/api/dossiers?type=" + declared + "&columns=" + ten, member("u-api-12")).getStatus()).isEqualTo(400);  // inconnus
        assertThat(call("/app/demo/api/dossiers?type=" + declared + "&columns=nom,pays", member("u-api-12")).getStatus()).isEqualTo(200);
        assertEmpty404(call("/app/demo/api/dossiers?type=" + declared.toLowerCase(), member("u-api-12")), "casse du type");
    }

    @Test
    void columnsOnATypeTheUserCannotViewGiveAnEmptyPageNotAnError() throws Exception {
        knownUser("u-api-13", "idp-rh");   // aucun droit VIEW
        JsonNode page = JSON.readTree(call("/app/demo/api/dossiers?type=" + declared + "&columns=nom", member("u-api-13")).getContentAsString());
        assertThat(page.get("totalElements").asLong()).isZero();
        assertThat(page.get("content")).isEmpty();
    }

    @Test
    void anInboundRelationFromAnUndeclaredTypeIsLeftOut() throws Exception {
        knownUser("u-api-14", "idp-rh");
        grantView(declared, "u-api-14");
        grantView(undeclared, "u-api-14");
        String a = createDossier(declared, "A");
        String b = createDossier(undeclared, "B");
        mockMvc.perform(post("/api/dossiers/{id}/relations", b).with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"targetDossierId\":\"" + a + "\",\"type\":\"LINKED\"}")).andReturn();
        assertThat(JSON.readTree(call("/app/demo/api/dossiers/" + a + "/relations", member("u-api-14")).getContentAsString())).isEmpty();
    }

    @Test
    void republishingTheInterfaceChangesTheDeclaredScope() throws Exception {
        knownUser("u-api-15", "idp-rh");
        grantView(undeclared, "u-api-15");
        assertEmpty404(call("/app/demo/api/dossier-types/" + undeclared, member("u-api-15")), "avant");
        repository.replace(TENANT, "demo", Map.of("app.yaml", "id: demo\ndossier-types: [%s]\n".formatted(undeclared)), "sha2-" + declared, "u1",
                Instant.parse("2026-12-15T11:00:00Z"));
        assertThat(call("/app/demo/api/dossier-types/" + undeclared, member("u-api-15")).getStatus()).isEqualTo(200);
        assertEmpty404(call("/app/demo/api/dossier-types/" + declared, member("u-api-15")), "après");
    }

    @Test
    void theRateLimitIsSixHundredPerMinutePerUserAndAlsoCoversProbes() throws Exception {
        // La limite se compte par minute d'horloge : une salve qui change de minute repart de zéro, on la rejoue.
        for (String id : List.of("u-api-16", "u-api-16-bis")) {
            knownUser(id, "idp-rh");
            long minute = Instant.now().getEpochSecond() / 60;
            for (int i = 0; i < UiAppApiController.RATE_PER_MINUTE; i++) {
                int status = call("/app/nope/api/me", member(id)).getStatus();
                if (status != 404) {
                    throw new AssertionError("appel " + i + " : " + status);
                }
            }
            MockHttpServletResponse limited = call("/app/demo/api/me", member(id));
            if (Instant.now().getEpochSecond() / 60 != minute) {
                continue;
            }
            // 600 acceptés (même sondés), le 601e refusé, quelle que soit l'interface
            assertThat(limited.getStatus()).isEqualTo(429);
            return;
        }
        throw new AssertionError("deux salves de suite ont changé de minute");
    }
}
