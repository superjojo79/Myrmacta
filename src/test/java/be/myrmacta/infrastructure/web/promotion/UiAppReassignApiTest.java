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

/** Écritures de tâches d'une interface applicative (A3c.3 : réassignation et statut métier) : chaîne HTTP réelle, tâches de l'utilisateur limitées aux types déclarés. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(OidcClientTestConfiguration.class)
class UiAppReassignApiTest {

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
    void reassigningFollowsTheRightsOfTheUseCasesAndStaysInsideTheGroupsOfTheApp() throws Exception {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase();
        String group = "COMPTA_" + suffix;
        String next = "DIRECTION_" + suffix;
        String hidden = "SECRET_" + suffix;
        String declared = "FACTURE_" + suffix;
        String alice = "alice-" + suffix;
        String bob = "bob-" + suffix;
        known(alice, Set.of());
        known(bob, Set.of());
        for (String code : List.of(group, next, hidden)) {
            userGroups.create(code, "Libellé " + code, "idp-" + code);
        }
        userGroups.addMember(group, alice);
        configure(declared, "traiterA" + suffix, group, List.of(alice, bob));
        startWorkflow(declared, "traiterA" + suffix, alice);
        String appGroup = "PORTAL_" + suffix;
        userGroups.create(appGroup, "Portail", "idp-" + suffix);
        userGroups.addMember(appGroup, alice);
        repository.replace(TENANT, "reassign", Map.of("app.yaml", "ui-format: 0.1.0\nid: reassign\ndossier-types: [" + declared
                + "]\nroles: {agent: {maps-to: [" + group + "]}, direction: {maps-to: [" + next + "]}}\n"), "sha-reassign-" + suffix, "u1",
                Instant.parse("2026-12-15T10:00:00Z"));
        accessUseCase.setGroups("reassign", Set.of(appGroup));
        String api = "/app/reassign/api/tasks";
        String task = JSON.readTree(get(api, user(alice)).getContentAsString()).get("content").get(0).get("id").asString();

        // statut métier dans la liste des dossiers
        JsonNode listed = JSON.readTree(get("/app/reassign/api/dossiers?type=" + declared, user(alice)).getContentAsString()).get("content");
        assertThat(listed.get(0).get("workflowStatus").asString()).isNotBlank();

        // groupes proposés : ceux des rôles de l'interface seulement
        String groups = get("/app/reassign/api/groups", user(alice)).getContentAsString();
        assertThat(groups).contains(group, next).doesNotContain(hidden).doesNotContain("idp-");

        // réassigner à une personne : réservé aux administrateurs, comme /api
        assertThat(get(api + "/" + task + "/assignable-users", user(alice)).getStatus()).isEqualTo(404);
        String users = get(api + "/" + task + "/assignable-users", admin()).getContentAsString();
        assertThat(users).contains(alice).doesNotContain("email");
        assertThat(send(api + "/" + task + "/reassign", user(alice), "{\"assigneeId\":\"" + bob + "\"}")).isEqualTo(404);
        assertThat(send(api + "/" + task + "/reassign", admin(), "{}")).isEqualTo(400);
        assertThat(send(api + "/" + task + "/reassign", admin(), "{\"assigneeId\":\"" + alice + "\"}")).isEqualTo(204);
        assertThat(get(api, user(alice)).getContentAsString()).contains("\"mine\":true");

        // CSRF exigé ; un dossier d'un type non déclaré reste invisible
        assertThat(postStatus(api + "/" + task + "/reassign", admin(), false)).isEqualTo(403);
        assertThat(postStatus(api + "/" + task + "/reassign-group", user(alice), false)).isEqualTo(403);
        String other = "AUTRE_" + suffix;
        configure(other, "traiterB" + suffix, group, List.of(alice));
        String otherDossier = startWorkflow(other, "traiterB" + suffix, alice);
        String otherTask = null;
        for (JsonNode candidate : JSON.readTree(get("/api/workflow-tasks/mine?size=100", user(alice)).getContentAsString()).get("content")) {
            if (candidate.get("dossierId").asString().equals(otherDossier)) {
                otherTask = candidate.get("taskId").asString();
            }
        }
        assertThat(otherTask).isNotNull();
        assertThat(send(api + "/" + otherTask + "/reassign-group", user(alice), "{\"groupCode\":\"" + next + "\"}")).isEqualTo(404);

        // réassigner à un groupe : un éditeur du dossier, vers un groupe de l'interface seulement
        assertThat(send(api + "/" + task + "/reassign-group", user(alice), "{\"groupCode\":\"" + hidden + "\"}")).isEqualTo(400);
        assertThat(send(api + "/inconnue/reassign-group", user(alice), "{\"groupCode\":\"" + next + "\"}")).isEqualTo(404);
        assertThat(send(api + "/" + task + "/reassign-group", user(alice), "{\"groupCode\":\"" + next + "\"}")).isEqualTo(204);
    }

    @Test
    void aGroupResponsibleDesignatedByTheAdminReassignsToAMemberOnly() throws Exception {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase();
        String group = "COMPTA_" + suffix;
        String declared = "FACTURE_" + suffix;
        String alice = "alice-" + suffix;
        String bob = "bob-" + suffix;
        String chef = "chef-" + suffix;
        String outsider = "zoe-" + suffix;
        for (String person : List.of(alice, bob, chef, outsider)) {
            known(person, Set.of());
        }
        userGroups.create(group, "Compta", null);
        userGroups.addMember(group, alice);
        userGroups.addMember(group, bob);
        configure(declared, "traiterC" + suffix, group, List.of(alice, bob, chef, outsider));
        String dossierId = startWorkflow(declared, "traiterC" + suffix, alice);
        repository.replace(TENANT, "chef", Map.of("app.yaml", "ui-format: 0.1.0\nid: chef\ndossier-types: [" + declared
                + "]\nroles: {agent: {maps-to: [" + group + "]}}\n"), "sha-chef-" + suffix, "u1", Instant.parse("2026-12-15T10:00:00Z"));
        accessUseCase.setGroups("chef", Set.of(group));
        String task = JSON.readTree(get("/app/chef/api/tasks", user(alice)).getContentAsString()).get("content").get(0).get("id").asString();
        String responsibles = "/api/user-groups/" + group + "/responsibles/";
        String link = JSON.readTree(get("/api/dossiers/" + dossierId + "/workflows", admin()).getContentAsString()).get("content").get(0).get("id").asString();
        String api = "/api/workflow-links/" + link;

        // avant la désignation : rien
        assertThat(get(api + "/assignable-users?taskId=" + task, user(chef)).getStatus()).isEqualTo(403);
        // seul l'administrateur désigne
        mockMvc.perform(put(responsibles + chef).with(user(chef)).with(csrf())).andExpect(status().isForbidden());
        mockMvc.perform(put(responsibles + chef)
                        .with(oidcLogin().authorities(new SimpleGrantedAuthority("ROLE_WORKFLOW_ADMIN"))).with(csrf()))
                .andExpect(status().isForbidden());
        mockMvc.perform(put(responsibles + "inconnu").with(admin()).with(csrf())).andExpect(status().isBadRequest());
        mockMvc.perform(put(responsibles + chef).with(admin()).with(csrf())).andExpect(status().isOk());
        assertThat(get("/api/user-groups/" + group, admin()).getContentAsString()).contains("\"responsibles\":[{\"userId\":\"" + chef);

        assertThat(get(api + "/tasks", user(chef)).getContentAsString()).contains("\"reassignable\":true");
        String users = get(api + "/assignable-users?taskId=" + task, user(chef)).getContentAsString();
        assertThat(users).contains(alice, bob).doesNotContain(outsider, "@");
        assertThat(send(api + "/tasks/" + task + "/reassign", user(chef), "{\"assigneeId\":\"" + outsider + "\"}")).isEqualTo(400);
        assertThat(send(api + "/tasks/" + task + "/reassign", user(chef), "{\"assigneeId\":\"" + bob + "\"}")).isEqualTo(204);
        assertThat(get(api + "/tasks", admin()).getContentAsString()).contains(bob);
        assertThat(jdbc.queryForObject("select count(*) from dossier_element where added_by = ?", Integer.class, chef)).isEqualTo(1);

        // le portail suit les mêmes droits pour une tâche qu'il montre
        mockMvc.perform(put("/api/user-groups/" + group + "/members/" + chef).with(admin()).with(csrf())).andExpect(status().isOk());
        assertThat(get("/app/chef/api/tasks/" + task + "/assignable-users", user(chef)).getContentAsString())
                .contains(alice, bob).doesNotContain(outsider, "@");
        assertThat(send("/app/chef/api/tasks/" + task + "/reassign", user(chef), "{\"assigneeId\":\"" + outsider + "\"}")).isEqualTo(400);
        assertThat(send("/app/chef/api/tasks/" + task + "/reassign", user(chef), "{\"assigneeId\":\"" + alice + "\"}")).isEqualTo(204);

        // retiré : le droit disparaît
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete(responsibles + chef)
                .with(admin()).with(csrf())).andExpect(status().isOk());
        assertThat(send(api + "/tasks/" + task + "/reassign", user(chef), "{\"assigneeId\":\"" + bob + "\"}")).isEqualTo(403);
    }

    @Test
    void aGroupResponsibleSeesAndTakesOverTheTasksOfTheTeamAndNobodyElseDoes() throws Exception {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase();
        String group = "COMPTA_" + suffix;
        String other = "AUTRE_" + suffix;
        String declared = "FACTURE_" + suffix;
        String alice = "alice-" + suffix;
        String bob = "bob-" + suffix;
        String chef = "chef-" + suffix;
        String boss = "boss-" + suffix;
        for (String person : List.of(alice, bob, chef, boss)) {
            known(person, Set.of());
        }
        userGroups.create(group, "Compta", null);
        userGroups.create(other, "Autre", null);
        userGroups.addMember(group, alice);
        userGroups.addMember(group, bob);
        userGroups.addMember(group, chef);
        userGroups.addResponsible(group, chef);
        // responsable d'un autre groupe : rien sur celui-ci
        userGroups.addResponsible(other, boss);
        configure(declared, "traiterE" + suffix, group, List.of(alice, bob, chef, boss));
        startWorkflow(declared, "traiterE" + suffix, alice);
        repository.replace(TENANT, "equipe", Map.of("app.yaml", "ui-format: 0.1.0\nid: equipe\ndossier-types: [" + declared
                + "]\nroles: {agent: {maps-to: [" + group + ", " + other + "]}}\n"), "sha-equipe-" + suffix, "u1",
                Instant.parse("2026-12-15T10:00:00Z"));
        userGroups.addMember(other, boss);
        accessUseCase.setGroups("equipe", Set.of(group, other));
        String api = "/app/equipe/api/";
        String task = JSON.readTree(get(api + "tasks", user(alice)).getContentAsString()).get("content").get(0).get("id").asString();
        assertThat(send(api + "tasks/" + task + "/claim", user(alice), "{}")).isEqualTo(204);

        // un collègue et le responsable d'un autre groupe : ni liste, ni détail
        for (String person : List.of(bob, boss)) {
            assertThat(JSON.readTree(get(api + "team-tasks", user(person)).getContentAsString()).get("content").size()).isZero();
            assertThat(get(api + "tasks/" + task, user(person)).getStatus()).isEqualTo(404);
        }
        assertThat(JSON.readTree(get(api + "team-tasks", admin()).getContentAsString()).get("content").size()).isZero();

        JsonNode team = JSON.readTree(get(api + "team-tasks", user(chef)).getContentAsString()).get("content");
        assertThat(team.size()).isEqualTo(1);
        assertThat(team.get(0).get("assigneeName").asString()).isEqualTo(alice);
        assertThat(team.get(0).get("mine").asBoolean()).isFalse();
        // sa propre boîte ne change pas
        assertThat(JSON.readTree(get(api + "tasks", user(chef)).getContentAsString()).get("content").size()).isZero();

        JsonNode detail = JSON.readTree(get(api + "tasks/" + task, user(chef)).getContentAsString());
        assertThat(detail.get("readOnly").asBoolean()).isTrue();
        assertThat(detail.get("canTakeOver").asBoolean()).isTrue();
        assertThat(detail.get("assigneeName").asString()).isEqualTo(alice);
        assertThat(detail.get("form").size()).isZero();
        assertThat(send(api + "tasks/" + task + "/complete", user(chef), "{\"variables\":{}}")).isEqualTo(404);

        assertThat(send(api + "tasks/" + task + "/reassign", user(chef), "{\"assigneeId\":\"" + chef + "\"}")).isEqualTo(204);
        JsonNode mine = JSON.readTree(get(api + "tasks/" + task, user(chef)).getContentAsString());
        assertThat(mine.get("mine").asBoolean()).isTrue();
        assertThat(mine.get("readOnly").asBoolean()).isFalse();

        // le droit sur le dossier reste exigé : sans lui, ni liste ni détail
        send(api + "tasks/" + task + "/reassign", user(chef), "{\"assigneeId\":\"" + alice + "\"}");
        jdbc.update("delete from dossier_type_acl where subject_user_id = ?", chef);
        assertThat(JSON.readTree(get(api + "team-tasks", user(chef)).getContentAsString()).get("content").size()).isZero();
        assertThat(get(api + "tasks/" + task, user(chef)).getStatus()).isEqualTo(404);
    }

    private int send(String path, RequestPostProcessor who, String body) throws Exception {
        return mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(path).with(who).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn().getResponse().getStatus();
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
