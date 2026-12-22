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

/** Tâches d'une interface applicative (A3b.2b) : chaîne HTTP réelle, tâches de l'utilisateur limitées aux types déclarés. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(OidcClientTestConfiguration.class)
class UiAppTasksApiTest {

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

    @Test
    void theTasksOfTheUserAreLimitedToTheDeclaredTypes() throws Exception {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase();
        String group = "COMPTA_" + suffix;
        String declared = "FACTURE_" + suffix;
        String other = "AUTRE_" + suffix;
        String alice = "alice-" + suffix;
        String bob = "bob-" + suffix;
        known(alice, Set.of());
        known(bob, Set.of());
        mockMvc.perform(post("/api/user-groups").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + group + "\",\"label\":\"Comptabilité\",\"idpGroup\":\"/services/" + suffix + "\"}"))
                .andExpect(status().isCreated());
        mockMvc.perform(put("/api/user-groups/{code}/members/{userId}", group, alice).with(admin()).with(csrf())).andExpect(status().isOk());
        configure(declared, "traiterA" + suffix, group, List.of(alice));
        configure(other, "traiterB" + suffix, group, List.of(alice));
        String declaredDossier = startWorkflow(declared, "traiterA" + suffix, alice);
        String otherDossier = startWorkflow(other, "traiterB" + suffix, alice);
        String appGroup = "PORTAL_" + suffix;
        userGroups.create(appGroup, "Portail", "idp-" + suffix);
        userGroups.addMember(appGroup, alice);
        repository.replace(TENANT, "tasks", Map.of("app.yaml", "ui-format: 0.1.0\nid: tasks\ndossier-types: [" + declared + "]\n"),
                "sha-tasks-" + suffix, "u1", Instant.parse("2026-12-15T10:00:00Z"));
        accessUseCase.setGroups("tasks", Set.of(appGroup));

        // la tâche du type non déclaré existe bien pour alice dans l'API ordinaire : son absence ici vient du périmètre
        List<String> all = new ArrayList<>();
        for (JsonNode task : JSON.readTree(get("/api/workflow-tasks/mine?size=100", user(alice)).getContentAsString()).get("content")) {
            all.add(task.get("dossierId").asString());
        }
        assertThat(all).contains(declaredDossier, otherDossier);

        JsonNode page = JSON.readTree(get("/app/tasks/api/tasks", user(alice)).getContentAsString());
        List<String> dossiers = new ArrayList<>();
        for (JsonNode task : page.get("content")) {
            dossiers.add(task.get("dossierId").asString());
            assertThat(task.get("dossierType").asString()).isEqualTo(declared);
            assertThat(task.get("claimed").asBoolean()).isFalse();
            assertThat(task.get("mine").asBoolean()).isFalse();
            assertThat(task.propertyNames()).containsExactlyInAnyOrder("id", "name", "dossierId", "dossierReference", "dossierType",
                    "claimed", "mine", "createdAt", "slaRemainingHours", "formKey", "key", "workflowStatus", "dossierFields");
            assertThat(task.get("key").asString()).isNotBlank();
            assertThat(task.get("workflowStatus").asString()).isNotBlank();
            assertThat(task.get("dossierFields").isObject()).isTrue();
        }
        assertThat(dossiers).containsExactly(declaredDossier).doesNotContain(otherDossier);
        assertThat(page.propertyNames()).containsExactlyInAnyOrder("content", "page", "size", "hasMore");
        assertThat(page.get("hasMore").asBoolean()).isFalse();

        // une fois prise, la tâche est « à moi »
        String taskId = page.get("content").get(0).get("id").asString();
        String linkId = null;
        for (JsonNode task : JSON.readTree(get("/api/workflow-tasks/mine?size=100", user(alice)).getContentAsString()).get("content")) {
            if (taskId.equals(task.get("taskId").asString())) {
                linkId = task.get("linkId").asString();
            }
        }
        mockMvc.perform(post("/api/workflow-links/{linkId}/tasks/{taskId}/claim", linkId, taskId).with(user(alice)).with(csrf()))
                .andExpect(status().isNoContent());
        JsonNode claimed = JSON.readTree(get("/app/tasks/api/tasks", user(alice)).getContentAsString()).get("content").get(0);
        assertThat(claimed.get("claimed").asBoolean()).isTrue();
        assertThat(claimed.get("mine").asBoolean()).isTrue();

        assertThat(get("/app/tasks/api/tasks", user(bob)).getStatus()).isEqualTo(404);
        assertThat(get("/app/tasks/api/tasks?size=26", user(alice)).getStatus()).isEqualTo(400);
        assertThat(get("/app/tasks/api/tasks?size=0", user(alice)).getStatus()).isEqualTo(400);
        assertThat(get("/app/tasks/api/tasks?page=-1", user(alice)).getStatus()).isEqualTo(400);
        assertThat(get("/app/tasks/api/tasks?size=1", user(alice)).getStatus()).isEqualTo(200);
        assertThat(get("/app/tasks/api/tasks?size=25", user(alice)).getStatus()).isEqualTo(200);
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
