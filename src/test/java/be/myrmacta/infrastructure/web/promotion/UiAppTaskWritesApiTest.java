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

/** Écritures de tâches d'une interface applicative (A3c.1) : chaîne HTTP réelle, tâches de l'utilisateur limitées aux types déclarés. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(OidcClientTestConfiguration.class)
class UiAppTaskWritesApiTest {

    private static final String TENANT = "tenant_dev";
    private static final ObjectMapper JSON = JsonMapper.builder().build();

    @Autowired private MockMvc mockMvc;
    @Autowired private KnownUserRepository knownUsers;
    @Autowired private UiAppRepository repository;
    @Autowired private UiAppAccessUseCase accessUseCase;
    @Autowired private UserGroupsUseCase userGroups;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private org.flowable.engine.TaskService taskService;
    @Autowired private org.flowable.engine.RuntimeService runtimeService;

    @AfterEach
    void clean() {
        jdbc.update("delete from ui_app_access");
        jdbc.update("delete from ui_app");
    }

    @Test
    void claimAndCompleteAreBoundedToTheDeclaredTypesAndTheGroupsOfTheApp() throws Exception {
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
        startWorkflow(declared, "traiterA" + suffix, alice);
        startWorkflow(other, "traiterB" + suffix, alice);
        String appGroup = "PORTAL_" + suffix;
        userGroups.create(appGroup, "Portail", "idp-" + suffix);
        userGroups.addMember(appGroup, alice);
        repository.replace(TENANT, "tasks", Map.of("app.yaml", "ui-format: 0.1.0\nid: tasks\ndossier-types: [" + declared + "]\n"),
                "sha-tasks-" + suffix, "u1", Instant.parse("2026-12-15T10:00:00Z"));
        accessUseCase.setGroups("tasks", Set.of(appGroup));

        String declaredTask = null;
        String otherTask = null;
        for (JsonNode task : JSON.readTree(get("/api/workflow-tasks/mine?size=100", user(alice)).getContentAsString()).get("content")) {
            String type = JSON.readTree(get("/api/dossiers/" + task.get("dossierId").asString(), user(alice)).getContentAsString())
                    .get("dossierTypeCode").asString();
            if (type.equals(declared)) {
                declaredTask = task.get("taskId").asString();
            } else if (type.equals(other)) {
                otherTask = task.get("taskId").asString();
            }
        }
        assertThat(declaredTask).isNotNull();
        assertThat(otherTask).isNotNull();

        // CSRF, groupes de l'interface, type non déclaré, tâche inconnue : refus sans rien écrire
        assertThat(postStatus("/app/tasks/api/tasks/" + declaredTask + "/claim", user(alice), false)).isEqualTo(403);
        assertThat(postStatus("/app/tasks/api/tasks/" + declaredTask + "/claim", user(bob), true)).isEqualTo(404);
        assertThat(postStatus("/app/tasks/api/tasks/" + otherTask + "/claim", user(alice), true)).isEqualTo(404);
        assertThat(postStatus("/app/tasks/api/tasks/" + otherTask + "/complete", user(alice), true)).isEqualTo(404);
        assertThat(postStatus("/app/tasks/api/tasks/inconnue/claim", user(alice), true)).isEqualTo(404);
        assertThat(get("/app/tasks/api/tasks", user(alice)).getContentAsString()).contains("\"claimed\":false");
        // §178 : « mes dossiers » retient aussi celui dont une tâche m'est assignée, quel qu'en soit le créateur
        jdbc.update("update dossier set created_by = 'un-autre' where dossier_type_code = ?", declared);
        String mine = "/app/tasks/api/aggregates?type=" + declared + "&aggregate=count&mine=true";
        assertThat(JSON.readTree(get(mine, user(alice)).getContentAsString()).get("total").asInt()).isZero();

        assertThat(postStatus("/app/tasks/api/tasks/" + declaredTask + "/claim", user(alice), true)).isEqualTo(204);
        assertThat(get("/app/tasks/api/tasks", user(alice)).getContentAsString()).contains("\"mine\":true");
        assertThat(JSON.readTree(get(mine, user(alice)).getContentAsString()).get("total").asInt()).isEqualTo(1);
        // une tâche suspendue n'est plus active : elle ne compte pas
        String process = taskService.createTaskQuery().taskId(declaredTask).singleResult().getProcessInstanceId();
        runtimeService.suspendProcessInstanceById(process);
        assertThat(JSON.readTree(get(mine, user(alice)).getContentAsString()).get("total").asInt()).isZero();
        runtimeService.activateProcessInstanceById(process);

        assertThat(mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/app/tasks/api/tasks/{id}/complete", declaredTask).with(user(alice)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"variables\":{" + manyVariables() + "}}"))
                .andReturn().getResponse().getStatus()).isEqualTo(400);
        assertThat(postStatus("/app/tasks/api/tasks/" + declaredTask + "/complete", user(alice), true)).isEqualTo(204);
        assertThat(JSON.readTree(get("/app/tasks/api/tasks", user(alice)).getContentAsString()).get("content").size()).isZero();
    }

    @Test
    void taskDetailGivesTheFormOfTheQuestionSchemaUnderTheSameRightsAsCompletion() throws Exception {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase();
        String group = "COMPTA_" + suffix;
        String declared = "FACTURE_" + suffix;
        String other = "AUTRE_" + suffix;
        String alice = "alice-" + suffix;
        String bob = "bob-" + suffix;
        String schema = "decision" + suffix;
        known(alice, Set.of());
        known(bob, Set.of());
        mockMvc.perform(post("/api/user-groups").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + group + "\",\"label\":\"Comptabilité\",\"idpGroup\":\"/services/" + suffix + "\"}"))
                .andExpect(status().isCreated());
        mockMvc.perform(put("/api/user-groups/{code}/members/{userId}", group, alice).with(admin()).with(csrf())).andExpect(status().isOk());
        mockMvc.perform(post("/api/task-question-schemas").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"schemaKey":"%s","label":"Décision","fieldDefinitions":[
                                 {"name":"decision","label":"Décision","type":"SELECT","required":true,"options":["APPROUVER","REFUSER"]}]}
                                """.formatted(schema)))
                .andExpect(status().isCreated());
        configure(declared, "traiterA" + suffix, group, List.of(alice, bob), " flowable:formKey=\"user-question:" + schema + "\"");
        configure(other, "traiterB" + suffix, group, List.of(alice));
        startWorkflow(declared, "traiterA" + suffix, alice);
        startWorkflow(other, "traiterB" + suffix, alice);
        String appGroup = "PORTAL_" + suffix;
        userGroups.create(appGroup, "Portail", "idp-" + suffix);
        userGroups.addMember(appGroup, alice);
        userGroups.addMember(appGroup, bob);
        repository.replace(TENANT, "tasks", Map.of("app.yaml", "ui-format: 0.1.0\nid: tasks\ndossier-types: [" + declared + "]\n"),
                "sha-detail-" + suffix, "u1", Instant.parse("2026-12-15T10:00:00Z"));
        accessUseCase.setGroups("tasks", Set.of(appGroup));
        String declaredTask = null;
        String otherTask = null;
        for (JsonNode task : JSON.readTree(get("/api/workflow-tasks/mine?size=100", user(alice)).getContentAsString()).get("content")) {
            String type = JSON.readTree(get("/api/dossiers/" + task.get("dossierId").asString(), user(alice)).getContentAsString())
                    .get("dossierTypeCode").asString();
            if (type.equals(declared)) {
                declaredTask = task.get("taskId").asString();
            } else if (type.equals(other)) {
                otherTask = task.get("taskId").asString();
            }
        }

        MockHttpServletResponse detail = get("/app/tasks/api/tasks/" + declaredTask, user(alice));
        assertThat(detail.getStatus()).isEqualTo(200);
        assertThat(detail.getHeader("Cache-Control")).contains("no-store");
        JsonNode body = JSON.readTree(detail.getContentAsString());
        assertThat(body.get("id").asString()).isEqualTo(declaredTask);
        assertThat(body.get("claimed").asBoolean()).isFalse();
        assertThat(body.get("mine").asBoolean()).isFalse();
        assertThat(body.get("form").size()).isEqualTo(1);
        assertThat(body.get("form").get(0).get("name").asString()).isEqualTo("decision");
        assertThat(body.get("form").get(0).get("options").size()).isEqualTo(2);

        assertThat(get("/app/tasks/api/tasks/" + otherTask, user(alice)).getStatus()).isEqualTo(404);
        assertThat(get("/app/tasks/api/tasks/inconnue", user(alice)).getStatus()).isEqualTo(404);
        assertThat(get("/app/tasks/api/tasks/" + declaredTask, user("eve-" + suffix)).getStatus()).isEqualTo(404);
        // une tâche prise par quelqu'un d'autre n'est plus lisible, comme elle n'est plus terminable
        assertThat(postStatus("/app/tasks/api/tasks/" + declaredTask + "/claim", user(alice), true)).isEqualTo(204);
        assertThat(JSON.readTree(get("/app/tasks/api/tasks/" + declaredTask, user(alice)).getContentAsString()).get("mine").asBoolean()).isTrue();
        assertThat(get("/app/tasks/api/tasks/" + declaredTask, user(bob)).getStatus()).isEqualTo(404);
    }

    private static String manyVariables() {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < 101; i++) {
            out.append(i == 0 ? "" : ",").append("\"v").append(i).append("\":1");
        }
        return out.toString();
    }

    private int postStatus(String path, RequestPostProcessor who, boolean withCsrf) throws Exception {
        var request = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(path).with(who);
        return mockMvc.perform(withCsrf ? request.with(csrf()) : request).andReturn().getResponse().getStatus();
    }

    private MockHttpServletResponse get(String path, RequestPostProcessor who) throws Exception {
        return mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(path).with(who)).andReturn().getResponse();
    }

    /** Registre §191 : un modèle fautif refuse la complétion (422, raison nommée) au lieu d'une erreur interne. */
    @Test
    void aDocumentStepThatCannotRenderRefusesTheCompletionAndKeepsTheTask() throws Exception {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase();
        String group = "DOC_" + suffix;
        String type = "COURRIER_" + suffix;
        String alice = "alice-" + suffix;
        String template = "lettre-" + suffix.toLowerCase();
        known(alice, Set.of("/services/" + suffix));
        mockMvc.perform(post("/api/user-groups").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + group + "\",\"label\":\"Courrier\",\"idpGroup\":\"/services/" + suffix + "\"}"))
                .andExpect(status().isCreated());
        mockMvc.perform(put("/api/user-groups/{code}/members/{userId}", group, alice).with(admin()).with(csrf())).andExpect(status().isOk());
        String created = mockMvc.perform(post("/api/document-templates").with(admin()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"templateKey\":\"" + template + "\",\"label\":\"Lettre\",\"htmlContent\":\"<p th:text=\\\"${absente}\\\">x</p>\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        mockMvc.perform(post("/api/document-templates/{id}/activate", JSON.readTree(created).get("id").asString())
                        .with(admin()).with(csrf()))
                .andExpect(status().isOk());
        configure(type, "courrier" + suffix, group, List.of(alice), "", template);
        startWorkflow(type, "courrier" + suffix, alice);
        userGroups.create("APP_" + suffix, "Portail", "idp-app-" + suffix);
        userGroups.addMember("APP_" + suffix, alice);
        repository.replace(TENANT, "courrier", Map.of("app.yaml", "ui-format: 0.1.0\nid: courrier\ndossier-types: [" + type + "]\n"),
                "sha-courrier-" + suffix, "u1", Instant.parse("2026-12-15T10:00:00Z"));
        accessUseCase.setGroups("courrier", Set.of("APP_" + suffix));
        String task = JSON.readTree(get("/api/workflow-tasks/mine?size=100", user(alice)).getContentAsString())
                .get("content").get(0).get("taskId").asString();

        assertThat(postStatus("/app/courrier/api/tasks/" + task + "/claim", user(alice), true)).isEqualTo(204);
        assertThat(postStatus("/app/courrier/api/tasks/" + task + "/complete", user(alice), true)).isEqualTo(422);
        String dossierId = JSON.readTree(get("/api/workflow-tasks/mine?size=100", user(alice)).getContentAsString())
                .get("content").get(0).get("dossierId").asString();
        var response = mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/api/workflow-tasks/{id}/complete", task).with(user(alice)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"dossierId\":\"" + dossierId + "\",\"variables\":{}}"))
                .andReturn().getResponse();

        assertThat(response.getStatus()).isEqualTo(422);
        assertThat(response.getContentAsString()).contains("Unknown template variable: absente");
        assertThat(taskService.createTaskQuery().taskId(task).count()).isEqualTo(1);
    }

    private void known(String userId, Set<String> idpGroups) {
        knownUsers.upsert(new KnownUser(TENANT, userId, userId, null, Set.of("DOSSIER_MANAGER"), idpGroups,
                Instant.parse("2026-10-31T08:00:00Z")));
    }

    private void configure(String type, String process, String group, List<String> editors) throws Exception {
        configure(type, process, group, editors, "");
    }

    private void configure(String type, String process, String group, List<String> editors, String taskAttributes) throws Exception {
        configure(type, process, group, editors, taskAttributes, null);
    }

    private void configure(String type, String process, String group, List<String> editors, String taskAttributes,
            String documentAfterTask) throws Exception {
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
                    <userTask id="traiter" name="Traiter la facture" flowable:candidateGroups="%s"%s/>
                    <endEvent id="fin"/>
                    %s
                    <sequenceFlow id="f1" sourceRef="debut" targetRef="traiter"/>
                    <sequenceFlow id="f2" sourceRef="traiter" targetRef="%s"/>
                  </process>
                </definitions>
                """.formatted(process, group, taskAttributes,
                        documentAfterTask == null ? "" : "<serviceTask id=\"document\" flowable:delegateExpression=\"${documentGenerationTask}\""
                                + " flowable:documentType=\"" + documentAfterTask + "\"/>"
                                + "<sequenceFlow id=\"f3\" sourceRef=\"document\" targetRef=\"fin\"/>",
                        documentAfterTask == null ? "fin" : "document");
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
