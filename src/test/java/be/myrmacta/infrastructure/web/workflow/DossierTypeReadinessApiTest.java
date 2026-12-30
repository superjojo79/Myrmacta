package be.myrmacta.infrastructure.web.workflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import be.myrmacta.support.OidcClientTestConfiguration;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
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

/**
 * Registre §183 — bilan de mise en service par la vraie chaîne HTTP : un type neuf n'est pas en service ; publier le
 * processus, créer le groupe et lui donner le droit lève les blocages.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(OidcClientTestConfiguration.class)
class DossierTypeReadinessApiTest {

    private static final String TENANT = "tenant_dev";
    private static final ObjectMapper JSON = JsonMapper.builder().build();

    @Autowired private MockMvc mockMvc;

    private final String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase();
    private final String type = "BILAN_" + suffix;
    private final String process = "bilan" + suffix;
    private final String group = "BILAN_" + suffix;

    @Test
    void blockersDisappearAsTheTypeIsPutIntoService() throws Exception {
        mockMvc.perform(post("/api/dossier-types").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"code":"%s","label":"Bilan","workflowKey":"%s","active":true,"allowUnknownFields":false,
                                 "fieldDefinitions":[]}
                                """.formatted(type, process)))
                .andExpect(status().isCreated());

        assertThat(checks()).containsExactlyInAnyOrder("WORKFLOW_CONFIG_MISSING", "PROCESS_MISSING", "NO_ACCESS");

        publish();
        assertThat(checks()).containsExactlyInAnyOrder("GROUP_MISSING", "NO_ACCESS", "REFERENCE_MISSING");

        mockMvc.perform(post("/api/user-groups").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + group + "\",\"label\":\"G\",\"idpGroup\":\"/services/bilan-" + suffix + "\"}"))
                .andExpect(status().isCreated());
        mockMvc.perform(post("/api/dossier-types/{code}/group-acl", type).with(admin()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"groupCode\":\"" + group + "\",\"permission\":\"EDIT\"}"))
                .andExpect(status().isNoContent());

        assertThat(checks()).containsExactlyInAnyOrder("GROUP_NO_KNOWN_MEMBER", "REFERENCE_MISSING");
        mockMvc.perform(get("/api/dossier-types/{code}/readiness", type).with(admin()))
                .andExpect(jsonPath("$.ready").value(false))
                .andExpect(jsonPath("$.workflowKey").value(process))
                .andExpect(jsonPath("$.findings[0].severity").value("BLOCKER"))
                .andExpect(jsonPath("$.findings[0].stepName").value("Notifier le demandeur"))
                .andExpect(jsonPath("$.findings[0].source").value("notificationTemplates"));
    }

    @Test
    void onlyATenantAdminReadsIt_andAnUnknownTypeIsNotFound() throws Exception {
        mockMvc.perform(get("/api/dossier-types/{code}/readiness", "ABSENT_" + suffix).with(admin()))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/dossier-types/{code}/readiness", "ABSENT_" + suffix)
                        .with(oidcLogin().idToken(token -> token.subject("u").claim("tenant_id", TENANT))
                                .authorities(new SimpleGrantedAuthority("ROLE_WORKFLOW_ADMIN"))))
                .andExpect(status().isForbidden());
    }

    /**
     * §192 — un modèle actif qui cite un champ absent du type fait échouer la génération du PDF : le bilan le signale
     * comme avertissement, sans bloquer la mise en service.
     */
    @Test
    void aTemplateCitingAnUnknownFieldWarnsWithoutBlockingReadiness() throws Exception {
        String letter = "lettre-" + suffix.toLowerCase();
        mockMvc.perform(post("/api/dossier-types").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"code":"%s","label":"Bilan","workflowKey":"%s","active":true,"allowUnknownFields":false,
                                 "fieldDefinitions":[{"name":"motif","label":"Motif","type":"STRING","required":false}]}
                                """.formatted(type, process)))
                .andExpect(status().isCreated());

        JsonNode created = JSON.readTree(mockMvc.perform(post("/api/document-templates").with(admin()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"templateKey\":\"" + letter + "\",\"label\":\"Lettre\","
                                + "\"htmlContent\":\"<p th:text=\\\"${dossierFields.motfi}\\\">x</p>\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
        mockMvc.perform(post("/api/document-templates/{id}/activate", created.get("id").asString())
                        .with(admin()).with(csrf()))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/workflow-type-configs").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"workflowKey":"%s","label":"Bilan","onStartDossierStatus":"EN_COURS",
                                 "allowedDossierStatuses":["OUVERT","EN_COURS"],
                                 "statusDefinitions":[{"code":"OUVERTE","label":"Ouverte","initial":true,"outcome":"NONE"}]}
                                """.formatted(process)))
                .andExpect(status().isCreated());
        String bpmn = """
                <?xml version="1.0" encoding="UTF-8"?>
                <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:flowable="http://flowable.org/bpmn"
                             targetNamespace="http://myrmacta/test">
                  <process id="%s" name="Bilan" isExecutable="true">
                    <startEvent id="debut"/>
                    <serviceTask id="lettre" name="Écrire la lettre" flowable:delegateExpression="${documentGenerationTask}"
                                 flowable:documentType="%s"/>
                    <endEvent id="fin"/>
                    <sequenceFlow id="f1" sourceRef="debut" targetRef="lettre"/>
                    <sequenceFlow id="f2" sourceRef="lettre" targetRef="fin"/>
                  </process>
                </definitions>
                """.formatted(process, letter);
        mockMvc.perform(multipart("/api/workflow-bpmn-deployments").file(new MockMultipartFile("file", process + ".bpmn20.xml",
                                "application/xml", bpmn.getBytes(StandardCharsets.UTF_8)))
                        .with(admin()).with(csrf()))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/user-groups").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + group + "\",\"label\":\"G\",\"idpGroup\":\"/services/bilan2-" + suffix + "\"}"))
                .andExpect(status().isCreated());
        mockMvc.perform(post("/api/dossier-types/{code}/group-acl", type).with(admin()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"groupCode\":\"" + group + "\",\"permission\":\"EDIT\"}"))
                .andExpect(status().isNoContent());

        assertThat(checks()).containsExactlyInAnyOrder("GROUP_NO_KNOWN_MEMBER", "TEMPLATE_UNKNOWN_FIELD");
        JsonNode report = JSON.readTree(mockMvc.perform(get("/api/dossier-types/{code}/readiness", type).with(admin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ready").value(true))
                .andReturn().getResponse().getContentAsString());
        JsonNode finding = findingsNamed(report, "TEMPLATE_UNKNOWN_FIELD");
        assertThat(finding.get("severity").asString()).isEqualTo("WARNING");
        assertThat(finding.get("stepName").asString()).isEqualTo("Écrire la lettre");
        assertThat(finding.get("value").asString()).isEqualTo(letter + " (dossierFields.motfi)");
        assertThat(finding.get("source").asString()).isEqualTo("documentTemplates");
    }

    private static JsonNode findingsNamed(JsonNode report, String check) {
        for (JsonNode finding : report.get("findings")) {
            if (check.equals(finding.get("check").asString())) {
                return finding;
            }
        }
        throw new AssertionError("No finding " + check + " in " + report);
    }

    private List<String> checks() throws Exception {
        JsonNode report = JSON.readTree(mockMvc.perform(get("/api/dossier-types/{code}/readiness", type).with(admin()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        List<String> checks = new ArrayList<>();
        report.get("findings").forEach(finding -> checks.add(finding.get("check").asString()));
        return checks;
    }

    private void publish() throws Exception {
        mockMvc.perform(post("/api/workflow-type-configs").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"workflowKey":"%s","label":"Bilan","onStartDossierStatus":"EN_COURS",
                                 "allowedDossierStatuses":["OUVERT","EN_COURS"],
                                 "statusDefinitions":[{"code":"OUVERTE","label":"Ouverte","initial":true,"outcome":"NONE"}]}
                                """.formatted(process)))
                .andExpect(status().isCreated());
        // Le gabarit est créé en brouillon pour que le déploiement l'accepte, puis retiré : la référence devient absente.
        String template = "bilan-" + suffix.toLowerCase();
        JsonNode created = JSON.readTree(mockMvc.perform(post("/api/notification-templates").with(admin()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"templateKey\":\"" + template + "\",\"label\":\"B\",\"subject\":\"s\",\"textBody\":\"b\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
        String id = created.get("id").asString();
        mockMvc.perform(post("/api/notification-templates/{id}/activate", id).with(admin()).with(csrf()))
                .andExpect(status().isOk());
        String bpmn = """
                <?xml version="1.0" encoding="UTF-8"?>
                <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:flowable="http://flowable.org/bpmn"
                             targetNamespace="http://myrmacta/test">
                  <process id="%s" name="Bilan" isExecutable="true">
                    <startEvent id="debut"/>
                    <userTask id="traiter" name="Traiter" flowable:candidateGroups="%s"/>
                    <serviceTask id="avis" name="Notifier le demandeur" flowable:delegateExpression="${notificationDispatchTask}"
                                 flowable:notificationChannels="EMAIL" flowable:notificationTo="a@example.org"
                                 flowable:notificationTemplate="%s"/>
                    <endEvent id="fin"/>
                    <sequenceFlow id="f1" sourceRef="debut" targetRef="traiter"/>
                    <sequenceFlow id="f2" sourceRef="traiter" targetRef="avis"/>
                    <sequenceFlow id="f3" sourceRef="avis" targetRef="fin"/>
                  </process>
                </definitions>
                """.formatted(process, group, template);
        mockMvc.perform(multipart("/api/workflow-bpmn-deployments").file(new MockMultipartFile("file", process + ".bpmn20.xml",
                                "application/xml", bpmn.getBytes(StandardCharsets.UTF_8)))
                        .with(admin()).with(csrf()))
                .andExpect(status().isCreated());
        mockMvc.perform(post("/api/notification-templates/{id}/archive", id).with(admin()).with(csrf()))
                .andExpect(status().isOk());
    }

    private static RequestPostProcessor admin() {
        return oidcLogin().idToken(token -> token.subject("admin-bilan").claim("tenant_id", TENANT))
                .authorities(new SimpleGrantedAuthority("ROLE_TENANT_ADMIN"));
    }
}
