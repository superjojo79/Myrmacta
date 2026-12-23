package be.myrmacta.infrastructure.web.parcours;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import be.myrmacta.domain.user.model.KnownUser;
import be.myrmacta.domain.user.port.out.KnownUserRepository;
import be.myrmacta.support.OidcClientTestConfiguration;
import com.icegreen.greenmail.junit5.GreenMailExtension;
import com.icegreen.greenmail.util.ServerSetup;
import com.jayway.jsonpath.JsonPath;
import jakarta.mail.internet.MimeMessage;
import java.io.IOException;
import java.net.ServerSocket;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Registre §188 — critère de fin de W4b, par la vraie chaîne HTTP : avec un modèle de document et un gabarit d'e-mail créés
 * en brouillon puis activés comme le fait l'assistant, le dossier d'essai produit le document et envoie l'e-mail.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(OidcClientTestConfiguration.class)
class SetupAssistantTemplatesIT {

    private static final String TENANT = "tenant_dev";
    private static final ObjectMapper JSON = JsonMapper.builder().build();
    private static final int SMTP_PORT = freePort();

    @RegisterExtension
    static final GreenMailExtension MAIL = new GreenMailExtension(new ServerSetup(SMTP_PORT, "127.0.0.1", "smtp"));

    @DynamicPropertySource
    static void smtp(DynamicPropertyRegistry registry) {
        registry.add("spring.mail.host", () -> "127.0.0.1");
        registry.add("spring.mail.port", () -> SMTP_PORT);
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private KnownUserRepository knownUsers;

    @Test
    void theTrialDossierProducesTheDocumentAndSendsTheEmail() throws Exception {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        String type = "COURRIER_" + suffix.toUpperCase();
        String process = "courrier" + suffix;
        String group = "RH_" + suffix.toUpperCase();
        String form = "avis" + suffix;
        String documentKey = "accuse-" + suffix;
        String mailKey = "avis-rendu-" + suffix;
        String alice = "alice-" + suffix;
        String recipient = "dest-" + suffix + "@example.org";
        knownUsers.upsert(new KnownUser(TENANT, alice, alice, null, Set.of("DOSSIER_MANAGER"), Set.of(),
                Instant.parse("2026-10-31T08:00:00Z")));

        send(post("/api/dossier-types"), """
                {"code":"%s","label":"Courrier","workflowKey":"%s","active":false,"allowUnknownFields":false,
                 "fieldDefinitions":[{"name":"email","label":"E-mail","type":"STRING","required":true}]}
                """.formatted(type, process), 201);
        send(post("/api/user-groups"), "{\"code\":\"" + group + "\",\"label\":\"RH\"}", 201);
        send(post("/api/dossier-types/{code}/group-acl", type), "{\"groupCode\":\"" + group + "\",\"permission\":\"EDIT\"}", 204);
        send(put("/api/user-groups/{code}/members/{userId}", group, alice), "", 200);
        send(post("/api/task-question-schemas"), """
                {"schemaKey":"%s","label":"Avis","fieldDefinitions":[{"name":"avis","label":"Avis","type":"STRING",
                 "required":false,"options":null,"group":null,"sensitive":false}]}
                """.formatted(form), 201);
        String document = send(post("/api/document-templates"), """
                {"templateKey":"%s","label":"Accusé","locale":"fr","htmlContent":"<p>Accusé pour [[${dossierFields.email}]]</p>"}
                """.formatted(documentKey), 201);
        String mail = send(post("/api/notification-templates"), """
                {"templateKey":"%s","label":"Avis rendu","locale":"fr","subject":"Avis rendu [[${dossier.reference}]]",
                 "textBody":"Votre dossier [[${dossier.reference}]] a reçu un avis."}
                """.formatted(mailKey), 201);
        send(put("/api/parcours/{key}", process), """
                {"label":"Courrier","expectedVersion":null,"definition":{"dossierTypeCode":"%s",
                 "statuses":[{"code":"OUVERT","label":"Ouvert","initial":true,"outcome":"NONE"},
                             {"code":"TERMINE","label":"Terminé","initial":false,"outcome":"COMPLETED"}],
                 "allowedDossierStatuses":["OUVERT","EN_COURS"],"onStartDossierStatus":null,
                 "steps":[
                  {"id":"etape1","kind":"QUESTION","params":{"schemaKey":"%s","candidateGroups":"%s"}},
                  {"id":"etape2","kind":"DOCUMENT","params":{"documentType":"%s","documentLocale":"fr","attach":"true"}},
                  {"id":"etape3","kind":"NOTIFY","params":{"notificationChannels":"EMAIL",
                     "notificationTo":"dossierField:email","notificationTemplate":"%s","notificationLocale":"fr"}}]}}
                """.formatted(type, form, group, documentKey, mailKey), 200);

        // L'assistant active les modèles avant de publier : la publication refuse un modèle en brouillon.
        send(post("/api/document-templates/{id}/activate", JsonPath.<String>read(document, "$.id")), "", 200);
        send(post("/api/notification-templates/{id}/activate", JsonPath.<String>read(mail, "$.id")), "", 200);
        String compiled = send(post("/api/parcours/{key}/compile", process), "{\"dryRun\":false,\"replaceDraft\":false}", 200);
        send(post("/api/admin/drafts/BPMN/{key}/publish", process),
                "{\"expectedUpdatedAt\":\"" + JsonPath.read(compiled, "$.draftUpdatedAt") + "\"}", 200);
        send(patch("/api/dossier-types/{code}", type), "{\"active\":true}", 200);

        String dossierId = JSON.readTree(asUser(alice, post("/api/dossiers"),
                "{\"dossierTypeCode\":\"" + type + "\",\"label\":\"Essai\",\"fields\":{\"email\":\"" + recipient + "\"}}", 201))
                .get("id").asString();
        asUser(alice, patch("/api/dossiers/{id}/status", dossierId), "{\"status\":\"OUVERT\"}", 200);
        asUser(alice, post("/api/dossiers/{id}/workflows", dossierId).header("Idempotency-Key", "setup-" + suffix),
                "{\"processDefinitionKey\":\"" + process + "\"}", 201);
        JsonNode task = taskOn(alice, dossierId);
        String link = task.get("linkId").asString();
        String taskId = task.get("taskId").asString();
        asUser(alice, post("/api/workflow-links/{linkId}/tasks/{taskId}/claim", link, taskId), "", 204);
        asUser(alice, post("/api/workflow-tasks/{taskId}/complete", taskId),
                "{\"variables\":{\"avis\":\"favorable\"}}", 204);

        String elements = mockMvc.perform(get("/api/dossiers/{id}/elements", dossierId).with(user(alice)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(elements).contains("PRODUCED_DOC", "\"workflowStepId\":\"etape2Attach\"", "application/pdf");
        MimeMessage message = messageTo(recipient);
        assertThat(message.getSubject()).startsWith("Avis rendu ");
        assertThat(message.getContent().toString()).contains("a reçu un avis");
    }

    private MimeMessage messageTo(String recipient) throws Exception {
        long deadline = System.currentTimeMillis() + 30_000;
        while (System.currentTimeMillis() < deadline) {
            for (MimeMessage message : MAIL.getReceivedMessages()) {
                if (Arrays.stream(message.getAllRecipients()).anyMatch(a -> a.toString().equals(recipient))) {
                    return message;
                }
            }
            Thread.sleep(100);
        }
        throw new AssertionError("no e-mail received for the trial dossier");
    }

    private String send(MockHttpServletRequestBuilder request, String body, int expected) throws Exception {
        return mockMvc.perform(request.with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().is(expected)).andReturn().getResponse().getContentAsString();
    }

    private String asUser(String userId, MockHttpServletRequestBuilder request, String body, int expected) throws Exception {
        return mockMvc.perform(request.with(user(userId)).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().is(expected)).andReturn().getResponse().getContentAsString();
    }

    private JsonNode taskOn(String userId, String dossierId) throws Exception {
        JsonNode page = JSON.readTree(mockMvc.perform(get("/api/workflow-tasks/mine").param("size", "100").with(user(userId)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        for (JsonNode task : page.get("content")) {
            if (dossierId.equals(task.get("dossierId").asString())) {
                return task;
            }
        }
        throw new AssertionError("no task for the dossier");
    }

    private static RequestPostProcessor admin() {
        return oidcLogin().idToken(token -> token.subject("admin-assistant").claim("tenant_id", TENANT))
                .authorities(new SimpleGrantedAuthority("ROLE_TENANT_ADMIN"));
    }

    private static RequestPostProcessor user(String subject) {
        return oidcLogin().idToken(token -> token.subject(subject).claim("tenant_id", TENANT))
                .authorities(new SimpleGrantedAuthority("ROLE_DOSSIER_MANAGER"));
    }

    private static int freePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
