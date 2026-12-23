package be.myrmacta.infrastructure.web.workflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import be.myrmacta.domain.user.model.KnownUser;
import be.myrmacta.domain.user.port.out.KnownUserRepository;
import be.myrmacta.support.OidcClientTestConfiguration;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Registre §180 — droits d'un groupe sur un type de dossier, par la vraie chaîne HTTP et sécurité : un membre sans droit
 * personnel prend la tâche ; retiré du groupe, ou le groupe supprimé, il perd l'accès.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(OidcClientTestConfiguration.class)
class DossierTypeGroupAccessApiTest {

    private static final String TENANT = "tenant_dev";
    private static final ObjectMapper JSON = JsonMapper.builder().build();

    @Autowired private MockMvc mockMvc;
    @Autowired private KnownUserRepository knownUsers;

    @Test
    void aMemberWithoutPersonalRightTakesTheTask_andLosesAccessWhenRemoved() throws Exception {
        var s = new Scenario();
        s.grant("EDIT").andExpect(status().isNoContent());
        String dossierId = startWorkflow(s.type, s.process, s.starter);

        assertThat(codes(s.alice)).contains(s.type);
        assertThat(codes(s.carol)).doesNotContain(s.type);
        mockMvc.perform(get("/api/dossiers/{id}", dossierId).with(user(s.alice))).andExpect(status().isOk())
                .andExpect(jsonPath("$.canEdit").value(true));
        mockMvc.perform(get("/api/dossiers/{id}", dossierId).with(user(s.bob))).andExpect(status().isOk());
        mockMvc.perform(get("/api/dossiers/{id}", dossierId).with(user(s.carol))).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/dossiers").param("size", "100").with(user(s.alice))).andExpect(status().isOk())
                .andExpect(jsonPath("$.content[?(@.id == '" + dossierId + "')]").exists());

        JsonNode task = taskOn(s.alice, dossierId);
        mockMvc.perform(post("/api/workflow-links/{linkId}/tasks/{taskId}/claim",
                        task.get("linkId").asString(), task.get("taskId").asString()).with(user(s.alice)).with(csrf()))
                .andExpect(status().isNoContent());

        mockMvc.perform(delete("/api/user-groups/{code}/members/{userId}", s.group, s.alice).with(admin()).with(csrf()))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/dossiers/{id}", dossierId).with(user(s.alice))).andExpect(status().isForbidden());
        assertThat(codes(s.alice)).doesNotContain(s.type);
        mockMvc.perform(get("/api/dossiers").param("size", "100").with(user(s.alice))).andExpect(status().isOk())
                .andExpect(jsonPath("$.content[?(@.id == '" + dossierId + "')]").doesNotExist());
    }

