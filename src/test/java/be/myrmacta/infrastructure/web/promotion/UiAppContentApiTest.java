package be.myrmacta.infrastructure.web.promotion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import be.myrmacta.domain.user.model.KnownUser;
import be.myrmacta.domain.user.port.out.KnownUserRepository;
import be.myrmacta.support.OidcClientTestConfiguration;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import be.myrmacta.domain.user.port.in.UserGroupsUseCase;
import be.myrmacta.domain.promotion.port.out.UiAppRepository;
import be.myrmacta.domain.promotion.port.in.UiAppAccessUseCase;
import org.junit.jupiter.api.AfterEach;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;

/** Pièces et historique d'un dossier par une interface applicative (§174) : chaîne HTTP réelle, droits de {@code /api}. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(OidcClientTestConfiguration.class)
class UiAppContentApiTest {

    private static final String TENANT = "tenant_dev";
    private static final ObjectMapper JSON = JsonMapper.builder().build();

    @Autowired private MockMvc mockMvc;
    @Autowired private KnownUserRepository knownUsers;
    @Autowired private UiAppRepository repository;
    @Autowired private UiAppAccessUseCase accessUseCase;
    @Autowired private UserGroupsUseCase userGroups;
    @Autowired private JdbcTemplate jdbc;

    @AfterEach
    void clean() {
        jdbc.update("delete from ui_app_access");
        jdbc.update("delete from ui_app");
    }

    private static final byte[] PDF = "%PDF-1.4\n%test\n".getBytes(StandardCharsets.UTF_8);

    @Test
    void documentsAndHistoryFollowTheDossierRightsAndTheScopeOfTheApp() throws Exception {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase();
        String group = "COMPTA_" + suffix;
        String declared = "FACTURE_" + suffix;
        String other = "AUTRE_" + suffix;
        String alice = "alice-" + suffix;
        String viewer = "viewer-" + suffix;
        String bob = "bob-" + suffix;
        knownUsers.upsert(new KnownUser(TENANT, alice, "Alice Martin", null, Set.of("DOSSIER_MANAGER"), Set.of(),
                Instant.parse("2026-10-31T08:00:00Z")));
        known(viewer, Set.of());
        known(bob, Set.of());
        mockMvc.perform(post("/api/user-groups").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + group + "\",\"label\":\"Comptabilité\",\"idpGroup\":\"/services/" + suffix + "\"}"))
                .andExpect(status().isCreated());
        mockMvc.perform(put("/api/user-groups/{code}/members/{userId}", group, alice).with(admin()).with(csrf())).andExpect(status().isOk());
        configure(declared, "traiterA" + suffix, group, List.of(alice));
        configure(other, "traiterB" + suffix, group, List.of(alice));
        mockMvc.perform(post("/api/dossier-types/{code}/acl", declared).with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"subjectUserId\":\"" + viewer + "\",\"permission\":\"VIEW\"}"))
                .andExpect(status().isNoContent());
        String dossier = startWorkflow(declared, "traiterA" + suffix, alice);
        String second = startWorkflow(declared, "traiterA" + suffix, alice);
        String outside = startWorkflow(other, "traiterB" + suffix, alice);
        String appGroup = "PORTAL_" + suffix;
        userGroups.create(appGroup, "Portail", "idp-" + suffix);
        userGroups.addMember(appGroup, alice);
        userGroups.addMember(appGroup, viewer);
        repository.replace(TENANT, "docs", Map.of("app.yaml", "ui-format: 0.1.0\nid: docs\ndossier-types: [" + declared + "]\n"),
                "sha-docs-" + suffix, "u1", Instant.parse("2026-12-15T10:00:00Z"));
        accessUseCase.setGroups("docs", Set.of(appGroup));
        String base = "/app/docs/api/dossiers/" + dossier + "/documents";

        // dépôt : CSRF, droit d'édition, périmètre de l'interface, contrôles du fichier
        assertThat(deposit(base, user(alice), false, "Reçu", "application/pdf", PDF).getStatus()).isEqualTo(403);
        assertThat(deposit(base, user(bob), true, "Reçu", "application/pdf", PDF).getStatus()).isEqualTo(404);
        assertThat(deposit(base, user(viewer), true, "Reçu", "application/pdf", PDF).getStatus()).isEqualTo(404);
        assertThat(deposit("/app/docs/api/dossiers/" + outside + "/documents", user(alice), true, "Reçu", "application/pdf", PDF)
                .getStatus()).isEqualTo(404);
        assertThat(deposit(base, user(alice), true, "Reçu", "application/pdf", "texte".getBytes(StandardCharsets.UTF_8)).getStatus())
                .isEqualTo(400);
        assertThat(deposit(base, user(alice), true, "Page", "text/html", "<p>x</p>".getBytes(StandardCharsets.UTF_8)).getStatus())
                .isEqualTo(400);
        assertThat(deposit(base, user(alice), true, "x".repeat(201), "application/pdf", PDF).getStatus()).isEqualTo(400);
        assertThat(JSON.readTree(get(base, user(alice)).getContentAsString()).get("entries").size()).isZero();

        var created = deposit(base, user(alice), true, "Reçu", "application/pdf", PDF);
        assertThat(created.getStatus()).isEqualTo(201);
        String document = JSON.readTree(created.getContentAsString()).get("document").get("id").asString();
        assertThat(created.getContentAsString()).doesNotContain("storageRef", TENANT + "/");

        // liste et lecture : droit de lecture ; le dépôt n'est proposé qu'à qui peut modifier
        JsonNode mine = JSON.readTree(get(base, user(alice)).getContentAsString());
        assertThat(mine.get("canEdit").asBoolean()).isTrue();
        assertThat(mine.get("entries").get(0).get("kind").asString()).isEqualTo("attachment");
        assertThat(mine.get("entries").get(0).get("filename").asString()).isEqualTo("recu.pdf");
        assertThat(JSON.readTree(get(base, user(viewer)).getContentAsString()).get("canEdit").asBoolean()).isFalse();
        var file = get(base + "/" + document + "/content", user(viewer));
        assertThat(file.getStatus()).isEqualTo(200);
        assertThat(file.getContentAsByteArray()).isEqualTo(PDF);
        assertThat(file.getHeader("Content-Disposition")).startsWith("attachment");
        assertThat(file.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(get(base + "/" + document + "/content", user(bob)).getStatus()).isEqualTo(404);
        assertThat(get(base + "/" + UUID.randomUUID() + "/content", user(alice)).getStatus()).isEqualTo(404);
        // une pièce ne se lit pas par le chemin d'un autre dossier
        assertThat(get("/app/docs/api/dossiers/" + second + "/documents/" + document + "/content", user(alice)).getStatus()).isEqualTo(404);
        assertThat(get("/app/docs/api/dossiers/" + outside + "/documents", user(alice)).getStatus()).isEqualTo(404);
        assertThat(get("/app/docs/api/dossiers/" + outside + "/history", user(alice)).getStatus()).isEqualTo(404);
        assertThat(get("/app/docs/api/dossiers/" + dossier + "/history", user(bob)).getStatus()).isEqualTo(404);

        // historique : un lecteur qui n'a pas participé voit les pièces, pas les étapes du processus
        String history = "/app/docs/api/dossiers/" + dossier + "/history";
        JsonNode seenByViewer = JSON.readTree(get(history, user(viewer)).getContentAsString()).get("events");
        assertThat(seenByViewer.size()).isEqualTo(1);
        assertThat(seenByViewer.get(0).get("kind").asString()).isEqualTo("document");
        assertThat(seenByViewer.get(0).get("actor").asString()).isEqualTo("Alice Martin");
        // nom affiché égal à l'identifiant : rien n'est rendu
        assertThat(deposit(base, admin(), true, "Accord", "application/pdf", PDF).getStatus()).isEqualTo(201);
        known("admin-ui-taches", Set.of());
        assertThat(get(history, user(viewer)).getContentAsString()).doesNotContain("admin-ui-taches", alice);

        String task = JSON.readTree(get("/app/docs/api/tasks", user(alice)).getContentAsString()).get("content").valueStream()
                .filter(t -> t.get("dossierId").asString().equals(dossier)).findFirst().orElseThrow().get("id").asString();
        assertThat(postStatus("/app/docs/api/tasks/" + task + "/claim", user(alice), true)).isEqualTo(204);
        assertThat(postStatus("/app/docs/api/tasks/" + task + "/complete", user(alice), true)).isEqualTo(204);
        var seenByParticipant = get(history, user(alice)).getContentAsString();
        assertThat(seenByParticipant).contains("\"kind\":\"decision\"", "Traiter la facture", "\"kind\":\"document\"");
    }

    private MockHttpServletResponse deposit(String path, RequestPostProcessor who, boolean withCsrf, String label, String contentType,
            byte[] content) throws Exception {
        var request = multipart(path).file(new MockMultipartFile("file", "recu.pdf", contentType, content)).param("label", label).with(who);
        return mockMvc.perform(withCsrf ? request.with(csrf()) : request).andReturn().getResponse();
    }

    private int postStatus(String path, RequestPostProcessor who, boolean withCsrf) throws Exception {
        var request = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(path).with(who);
        return mockMvc.perform(withCsrf ? request.with(csrf()) : request).andReturn().getResponse().getStatus();
    }

    private MockHttpServletResponse get(String path, RequestPostProcessor who) throws Exception {
        return mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(path).with(who)).andReturn().getResponse();
    }

    private void known(String userId, Set<String> idpGroups) {
        knownUsers.upsert(new KnownUser(TENANT, userId, userId, null, Set.of("DOSSIER_MANAGER"), idpGroups,
                Instant.parse("2026-10-31T08:00:00Z")));
    }

    private void configure(String type, String process, String group, List<String> editors) throws Exception {
        RequestPostProcessor admin = admin();
        mockMvc.perform(post("/api/dossier-types").with(admin).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"code":"%s","label":"Facture","workflowKey":"%s","active":true,"allowUnknownFields":false,
                                 "fieldDefinitions":[{"name":"objet","label":"Objet","type":"STRING","required":true}]}
                                """.formatted(type, process)))
                .andExpect(status().isCreated());
        for (String editor : editors) {
            mockMvc.perform(post("/api/dossier-types/{code}/acl", type).with(admin).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"subjectUserId\":\"" + editor + "\",\"permission\":\"EDIT\"}"))
                    .andExpect(status().isNoContent());
        }
        mockMvc.perform(post("/api/workflow-type-configs").with(admin).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"workflowKey":"%s","label":"Traiter une facture","onStartDossierStatus":"EN_COURS",
                                 "allowedDossierStatuses":["OUVERT","EN_COURS"],
                                 "statusDefinitions":[{"code":"OUVERTE","label":"Ouverte","initial":true,"outcome":"NONE"}]}
                                """.formatted(process)))
                .andExpect(status().isCreated());
        String bpmn = """
                <?xml version="1.0" encoding="UTF-8"?>
                <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:flowable="http://flowable.org/bpmn"
                             targetNamespace="http://myrmacta/test">
                  <process id="%s" name="Traiter une facture" isExecutable="true">
                    <startEvent id="debut"/>
                    <userTask id="traiter" name="Traiter la facture" flowable:candidateGroups="%s"/>
                    <endEvent id="fin"/>
                    <sequenceFlow id="f1" sourceRef="debut" targetRef="traiter"/>
                    <sequenceFlow id="f2" sourceRef="traiter" targetRef="fin"/>
                  </process>
                </definitions>
                """.formatted(process, group);
        mockMvc.perform(multipart("/api/workflow-bpmn-deployments").file(new MockMultipartFile("file", process + ".bpmn20.xml",
                                "application/xml", bpmn.getBytes(StandardCharsets.UTF_8)))
                        .with(admin).with(csrf()))
                .andExpect(status().isCreated());
    }

    private String startWorkflow(String type, String process, String starter) throws Exception {
        String dossierId = JSON.readTree(mockMvc.perform(post("/api/dossiers").with(user(starter)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"dossierTypeCode\":\"" + type + "\",\"label\":\"Facture 117\",\"fields\":{\"objet\":\"Facture 117\"}}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).get("id").asString();
        mockMvc.perform(patch("/api/dossiers/{id}/status", dossierId).with(user(starter)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"OUVERT\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/dossiers/{id}/workflows", dossierId).with(user(starter)).with(csrf())
                        .header("Idempotency-Key", "uitask-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"processDefinitionKey\":\"" + process + "\"}"))
                .andExpect(status().isCreated());
        return dossierId;
    }

    private static RequestPostProcessor admin() {
        return oidcLogin().idToken(token -> token.subject("admin-ui-taches").claim("tenant_id", TENANT))
                .authorities(new SimpleGrantedAuthority("ROLE_TENANT_ADMIN"));
    }

    private static RequestPostProcessor user(String subject) {
        return oidcLogin().idToken(token -> token.subject(subject).claim("tenant_id", TENANT))
                .authorities(new SimpleGrantedAuthority("ROLE_DOSSIER_MANAGER"));
    }
}
