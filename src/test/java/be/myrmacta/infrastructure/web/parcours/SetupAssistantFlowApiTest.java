package be.myrmacta.infrastructure.web.parcours;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import be.myrmacta.domain.user.model.KnownUser;
import be.myrmacta.domain.user.port.out.KnownUserRepository;
import be.myrmacta.support.OidcClientTestConfiguration;
import com.jayway.jsonpath.JsonPath;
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
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Registre §187 — les appels de l'assistant de mise en service, dans l'ordre et par la vraie chaîne HTTP : un type part de
 * zéro, rien ne bloque à la fin, et son premier dossier est traité par un non-administrateur.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(OidcClientTestConfiguration.class)
class SetupAssistantFlowApiTest {

    private static final String TENANT = "tenant_dev";
    private static final ObjectMapper JSON = JsonMapper.builder().build();

    @Autowired private MockMvc mockMvc;
    @Autowired private KnownUserRepository knownUsers;

    @Test
    void aTypeStartsFromZeroAndItsFirstDossierIsHandledByAGroupMember() throws Exception {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        String type = "CONGE_" + suffix.toUpperCase();
        String process = "conge" + suffix;
        String group = "RH_" + suffix.toUpperCase();
        String form = "avis" + suffix;
        String alice = "alice-" + suffix;
        knownUsers.upsert(new KnownUser(TENANT, alice, alice, null, Set.of("DOSSIER_MANAGER"), Set.of(),
                Instant.parse("2026-10-31T08:00:00Z")));

        send(post("/api/dossier-types"), """
                {"code":"%s","label":"Congé","workflowKey":"%s","active":false,"allowUnknownFields":false,
                 "fieldDefinitions":[{"name":"motif","label":"Motif","type":"STRING","required":true}]}
                """.formatted(type, process), 201);
        send(post("/api/user-groups"), "{\"code\":\"" + group + "\",\"label\":\"RH\"}", 201);
        send(post("/api/dossier-types/{code}/group-acl", type), "{\"groupCode\":\"" + group + "\",\"permission\":\"EDIT\"}", 204);
        send(put("/api/user-groups/{code}/members/{userId}", group, alice), "", 200);
        send(post("/api/task-question-schemas"), """
                {"schemaKey":"%s","label":"Avis","fieldDefinitions":[{"name":"avis","label":"Avis","type":"STRING",
                 "required":false,"options":null,"group":null,"sensitive":false}]}
                """.formatted(form), 201);
        send(put("/api/parcours/{key}", process), """
                {"label":"Congé","expectedVersion":null,"definition":{"dossierTypeCode":"%s","closeDossierOnEnd":true,
                 "statuses":[{"code":"OUVERT","label":"Ouvert","initial":true,"outcome":"NONE"},
                             {"code":"TERMINE","label":"Terminé","initial":false,"outcome":"COMPLETED"}],
                 "allowedDossierStatuses":["OUVERT","EN_COURS"],"onStartDossierStatus":null,
                 "steps":[{"id":"etape1","kind":"QUESTION","params":{"schemaKey":"%s","candidateGroups":"%s"}}]}}
                """.formatted(type, form, group), 200);
        String compiled = send(post("/api/parcours/{key}/compile", process), "{\"dryRun\":false,\"replaceDraft\":false}", 200);
        send(post("/api/admin/drafts/BPMN/{key}/publish", process),
                "{\"expectedUpdatedAt\":\"" + JsonPath.read(compiled, "$.draftUpdatedAt") + "\"}", 200);
        // Avant l'activation, seul le type inactif bloque : c'est la condition que l'écran exige pour activer.
        assertThat(blockers(type)).containsExactly("TYPE_INACTIVE");
        send(patch("/api/dossier-types/{code}", type), "{\"active\":true}", 200);
        assertThat(blockers(type)).isEmpty();

        String dossierId = JSON.readTree(mockMvc.perform(post("/api/dossiers").with(user(alice)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"dossierTypeCode\":\"" + type + "\",\"label\":\"Essai\",\"fields\":{\"motif\":\"été\"}}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).get("id").asString();
        mockMvc.perform(patch("/api/dossiers/{id}/status", dossierId).with(user(alice)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"OUVERT\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/dossiers/{id}/workflows", dossierId).with(user(alice)).with(csrf())
                        .header("Idempotency-Key", "setup-" + suffix)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"processDefinitionKey\":\"" + process + "\"}"))
                .andExpect(status().isCreated());

        JsonNode task = taskOn(alice, dossierId);
        assertThat(task).isNotNull();
        mockMvc.perform(post("/api/workflow-links/{linkId}/tasks/{taskId}/claim",
                        task.get("linkId").asString(), task.get("taskId").asString()).with(user(alice)).with(csrf()))
                .andExpect(status().isNoContent());
        mockMvc.perform(post("/api/workflow-tasks/{taskId}/complete", task.get("taskId").asString())
                        .with(user(alice)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"variables\":{\"avis\":\"ok\"}}"))
                .andExpect(status().isNoContent());

        assertJourneyEnded(dossierId, "CLOTURE");
    }

    /**
     * Un parcours sans tâche se termine pendant son démarrage, avant la confirmation du lien : le lien se clôt tout de même,
     * et le dossier que le parcours a demandé de clore reste clos malgré le statut « au démarrage ».
     */
    @Test
    void aParcoursThatEndsWhileStartingClosesItsJourneyAndItsDossier() throws Exception {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        String type = "SYNC_" + suffix.toUpperCase();
        String process = "sync" + suffix;
        send(post("/api/dossier-types"), """
                {"code":"%s","label":"Sync","workflowKey":"%s","active":true,"allowUnknownFields":false,"fieldDefinitions":[]}
                """.formatted(type, process), 201);
        send(put("/api/parcours/{key}", process), """
                {"label":"Sync","expectedVersion":null,"definition":{"dossierTypeCode":"%s","closeDossierOnEnd":true,
                 "statuses":[{"code":"OUVERT","label":"Ouvert","initial":true,"outcome":"NONE"},
                             {"code":"TERMINE","label":"Terminé","initial":false,"outcome":"COMPLETED"}],
                 "allowedDossierStatuses":["OUVERT"],"onStartDossierStatus":"EN_COURS",
                 "steps":[{"id":"etape1","kind":"EXPRESSION","params":{"formula":"1 + 1","formulaResult":"deux"}}]}}
                """.formatted(type), 200);
        String compiled = send(post("/api/parcours/{key}/compile", process), "{\"dryRun\":false,\"replaceDraft\":false}", 200);
        send(post("/api/admin/drafts/BPMN/{key}/publish", process),
                "{\"expectedUpdatedAt\":\"" + JsonPath.read(compiled, "$.draftUpdatedAt") + "\"}", 200);
        String dossierId = JSON.readTree(send(post("/api/dossiers"),
                "{\"dossierTypeCode\":\"" + type + "\",\"label\":\"Essai\",\"fields\":{}}", 201)).get("id").asString();
        send(patch("/api/dossiers/{id}/status", dossierId), "{\"status\":\"OUVERT\"}", 200);

        mockMvc.perform(post("/api/dossiers/{id}/workflows", dossierId).with(admin()).with(csrf())
                        .header("Idempotency-Key", "sync-" + suffix)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"processDefinitionKey\":\"" + process + "\"}"))
                .andExpect(status().isCreated());

        assertJourneyEnded(dossierId, "CLOTURE");
    }

    private void assertJourneyEnded(String dossierId, String dossierStatus) throws Exception {
        JsonNode links = JSON.readTree(mockMvc.perform(get("/api/dossiers/{id}/workflows", dossierId).with(admin()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        JsonNode link = (links.has("content") ? links.get("content") : links).get(0);
        assertThat(link.get("status").asString()).isEqualTo("TERMINE");
        assertThat(link.path("endedAt").isNull() || link.path("endedAt").isMissingNode()).isFalse();
        JsonNode dossier = JSON.readTree(mockMvc.perform(get("/api/dossiers/{id}", dossierId).with(admin()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(dossier.get("status").asString()).isEqualTo(dossierStatus);
        assertThat(dossier.path("currentWorkflowLinkId").isNull() || dossier.path("currentWorkflowLinkId").isMissingNode()).isTrue();
    }

    /**
     * Registre §189 — une table telle que l'assistant et l'éditeur la produisent se publie, et un parcours qui la cite est
     * ensuite accepté. Sans la publication préalable, l'aperçu la refuse : c'est pourquoi l'assistant publie la table.
     */
    @Test
    void aDecisionTableMadeByTheAssistantIsAcceptedByAParcours() throws Exception {
        String key = "bareme" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <definitions xmlns="https://www.omg.org/spec/DMN/20191111/MODEL/" id="%1$sDefinitions" name="Barème" namespace="http://myrmacta.be/decisions">
                  <decision id="%1$s" name="Barème"><decisionTable id="%1$sTable" hitPolicy="FIRST">
                    <input id="Input_1" label="Montant"><inputExpression id="InputExpression_1" typeRef="double"><text>montant</text></inputExpression></input>
                    <output id="Output_1" name="%1$sResultat" typeRef="string" />
                    <rule id="r1"><inputEntry id="u1"><text></text></inputEntry><outputEntry id="l1"><text></text></outputEntry></rule>
                  </decisionTable></decision>
                </definitions>""".formatted(key);
        String preview = """
                {"key":"p%s","label":"Barème","definition":{"statuses":[{"code":"OUVERT","label":"Ouvert","initial":true,"outcome":"NONE"}],
                 "allowedDossierStatuses":["OUVERT"],"onStartDossierStatus":null,
                 "steps":[{"id":"etape1","kind":"DMN","params":{"decisionTableReferenceKey":"%s"}}]}}
                """.formatted(key, key);
        assertThat(JSON.readTree(send(post("/api/parcours/preview"), preview, 200)).get("problem").asString()).contains(key);

        String draft = send(put("/api/dmn-decision-drafts/{key}", key), JSON.writeValueAsString(Map.of("xml", xml)), 200);
        send(post("/api/admin/drafts/DMN/{key}/publish", key),
                "{\"expectedUpdatedAt\":\"" + JsonPath.read(draft, "$.updatedAt") + "\"}", 200);

        assertThat(JSON.readTree(send(post("/api/parcours/preview"), preview, 200)).path("problem").isMissingNode()
                || JSON.readTree(send(post("/api/parcours/preview"), preview, 200)).path("problem").isNull()).isTrue();
    }

    private String send(MockHttpServletRequestBuilder request, String body, int expected) throws Exception {
        return mockMvc.perform(request.with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().is(expected)).andReturn().getResponse().getContentAsString();
    }

    private List<String> blockers(String type) throws Exception {
        JsonNode report = JSON.readTree(mockMvc.perform(get("/api/dossier-types/{code}/readiness", type).with(admin()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        List<String> checks = new ArrayList<>();
        report.get("findings").forEach(finding -> {
            if ("BLOCKER".equals(finding.get("severity").asString())) {
                checks.add(finding.get("check").asString());
            }
        });
        return checks;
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
        return oidcLogin().idToken(token -> token.subject("admin-assistant").claim("tenant_id", TENANT))
                .authorities(new SimpleGrantedAuthority("ROLE_TENANT_ADMIN"));
    }

    private static RequestPostProcessor user(String subject) {
        return oidcLogin().idToken(token -> token.subject(subject).claim("tenant_id", TENANT))
                .authorities(new SimpleGrantedAuthority("ROLE_DOSSIER_MANAGER"));
    }
}
