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
import java.util.ArrayList;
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

/** Chiffres et filtres d'une interface applicative (§178) : chaîne HTTP réelle sur le PostgreSQL embarqué. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(OidcClientTestConfiguration.class)
class UiAppAggregatesApiTest {

    private static final String TENANT = "tenant_dev";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String FIELDS = """
            [{"name": "profil", "label": "Profil", "type": "SELECT", "options": ["DEV", "RH"], "required": false, "searchable": true},
             {"name": "montant", "label": "Montant", "type": "NUMBER", "required": false, "searchable": true},
             {"name": "entree", "label": "Entrée", "type": "DATE", "required": false, "searchable": true},
             {"name": "urgent", "label": "Urgent", "type": "BOOLEAN", "required": false},
             {"name": "nom", "label": "Nom", "type": "STRING", "required": false},
             {"name": "ville", "label": "Ville", "type": "STRING", "required": false, "searchable": true},
             {"name": "prime", "label": "Prime", "type": "NUMBER", "required": false, "sensitive": true},
             {"name": "sante", "label": "Santé", "type": "SELECT", "options": ["A", "B"], "required": false, "sensitive": true}]
            """;

    @Autowired private MockMvc mockMvc;
    @Autowired private UiAppRepository repository;
    @Autowired private UiAppAccessUseCase accessUseCase;
    @Autowired private UserGroupsUseCase userGroups;
    @Autowired private KnownUserRepository knownUsers;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private org.flowable.engine.TaskService taskService;

    private String declared;
    private String undeclared;

    @BeforeEach
    void setUp() throws Exception {
        clean();
        declared = "UIG_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase();
        undeclared = "UIH_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase();
        createType(declared);
        createType(undeclared);
        userGroups.create("PORTAL_RH", "RH", "idp-rh");
        repository.replace(TENANT, "demo", Map.of("app.yaml", """
                ui-format: 0.1.0
                id: demo
                dossier-types: [%s]
                roles:
                  rh: { label: roles.rh, maps-to: PORTAL_RH }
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
        return oidcLogin().idToken(t -> t.subject("admin-agg").claim("tenant_id", TENANT).claim("email", "admin@example.org"))
                .authorities(new SimpleGrantedAuthority("ROLE_TENANT_ADMIN"));
    }

    private static RequestPostProcessor member(String subject) {
        return oidcLogin().idToken(t -> t.subject(subject).claim("tenant_id", TENANT).claim("email", subject + "@example.org"))
                .authorities(new SimpleGrantedAuthority("ROLE_DOSSIER_MANAGER"));
    }

    private RequestPostProcessor viewer(String userId, String type) throws Exception {
        knownUsers.upsert(new KnownUser(TENANT, userId, userId, null, Set.of("DOSSIER_MANAGER"), Set.of("idp-rh"), Instant.parse("2026-12-15T10:00:00Z")));
        if (type != null) {
            mockMvc.perform(post("/api/dossier-types/{code}/acl", type).with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"subjectUserId\":\"" + userId + "\",\"permission\":\"VIEW\"}")).andReturn();
        }
        return member(userId);
    }

    private void createType(String code) throws Exception {
        mockMvc.perform(post("/api/dossier-types").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"code": "%s", "label": "L %s", "workflowKey": "wf-%s", "active": true, "allowUnknownFields": false, "fieldDefinitions": %s}
                        """.formatted(code, code, code.toLowerCase(), FIELDS))).andReturn();
    }

    private String createDossier(String type, String fields) throws Exception {
        MockHttpServletResponse response = mockMvc.perform(post("/api/dossiers").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"dossierTypeCode\":\"%s\",\"label\":\"D\",\"fields\":%s}".formatted(type, fields))).andReturn().getResponse();
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(201);
        return JSON.readTree(response.getContentAsString()).get("id").asString();
    }

    private List<String> seed() throws Exception {
        List<String> ids = new ArrayList<>();
        ids.add(createDossier(declared, "{\"profil\":\"RH\",\"montant\":10.5,\"entree\":\"2026-02-01\",\"urgent\":true,\"prime\":1,\"sante\":\"A\"}"));
        ids.add(createDossier(declared, "{\"profil\":\"DEV\",\"montant\":4,\"entree\":\"2026-01-15\",\"urgent\":false}"));
        ids.add(createDossier(declared, "{\"profil\":\"DEV\",\"entree\":\"2026-01-15\"}"));
        createDossier(undeclared, "{\"profil\":\"DEV\",\"montant\":1000}");
        return ids;
    }

    private MockHttpServletResponse call(String path, RequestPostProcessor user) throws Exception {
        return mockMvc.perform(get(path).with(user)).andReturn().getResponse();
    }

    private JsonNode body(String query, RequestPostProcessor user) throws Exception {
        MockHttpServletResponse response = call("/app/demo/api/aggregates?type=" + declared + query, user);
        assertThat(response.getStatus()).as(query).isEqualTo(200);
        return JSON.readTree(response.getContentAsString());
    }

    private static List<String> groups(JsonNode body) {
        List<String> result = new ArrayList<>();
        body.get("groups").forEach(g -> result.add(g.get("key").asString() + "=" + g.get("value").asDecimal().stripTrailingZeros().toPlainString()));
        return result;
    }

    private static String total(JsonNode body) {
        return body.get("total").asDecimal().stripTrailingZeros().toPlainString();
    }

    @Test
    void countsAndSumsTheDossiersOfTheDeclaredTypeOnly() throws Exception {
        seed();
        RequestPostProcessor user = viewer("u-agg-1", declared);
        JsonNode count = body("&aggregate=count", user);
        assertThat(total(count)).isEqualTo("3");
        assertThat(count.get("groups")).isEmpty();
        assertThat(total(body("&aggregate=sum&field=montant", user))).isEqualTo("14.5");
        assertThat(total(body("&aggregate=count&f.profil=DEV", user))).isEqualTo("2");
        assertThat(total(body("&aggregate=count&f.entree=2026-02-01", user))).isEqualTo("1");
        assertThat(total(body("&aggregate=sum&field=montant&f.profil=NOPE".replace("NOPE", "RH"), user))).isEqualTo("10.5");
    }

    @Test
    void groupsByASelectADateOrABoolean() throws Exception {
        seed();
        RequestPostProcessor user = viewer("u-agg-2", declared);
        assertThat(groups(body("&aggregate=count&groupBy=profil", user))).containsExactly("DEV=2", "RH=1");
        assertThat(groups(body("&aggregate=count&groupBy=entree", user))).containsExactly("2026-01-15=2", "2026-02-01=1");
        assertThat(groups(body("&aggregate=count&groupBy=urgent", user))).containsExactlyInAnyOrder("false=1", "true=1", "=1");
        JsonNode sums = body("&aggregate=sum&field=montant&groupBy=profil", user);
        assertThat(groups(sums)).containsExactly("DEV=4", "RH=10.5");
        assertThat(total(sums)).isEqualTo("14.5");
        // une valeur vide et une valeur absente forment un seul groupe
        jdbc.update("update dossier set fields = fields || '{\"profil\": \"\"}'::jsonb where dossier_type_code = ? and fields->>'montant' = '4'", declared);
        createDossier(declared, "{}");
        assertThat(groups(body("&aggregate=count&groupBy=profil", user))).containsExactlyInAnyOrder("DEV=1", "RH=1", "=2");
    }

    @Test
    void aFigureNeverSaysAnythingAboutWhatTheUserMayNotRead() throws Exception {
        seed();
        RequestPostProcessor outsider = viewer("u-agg-3", null);
        for (String query : new String[] {"&aggregate=count", "&aggregate=sum&field=montant", "&aggregate=count&groupBy=profil",
                "&aggregate=count&groupBy=sante", "&aggregate=count&f.profil=DEV"}) {
            JsonNode empty = body(query, outsider);
            assertThat(total(empty)).as(query).isEqualTo("0");
            assertThat(empty.get("groups")).as(query).isEmpty();
        }
        RequestPostProcessor user = viewer("u-agg-4", declared);
        for (RequestPostProcessor anyone : List.of(user, admin())) {
            for (String query : new String[] {"&aggregate=count&groupBy=sante", "&aggregate=sum&field=prime", "&aggregate=count&f.sante=A",
                    "&aggregate=count&groupBy=nom", "&aggregate=count&groupBy=montant", "&aggregate=sum&field=profil",
                    "&aggregate=count&groupBy=absent", "&aggregate=avg", "&aggregate=sum", "", "&aggregate=count&anyStatus=" + "A".repeat(65),
                    "&aggregate=count&anyStatus=A,"}) {
                assertThat(call("/app/demo/api/aggregates?type=" + declared + query, anyone).getStatus()).as(query).isEqualTo(400);
            }
        }
        assertThat(call("/app/demo/api/aggregates?type=" + undeclared + "&aggregate=count", admin()).getStatus()).isEqualTo(404);
        assertThat(call("/app/demo/api/aggregates?aggregate=count", admin()).getStatus()).isEqualTo(404);
        assertThat(call("/app/nope/api/aggregates?type=" + declared + "&aggregate=count", admin()).getStatus()).isEqualTo(404);
    }

    @Test
    void theListAndTheFiguresHonourTheStatusFilter() throws Exception {
        List<String> ids = seed();
        RequestPostProcessor user = viewer("u-agg-5", declared);
        jdbc.update("update dossier set status = 'EN_COURS' where id = ?", UUID.fromString(ids.get(0)));
        // le statut d'un ancien processus ne compte pas, seul celui du dernier
        link(ids.get(1), 1, "ANCIEN");
        link(ids.get(1), 2, "TRANSMISE");
        assertThat(total(body("&aggregate=count&anyStatus=EN_COURS", user))).isEqualTo("1");
        assertThat(total(body("&aggregate=count&anyStatus=TRANSMISE", user))).isEqualTo("1");
        assertThat(total(body("&aggregate=count&anyStatus=TRANSMISE,EN_COURS", user))).isEqualTo("2");
        assertThat(total(body("&aggregate=count&anyStatus=ANCIEN", user))).isEqualTo("0");
        JsonNode page = JSON.readTree(call("/app/demo/api/dossiers?type=" + declared + "&anyStatus=TRANSMISE", user).getContentAsString());
        assertThat(page.get("totalElements").asLong()).isEqualTo(1);
        assertThat(page.get("content").get(0).get("id").asString()).isEqualTo(ids.get(1));
    }

    @Test
    void mineKeepsTheDossiersTheUserCreated() throws Exception {
        List<String> ids = seed();
        RequestPostProcessor user = viewer("u-agg-6", declared);
        assertThat(total(body("&aggregate=count&mine=true", user))).isEqualTo("0");
        jdbc.update("update dossier set created_by = 'u-agg-6' where id = ?", UUID.fromString(ids.get(2)));
        assertThat(total(body("&aggregate=count&mine=true", user))).isEqualTo("1");
        assertThat(total(body("&aggregate=count&mine=false", user))).isEqualTo("3");
        JsonNode page = JSON.readTree(call("/app/demo/api/dossiers?type=" + declared + "&mine=true", user).getContentAsString());
        assertThat(page.get("totalElements").asLong()).isEqualTo(1);
    }

    @Test
    void mineIsRefusedRatherThanTruncatedBeyondFiveHundredAssignedTasks() throws Exception {
        RequestPostProcessor user = viewer("u-agg-7", declared);
        String query = "/app/demo/api/aggregates?type=" + declared + "&aggregate=count&mine=true";
        List<String> tasks = new ArrayList<>();
        try {
            for (int i = 0; i < 500; i++) {
                tasks.add(assignedTask("u-agg-7"));
            }
            assertThat(call(query, user).getStatus()).isEqualTo(200);
            tasks.add(assignedTask("u-agg-7"));
            assertThat(call(query, user).getStatus()).isEqualTo(400);
        } finally {
            tasks.forEach(id -> taskService.deleteTask(id, true));
        }
    }

    private String assignedTask(String assignee) {
        var task = taskService.newTask();
        task.setAssignee(assignee);
        taskService.saveTask(task);
        return task.getId();
    }

    private List<String> ids(String query, RequestPostProcessor user) throws Exception {
        MockHttpServletResponse response = call("/app/demo/api/dossiers?type=" + declared + query, user);
        assertThat(response.getStatus()).as(query).isEqualTo(200);
        List<String> result = new ArrayList<>();
        JSON.readTree(response.getContentAsString()).get("content").forEach(d -> result.add(d.get("id").asString()));
        return result;
    }

    @Test
    void theListIsSortedAsAskedAndDossiersWithoutAValueComeLast() throws Exception {
        List<String> ids = seed();
        String a = ids.get(0), b = ids.get(1), c = ids.get(2);
        RequestPostProcessor user = viewer("u-agg-8", declared);
        // nombres comparés comme des nombres (4 < 10,5), le dossier sans montant toujours à la fin
        assertThat(ids("&sort=fields.montant,asc", user)).containsExactly(b, a, c);
        assertThat(ids("&sort=fields.montant,desc", user)).containsExactly(a, b, c);
        assertThat(ids("&sort=fields.profil,desc", user)).first().isEqualTo(a);
        assertThat(ids("&sort=fields.entree,desc", user)).first().isEqualTo(a);
        jdbc.update("update dossier set reference = 'B' where id = ?", UUID.fromString(a));
        jdbc.update("update dossier set reference = 'C' where id = ?", UUID.fromString(b));
        jdbc.update("update dossier set reference = 'A' where id = ?", UUID.fromString(c));
        assertThat(ids("&sort=reference,asc", user)).containsExactly(c, a, b);
        assertThat(ids("&sort=createdAt,desc", user)).containsExactly(c, b, a);
        // la pagination suit le tri
        assertThat(ids("&sort=reference,asc&size=1&page=1", user)).containsExactly(a);
        // le statut trié est celui affiché : celui du dernier processus, à défaut celui du dossier (OUVERT)
        link(a, 1, "ZZZ");
        link(a, 2, "ACCEPTEE");
        link(b, 1, "TRANSMISE");
        assertThat(ids("&sort=status,asc", user)).containsExactly(a, c, b);
        assertThat(ids("&sort=status,desc", user)).containsExactly(b, c, a);
    }

    @Test
    void containsSearchesAnywhereInATextAndTakesTheWildcardsLiterally() throws Exception {
        String liege = createDossier(declared, "{\"ville\":\"Grand-Liège\"}");
        String percent = createDossier(declared, "{\"ville\":\"100%_sûr\"}");
        createDossier(declared, "{}");
        RequestPostProcessor user = viewer("u-agg-9", declared);
        assertThat(ids("&f.ville.contains=LIÈ", user)).containsExactly(liege);
        assertThat(ids("&f.ville.contains=%_", user)).containsExactly(percent);
        assertThat(ids("&f.ville.contains=_", user)).containsExactly(percent);
        assertThat(total(body("&aggregate=count&f.ville.contains=liège", user))).isEqualTo("1");
    }

    @Test
    void neitherSortNorContainsSaysAnythingAboutAFieldTheUserMayNotSearch() throws Exception {
        seed();
        RequestPostProcessor outsider = viewer("u-agg-10", null);
        for (String query : new String[] {"&sort=fields.prime,asc", "&sort=fields.absent,asc", "&f.ville.contains=x", "&sort=reference,asc"}) {
            assertThat(ids(query, outsider)).as(query).isEmpty();
        }
        RequestPostProcessor user = viewer("u-agg-11", declared);
        for (RequestPostProcessor anyone : List.of(user, admin())) {
            for (String query : new String[] {"&sort=fields.prime,asc", "&sort=fields.sante,desc", "&sort=fields.nom,asc", "&sort=fields.absent,asc",
                    "&sort=label,asc", "&sort=reference", "&sort=reference,up", "&sort=fields.,asc", "&f.nom.contains=x", "&f.sante.contains=A",
                    "&f.profil.contains=DE", "&f.montant.contains=1", "&f.ville.contains=" + "x".repeat(201)}) {
                assertThat(call("/app/demo/api/dossiers?type=" + declared + query, anyone).getStatus()).as(query).isEqualTo(400);
            }
        }
        JsonNode type = JSON.readTree(call("/app/demo/api/dossier-types/" + declared, user).getContentAsString());
        List<String> searchable = new ArrayList<>();
        type.get("fields").forEach(f -> {
            if (f.get("searchable").asBoolean()) {
                searchable.add(f.get("name").asString());
            }
        });
        assertThat(searchable).containsExactly("profil", "montant", "entree", "ville");
    }

    private void link(String dossierId, int sequence, String status) {
        jdbc.update("insert into dossier_workflow_link (id, dossier_id, tenant_id, process_definition_key, sequence, status, trigger_ref, "
                        + "started_at, ended_at) values (?, ?, ?, 'wf', ?, ?, 't', now(), now())",
                UUID.randomUUID(), UUID.fromString(dossierId), TENANT, sequence, status);
    }
}