    @Test
    void viewThroughAGroupDoesNotAllowEditing_andRevokingRemovesIt() throws Exception {
        var s = new Scenario();
        s.grant("VIEW").andExpect(status().isNoContent());

        mockMvc.perform(post("/api/dossiers").with(user(s.alice)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"dossierTypeCode\":\"" + s.type + "\",\"label\":\"x\",\"fields\":{\"objet\":\"x\"}}"))
                .andExpect(status().isForbidden());
        assertThat(codes(s.alice)).contains(s.type);

        mockMvc.perform(get("/api/dossier-types/{code}/group-acl", s.type).with(admin())).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].groupCode").value(s.group))
                .andExpect(jsonPath("$[0].permission").value("VIEW"));
        mockMvc.perform(delete("/api/dossier-types/{code}/group-acl/{group}", s.type, s.group).with(admin()).with(csrf()))
                .andExpect(status().isNoContent());
        assertThat(codes(s.alice)).doesNotContain(s.type);
    }

    @Test
    void grantingAgainReplacesThePermission_andDeletingTheGroupRemovesIt() throws Exception {
        var s = new Scenario();
        s.grant("VIEW").andExpect(status().isNoContent());
        s.grant("EDIT").andExpect(status().isNoContent());
        mockMvc.perform(get("/api/dossier-types/{code}/group-acl", s.type).with(admin())).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].permission").value("EDIT"));

        mockMvc.perform(delete("/api/user-groups/{code}", s.group).with(admin()).with(csrf()))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/dossier-types/{code}/group-acl", s.type).with(admin())).andExpect(status().isOk())
                .andExpect(jsonPath("$").isEmpty());
        assertThat(codes(s.alice)).doesNotContain(s.type);
    }

    @Test
    void onlyATenantAdminManagesGroupAccess_andUnknownGroupsAreRefused() throws Exception {
        var s = new Scenario();

        mockMvc.perform(get("/api/dossier-types/{code}/group-acl", s.type).with(user(s.alice)))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/dossier-types/{code}/group-acl", s.type).with(user(s.alice)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"groupCode\":\"" + s.group + "\",\"permission\":\"EDIT\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(delete("/api/dossier-types/{code}/group-acl/{group}", s.type, s.group).with(user(s.alice)).with(csrf()))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/dossier-types/{code}/group-acl", s.type).with(admin()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"groupCode\":\"ABSENT_GROUP\",\"permission\":\"EDIT\"}"))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/dossier-types/{code}/group-acl", s.type).with(admin()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"groupCode\":\"" + s.group + "\"}"))
                .andExpect(status().isBadRequest());
    }

    /** §182 — chaque droit donné ou retiré est journalisé par la vraie chaîne, y compris la cascade d'une suppression. */
    @Test
    void everyGrantAndRemovalIsJournalledWithItsActor() throws Exception {
        var s = new Scenario();
        String person = "person-" + UUID.randomUUID();
        var appender = new ListAppender<ILoggingEvent>();
        var logger = (Logger) LoggerFactory.getLogger("SECURITY_AUDIT");
        appender.start();
        logger.addAppender(appender);
        try {
            personal(s.type, person, "VIEW");
            personal(s.type, person, "EDIT");
            personal(s.type, person, "EDIT");
            mockMvc.perform(delete("/api/dossier-types/{code}/acl/{user}", s.type, person).with(admin()).with(csrf()))
                    .andExpect(status().isNoContent());
            mockMvc.perform(delete("/api/dossier-types/{code}/acl/{user}", s.type, person).with(admin()).with(csrf()))
                    .andExpect(status().isNoContent());
            s.grant("VIEW").andExpect(status().isNoContent());
            s.grant("EDIT").andExpect(status().isNoContent());
            mockMvc.perform(delete("/api/dossier-types/{code}/group-acl/{group}", s.type, s.group).with(admin()).with(csrf()))
                    .andExpect(status().isNoContent());
            s.grant("VIEW").andExpect(status().isNoContent());
            mockMvc.perform(delete("/api/user-groups/{code}", s.group).with(admin()).with(csrf()))
                    .andExpect(status().isNoContent());
        } finally {
            logger.detachAppender(appender);
        }

        var lines = appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
        assertThat(lines).allMatch(line -> !line.contains("actor=system"));
        assertThat(lines.stream().filter(line -> line.startsWith("event=access_right_changed"))
                .map(line -> line.substring(line.indexOf("subjectKind="))))
                .containsExactly(
                        "subjectKind=user subject=" + person + " from=none to=VIEW",
                        "subjectKind=user subject=" + person + " from=VIEW to=EDIT",
                        "subjectKind=user subject=" + person + " from=EDIT to=none",
                        "subjectKind=group subject=" + s.group + " from=none to=VIEW",
                        "subjectKind=group subject=" + s.group + " from=VIEW to=EDIT",
                        "subjectKind=group subject=" + s.group + " from=EDIT to=none",
                        "subjectKind=group subject=" + s.group + " from=none to=VIEW",
                        "subjectKind=group subject=" + s.group + " from=VIEW to=none");
        assertThat(lines).anyMatch(line -> line.endsWith("group=" + s.group + " change=member_removed subject=" + s.alice))
                .anyMatch(line -> line.startsWith("event=user_group_deleted") && line.endsWith("group=" + s.group));
    }

    private void personal(String type, String person, String permission) throws Exception {
        mockMvc.perform(post("/api/dossier-types/{code}/acl", type).with(admin()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"subjectUserId\":\"" + person + "\",\"permission\":\"" + permission + "\"}"))
                .andExpect(status().isNoContent());
    }

    /** Un type sans droit personnel ; alice listée, bob venu de l'IdP, carol hors groupe. */
    private final class Scenario {
        private final String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase();
        private final String group = "ACL_" + suffix;
        private final String type = "DOSSIER_" + suffix;
        private final String process = "traiterDossier" + suffix;
        private final String alice = "alice-" + suffix;
        private final String bob = "bob-" + suffix;
        private final String carol = "carol-" + suffix;
        private final String starter = "starter-" + suffix;

        private Scenario() throws Exception {
            known(alice, Set.of());
            known(bob, Set.of("/services/acl-" + suffix));
            known(carol, Set.of("/services/rh"));
            configure(type, process, group, List.of(starter));
            mockMvc.perform(post("/api/user-groups").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"code\":\"" + group + "\",\"label\":\"G\",\"idpGroup\":\"/services/acl-" + suffix + "\"}"))
                    .andExpect(status().isCreated());
            mockMvc.perform(put("/api/user-groups/{code}/members/{userId}", group, alice).with(admin()).with(csrf()))
                    .andExpect(status().isOk());
        }

        private ResultActions grant(String permission) throws Exception {
            return mockMvc.perform(post("/api/dossier-types/{code}/group-acl", type).with(admin()).with(csrf())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"groupCode\":\"" + group + "\",\"permission\":\"" + permission + "\"}"));
        }
    }

    private List<String> codes(String userId) throws Exception {
        JsonNode page = JSON.readTree(mockMvc.perform(get("/api/dossier-types").param("size", "100").with(user(userId)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        List<String> codes = new ArrayList<>();
        for (JsonNode type : page.has("content") ? page.get("content") : page) {
            codes.add(type.get("code").asString());
        }
        return codes;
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
                        .header("Idempotency-Key", "grp-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"processDefinitionKey\":\"" + process + "\"}"))
                .andExpect(status().isCreated());
        return dossierId;
    }

    /** La tâche du dossier dans « Tâches » de l'utilisateur, ou {@code null}. */
    private JsonNode taskOn(String userId, String dossierId) throws Exception {
        JsonNode page = JSON.readTree(mockMvc.perform(get("/api/workflow-tasks/mine").param("size", "100").with(user(userId)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        List<JsonNode> found = new ArrayList<>();
        for (JsonNode task : page.get("content")) {
            if (dossierId.equals(task.get("dossierId").asString())) {
                found.add(task);
            }
        }
        assertThat(found).hasSizeLessThanOrEqualTo(1);
        return found.isEmpty() ? null : found.getFirst();
    }

    private static RequestPostProcessor admin() {
        return oidcLogin().idToken(token -> token.subject("admin-taches").claim("tenant_id", TENANT))
                .authorities(new SimpleGrantedAuthority("ROLE_TENANT_ADMIN"));
    }

    private static RequestPostProcessor user(String subject) {
        return oidcLogin().idToken(token -> token.subject(subject).claim("tenant_id", TENANT))
                .authorities(new SimpleGrantedAuthority("ROLE_DOSSIER_MANAGER"));
    }
}
