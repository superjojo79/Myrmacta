package be.myrmacta.infrastructure.parcours;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import be.myrmacta.domain.dossier.model.Dossier;
import be.myrmacta.domain.dossier.model.DossierStatus;
import be.myrmacta.domain.dossier.model.DossierWorkflowLink;
import be.myrmacta.domain.dossier.port.out.DossierRepository;
import be.myrmacta.domain.dossier.port.out.DossierTypeRepository;
import be.myrmacta.domain.dossier.port.out.DossierWorkflowLinkRepository;
import be.myrmacta.domain.dossier.model.DossierType;
import be.myrmacta.domain.notification.port.in.SendNotificationUseCase;
import be.myrmacta.domain.parcours.ParcoursCompiler;
import be.myrmacta.domain.parcours.model.ParcoursDefinition;
import be.myrmacta.domain.workflow.model.StatusOutcome;
import be.myrmacta.domain.workflow.model.WorkflowStatusDefinition;
import be.myrmacta.domain.workflow.portal.model.PortalLink;
import be.myrmacta.domain.workflow.portal.model.PortalLinkStatus;
import be.myrmacta.domain.workflow.portal.model.PortalLinkStatusReason;
import be.myrmacta.domain.workflow.portal.port.in.SendPortalInvitesUseCase;
import be.myrmacta.domain.workflow.portal.port.out.PortalLinkRepository;
import be.myrmacta.support.OidcClientTestConfiguration;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.flowable.engine.ManagementService;
import org.flowable.engine.RepositoryService;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.TaskService;
import org.flowable.job.api.Job;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * Lot 2 (#315, registre §195) — expiration d'une étape EXTERNAL du parcours, sur le vrai moteur avec le portail
 * activé : l'interruption de la tâche révoque le lien portail (D-PORTAL-HOOK), et la réponse tardive du tiers est
 * refusée avec le refus neutre habituel (lien révoqué, tâche disparue — double protection du
 * {@code PortalAccessResolver}).
 */
@SpringBootTest(properties = {
        "app.portal.enabled=true",
        "app.portal.public-base-url=https://ff.example.org/tenant_dev",
        "app.portal.send.poll-delay=1h",
        "app.portal.expiry.poll-delay=1h"
})
@AutoConfigureMockMvc
@Import({OidcClientTestConfiguration.class, be.myrmacta.infrastructure.web.portal.FixedClockPortalRateLimiterConfig.class})
class ParcoursTimerPortalIT {

    private static final tools.jackson.databind.ObjectMapper MAPPER = tools.jackson.databind.json.JsonMapper.builder().build();
    private static final String TENANT = "tenant_dev";
    private static final String TOKEN = "X-Portal-Token";
    private static final Pattern TOKEN_IN_LINK = Pattern.compile("/portal/#([A-Za-z0-9_-]{43})");

    /** Comme l'exemple OnboardingOrchestration : l'exécuteur asynchrone est coupé, le minuteur est piloté par le test. */
    @DynamicPropertySource
    static void jobs(DynamicPropertyRegistry registry) {
        registry.add("flowable.async-executor-activate", () -> "false");
    }

    @Autowired private RepositoryService repositoryService;
    @Autowired private RuntimeService runtimeService;
    @Autowired private TaskService taskService;
    @Autowired private ManagementService managementService;
    @Autowired private DossierRepository dossiers;
    @Autowired private DossierTypeRepository dossierTypes;
    @Autowired private DossierWorkflowLinkRepository links;
    @Autowired private PortalLinkRepository portalLinks;
    @Autowired private SendPortalInvitesUseCase sendPortalInvites;
    @Autowired private be.myrmacta.domain.workflow.port.out.TaskQuestionSchemaRepository schemas;
    @Autowired private MockMvc mockMvc;

    /** Les notifications internes (suivi BROWSER) ne passent plus par le port e-mail : seules les invitations comptent. */
    @MockitoBean private SendNotificationUseCase sendNotificationUseCase;
    @MockitoBean private be.myrmacta.domain.notification.port.out.EmailPort emailPort;

    private final List<String> deployments = new ArrayList<>();

    /** Les e-mails réellement aboutis, capturés sur le port de notification. */
    private final List<be.myrmacta.domain.notification.model.NotificationEvent> delivered = new ArrayList<>();

    @BeforeEach
    void reset() {
        if (dossierTypes.findByCode(TENANT, "PARCOURS").isEmpty()) {
            dossierTypes.save(new DossierType(UUID.randomUUID(), TENANT, "PARCOURS", "Parcours", "parcoursProcess", true,
                    true, List.of(), null, false, null, List.of(), List.of(), "test", "test"));
        }
        if (schemas.findByKey(TENANT, "avis-externe").isEmpty()) {
            schemas.save(new be.myrmacta.domain.workflow.model.TaskQuestionSchema(UUID.randomUUID(), TENANT,
                    "avis-externe", "Avis du tiers", List.of(
                            new be.myrmacta.domain.dossier.model.FieldDefinition("disponible", "Disponible ?",
                                    be.myrmacta.domain.dossier.model.FieldType.BOOLEAN, true, null, List.of(), null),
                            new be.myrmacta.domain.dossier.model.FieldDefinition("commentaire", "Commentaire",
                                    be.myrmacta.domain.dossier.model.FieldType.STRING, false, null, List.of(), null)),
                    "test", "test"));
        }
        delivered.clear();
        org.mockito.Mockito.doAnswer(invocation -> {
                    delivered.add(invocation.getArgument(0));
                    return List.of();
                }).when(sendNotificationUseCase).send(any(), anyString());
    }

    /** Les e-mails envoyés par le parcours (canal EMAIL) : les invitations passent par un autre port. */
    private List<be.myrmacta.domain.notification.model.NotificationEvent> sentEmails() {
        return delivered.stream()
                .filter(e -> e.channels().contains(be.myrmacta.domain.notification.model.NotificationChannel.EMAIL))
                .toList();
    }

    @AfterEach
    void undeploy() {
        deployments.forEach(id -> repositoryService.deleteDeployment(id, true));
        deployments.clear();
    }

    /**
     * L'expiration interrompt la tâche externe : le lien portail vivant est révoqué (raison TASK_GONE), la réponse
     * tardive du tiers — consultation comme soumission — est refusée avec le refus neutre, et le parcours finit.
     */
    @Test
    void anExpiredExternalTaskRevokesThePortalLinkAndRefusesTheLateReply() throws Exception {
        String key = "expirationPortail" + System.nanoTime();
        deploy(key, externalTimeoutParcours());
        String recipient = "tiers-" + System.nanoTime() + "@example.org";
        Dossier dossier = dossiers.save(new Dossier(UUID.randomUUID(), TENANT, "REF-" + System.nanoTime(), "PARCOURS",
                "Parcours", DossierStatus.OUVERT, Map.of("contactEmail", recipient), null, 0L, "test", Instant.now(),
                "test", Instant.now(), null, null, null));
        start(key, dossier);

        // la tâche externe existe et un lien portail vivant est émis dès sa création, puis activé par l'invitation
        org.flowable.task.api.Task task = taskService.createTaskQuery()
                .processVariableValueEquals("dossierId", dossier.id().toString()).singleResult();
        assertThat(task).as("la tâche externe est créée").isNotNull();
        PortalLink pending = portalLinks.findLiveByTaskId(task.getId()).getFirst();
        assertThat(pending.status()).as("le lien portail est émis dès la création").isEqualTo(PortalLinkStatus.PENDING_SEND);
        sendPortalInvites.sendPending();
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(emailPort, atLeastOnce()).send(eq(recipient), anyString(), body.capture());
        Matcher matcher = TOKEN_IN_LINK.matcher(body.getValue());
        assertThat(matcher.find()).as("l'invitation porte le lien portail").isTrue();
        String token = matcher.group(1);
        assertThat(portalLinks.findById(pending.id()).orElseThrow().status()).isEqualTo(PortalLinkStatus.ACTIVE);

        // l'expiration sonne : la tâche disparaît dans la transaction du minuteur, AVANT la cible (relecture lot 2)
        Job timer = managementService.createTimerJobQuery().processInstanceId(task.getProcessInstanceId()).singleResult();
        assertThat(timer).as("le minuteur de l'expiration est armé").isNotNull();
        managementService.executeJob(managementService.moveTimerToExecutableJob(timer.getId()).getId());

        assertThat(taskService.createTaskQuery().taskId(task.getId()).singleResult())
                .as("la tâche interrompue disparaît").isNull();
        // le lien portail est révoqué par la disparition de la tâche : la réponse tardive est refusée, même si la
        // cible de l'expiration n'a pas encore tourné (elle attend son job asynchrone)
        PortalLink revoked = portalLinks.findById(pending.id()).orElseThrow();
        assertThat(revoked.status()).as("le lien portail est révoqué").isEqualTo(PortalLinkStatus.REVOKED);
        assertThat(revoked.statusReason()).isEqualTo(PortalLinkStatusReason.TASK_GONE);
        mockMvc.perform(get("/api/portal/task").header(TOKEN, token).with(ip("10.30.0.1")))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/portal/task/submit").header(TOKEN, token).with(ip("10.30.0.2"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"answers\":{\"disponible\":true,\"commentaire\":\"trop tard\"}}"))
                .andExpect(status().isNotFound());
        assertThat(taskService.createTaskQuery().taskId(task.getId()).singleResult())
                .as("aucune tâche ne réapparaît : la réponse tardive n'a rien complété").isNull();

        // puis la suite de l'expiration part dans son job asynchrone : le parcours finit par sa cible
        managementService.executeJob(managementService.createJobQuery()
                .processInstanceId(task.getProcessInstanceId()).singleResult().getId());
        assertThat(runtimeService.createProcessInstanceQuery().processInstanceId(task.getProcessInstanceId()).count())
                .as("le parcours finit par la cible de l'expiration").isZero();
        assertThat(links.findByProcessInstanceId(TENANT, task.getProcessInstanceId()).orElseThrow().isTerminated())
                .as("le lien dossier/workflow se clôt").isTrue();
    }

    /**
     * Relecture lot 2 (bloquant, prouvé par le relecteur) — un échec en aval de l'expiration ne l'annule plus :
     * la cible (une décision sur une variable jamais posée) échoue dans SON job asynchrone, mais la tâche reste
     * fermée, le lien portail reste révoqué, la réponse tardive reste refusée, et l'incident est visible puis
     * relançable par l'API applicative.
     */
    @Test
    void anExpiredExternalTaskWhoseTargetFailsStaysClosedAndKeepsARetryableIncident() throws Exception {
        String key = "expirationPortailEchec" + System.nanoTime();
        deploy(key, decisionTimeoutParcours());
        String recipient = "tiers-" + System.nanoTime() + "@example.org";
        Dossier dossier = dossiers.save(new Dossier(UUID.randomUUID(), TENANT, "REF-" + System.nanoTime(), "PARCOURS",
                "Parcours", DossierStatus.OUVERT, Map.of("contactEmail", recipient), null, 0L, "test", Instant.now(),
                "test", Instant.now(), null, null, null));
        start(key, dossier);

        org.flowable.task.api.Task task = taskService.createTaskQuery()
                .processVariableValueEquals("dossierId", dossier.id().toString()).singleResult();
        PortalLink pending = portalLinks.findLiveByTaskId(task.getId()).getFirst();
        sendPortalInvites.sendPending();
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(emailPort, atLeastOnce()).send(eq(recipient), anyString(), body.capture());
        Matcher matcher = TOKEN_IN_LINK.matcher(body.getValue());
        assertThat(matcher.find()).as("l'invitation porte le lien portail").isTrue();
        String token = matcher.group(1);

        // l'expiration sonne : interruption validée AVANT la cible, qui échouera
        Job timer = managementService.createTimerJobQuery().processInstanceId(task.getProcessInstanceId()).singleResult();
        managementService.executeJob(managementService.moveTimerToExecutableJob(timer.getId()).getId());
        assertThat(taskService.createTaskQuery().taskId(task.getId()).singleResult())
                .as("la tâche interrompue disparaît").isNull();
        assertThat(portalLinks.findById(pending.id()).orElseThrow().status())
                .as("le lien portail est révoqué malgré l'échec à venir").isEqualTo(PortalLinkStatus.REVOKED);
        mockMvc.perform(get("/api/portal/task").header(TOKEN, token).with(ip("10.30.0.1")))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/portal/task/submit").header(TOKEN, token).with(ip("10.30.0.2"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"answers\":{\"disponible\":true,\"commentaire\":\"trop tard\"}}"))
                .andExpect(status().isNotFound());

        // la cible échoue dans son propre job : incident visible, la tâche ne réapparaît pas
        Job hop = managementService.createJobQuery().processInstanceId(task.getProcessInstanceId()).singleResult();
        assertThatThrownBy(() -> managementService.executeJob(hop.getId())).hasStackTraceContaining("avis");
        assertThat(taskService.createTaskQuery().taskId(task.getId()).singleResult())
                .as("l'échec en aval ne rouvre pas la tâche expirée").isNull();
        DossierWorkflowLink link = links.findByProcessInstanceId(TENANT, task.getProcessInstanceId()).orElseThrow();
        var visible = MAPPER.readTree(mockMvc.perform(
                        org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                                .get("/api/workflow-links/{id}/incidents", link.id()).with(admin()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(visible.size()).as("l'échec aval est un incident visible").isEqualTo(1);
        assertThat(visible.get(0).get("state").asText()).isEqualTo("RETRYING");

        // les retentes s'épuisent : lettre morte, incident relançable par l'API applicative
        int attempts = 0;
        Job retry = managementService.createTimerJobQuery().processInstanceId(task.getProcessInstanceId())
                .withException().singleResult();
        while (retry != null && attempts < 5) {
            attempts++;
            Job toRun = retry;
            assertThatThrownBy(() -> managementService.executeJob(
                    managementService.moveTimerToExecutableJob(toRun.getId()).getId())).hasStackTraceContaining("avis");
            retry = managementService.createTimerJobQuery().processInstanceId(task.getProcessInstanceId())
                    .withException().singleResult();
        }
        assertThat(attempts).as("les retentes du moteur se sont épuisées").isGreaterThanOrEqualTo(1);
        var deadLetter = MAPPER.readTree(mockMvc.perform(
                        org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                                .get("/api/workflow-links/{id}/incidents", link.id()).with(admin()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get(0);
        assertThat(deadLetter.get("state").asText()).isEqualTo("INCIDENT");
        mockMvc.perform(post("/api/workflow-links/{id}/incidents/{jobId}/retry", link.id(),
                        deadLetter.get("jobId").asText()).with(admin()).with(csrf()))
                .andExpect(status().isNoContent());
        assertThat(managementService.createJobQuery().processInstanceId(task.getProcessInstanceId()).singleResult())
                .as("le rejeu remet le job en exécution").isNotNull();
        assertThat(taskService.createTaskQuery().taskId(task.getId()).singleResult())
                .as("même rejoué, l'échec ne rouvre pas la tâche expirée").isNull();
    }

    /**
     * Relecture lot 2 — la course expiration/notification : la réponse qui arrive pendant que la cible « Notifier »
     * de l'expiration s'exécute est refusée (la tâche est fermée dans la transaction du minuteur), et l'e-mail
     * « délai dépassé » part exactement une fois.
     */
    @Test
    void anExpiredExternalTaskRefusesTheReplyRacedWithTheExpiringNotify() throws Exception {
        String key = "expirationPortailCourse" + System.nanoTime();
        deploy(key, notifyTimeoutParcours());
        String recipient = "tiers-" + System.nanoTime() + "@example.org";
        Dossier dossier = dossiers.save(new Dossier(UUID.randomUUID(), TENANT, "REF-" + System.nanoTime(), "PARCOURS",
                "Parcours", DossierStatus.OUVERT, Map.of("contactEmail", recipient), null, 0L, "test", Instant.now(),
                "test", Instant.now(), null, null, null));
        start(key, dossier);

        org.flowable.task.api.Task task = taskService.createTaskQuery()
                .processVariableValueEquals("dossierId", dossier.id().toString()).singleResult();
        PortalLink pending = portalLinks.findLiveByTaskId(task.getId()).getFirst();
        sendPortalInvites.sendPending();
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(emailPort, atLeastOnce()).send(eq(recipient), anyString(), body.capture());
        Matcher matcher = TOKEN_IN_LINK.matcher(body.getValue());
        assertThat(matcher.find()).as("l'invitation porte le lien portail").isTrue();
        String token = matcher.group(1);

        // le minuteur sonne : la tâche est fermée, la réponse tardive est refusée pendant que la notification attend
        Job timer = managementService.createTimerJobQuery().processInstanceId(task.getProcessInstanceId()).singleResult();
        managementService.executeJob(managementService.moveTimerToExecutableJob(timer.getId()).getId());
        assertThat(taskService.createTaskQuery().taskId(task.getId()).singleResult()).isNull();
        assertThat(portalLinks.findById(pending.id()).orElseThrow().status()).isEqualTo(PortalLinkStatus.REVOKED);
        mockMvc.perform(post("/api/portal/task/submit").header(TOKEN, token).with(ip("10.30.0.2"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"answers\":{\"disponible\":true,\"commentaire\":\"pendant l'envoi\"}}"))
                .andExpect(status().isNotFound());
        assertThat(sentEmails()).as("l'e-mail d'expiration n'est pas encore parti").isEmpty();

        // puis le job asynchrone envoie l'avis d'expiration : exactement un e-mail
        managementService.executeJob(managementService.createJobQuery()
                .processInstanceId(task.getProcessInstanceId()).singleResult().getId());
        assertThat(sentEmails()).singleElement().satisfies(email -> {
            assertThat(email.to()).isEqualTo(recipient);
            assertThat(email.subject()).isEqualTo("Délai dépassé");
        });
        assertThat(runtimeService.createProcessInstanceQuery().processInstanceId(task.getProcessInstanceId()).count())
                .as("le parcours finit par la cible de l'expiration").isZero();
    }

    // ---- configuration --------------------------------------------------------------------------------------------

    private static ParcoursDefinition externalTimeoutParcours() {
        return new ParcoursDefinition(statuses(), List.of(DossierStatus.OUVERT), null, List.of(
                new ParcoursDefinition.Step("avis", "Avis du tiers", ParcoursDefinition.Kind.EXTERNAL,
                        Map.of("schemaKey", "avis-externe", "portalRecipient", "dossierField:contactEmail",
                                "timeoutAfter", "PT2H", "timeoutNext", "end"),
                        null, null, null)));
    }

    /** L'expiration vise une décision sur une variable que personne ne pose : la cible échoue à l'exécution. */
    private static ParcoursDefinition decisionTimeoutParcours() {
        return new ParcoursDefinition(statuses(), List.of(DossierStatus.OUVERT), null, List.of(
                new ParcoursDefinition.Step("avis", "Avis du tiers", ParcoursDefinition.Kind.EXTERNAL,
                        Map.of("schemaKey", "avis-externe", "portalRecipient", "dossierField:contactEmail",
                                "timeoutAfter", "PT2H", "timeoutNext", "choix"), null, null, null),
                new ParcoursDefinition.Step("choix", "Choix", ParcoursDefinition.Kind.DECISION, Map.of(), null,
                        List.of(new ParcoursDefinition.Branch("avis", ParcoursDefinition.Operator.EQ, "x", "fin")), "fin"),
                new ParcoursDefinition.Step("fin", "Fin", ParcoursDefinition.Kind.SET_WORKFLOW_STATUS,
                        Map.of("targetWorkflowStatus", "VALIDE"), null, null, null)));
    }

    /** L'expiration vise une notification : l'avis de délai dépassé part vers le tiers. */
    private static ParcoursDefinition notifyTimeoutParcours() {
        return new ParcoursDefinition(statuses(), List.of(DossierStatus.OUVERT), null, List.of(
                new ParcoursDefinition.Step("avis", "Avis du tiers", ParcoursDefinition.Kind.EXTERNAL,
                        Map.of("schemaKey", "avis-externe", "portalRecipient", "dossierField:contactEmail",
                                "timeoutAfter", "PT2H", "timeoutNext", "prevenu"), null, null, null),
                new ParcoursDefinition.Step("prevenu", "Prévenir du délai", ParcoursDefinition.Kind.NOTIFY,
                        Map.of("notificationChannels", "EMAIL", "notificationTo", "dossierField:contactEmail",
                                "notificationSubject", "Délai dépassé", "notificationBody", "Le délai est dépassé."),
                        null, null, null)));
    }

    private static List<WorkflowStatusDefinition> statuses() {
        return List.of(new WorkflowStatusDefinition("OUVERT", "Ouvert", true, StatusOutcome.NONE),
                new WorkflowStatusDefinition("VALIDE", "Validé", false, StatusOutcome.COMPLETED));
    }

    private void deploy(String key, ParcoursDefinition definition) throws Exception {
        // la config porte les statuts du parcours : une étape « état du dossier » peut viser un statut défini
        String statusDefinitions = MAPPER.writeValueAsString(definition.statuses().stream()
                .map(s -> Map.of("code", s.code(), "label", s.label(), "initial", s.initial(), "outcome", s.outcome().name()))
                .toList());
        mockMvc.perform(post("/api/workflow-type-configs").with(admin()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(MAPPER.writeValueAsString(Map.of(
                                "workflowKey", key, "label", "L " + key,
                                "statusDefinitions", MAPPER.readTree(statusDefinitions),
                                "allowedDossierStatuses", List.of("OUVERT"), "observerUserIds", List.of()))))
                .andExpect(status().isCreated());
        String xml = ParcoursCompiler.compile(key, "Parcours expiration portail", definition, k -> java.util.Set.of(),
                new be.myrmacta.infrastructure.expression.JsonataConnectorRequestParser()).xml();
        mockMvc.perform(multipart("/api/workflow-bpmn-deployments")
                        .file(new MockMultipartFile("file", "p.bpmn20.xml", "application/xml",
                                xml.getBytes(StandardCharsets.UTF_8)))
                        .with(admin()).with(csrf())).andExpect(status().isCreated())
                .andDo(result -> deployments.add(MAPPER.readTree(result.getResponse().getContentAsString())
                        .get("deploymentId").asText()));
    }

    /** Démarrage par le vrai chemin applicatif : le lien dossier/processus et la variable dossierId existent. */
    private void start(String key, Dossier dossier) throws Exception {
        mockMvc.perform(post("/api/dossiers/{id}/workflows", dossier.id()).with(admin()).with(csrf())
                        .header("Idempotency-Key", "minuteurs-portail-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(MAPPER.writeValueAsString(Map.of("processDefinitionKey", key, "variables", Map.of()))))
                .andExpect(status().isCreated());
        assertThat(runtimeService.createProcessInstanceQuery()
                .variableValueEquals("dossierId", dossier.id().toString()).singleResult()).isNotNull();
    }

    private static RequestPostProcessor ip(String addr) {
        return request -> {
            request.setRemoteAddr(addr);
            return request;
        };
    }

    private static org.springframework.test.web.servlet.request.RequestPostProcessor admin() {
        return oidcLogin().idToken(token -> token.subject("admin-parcours").claim("tenant_id", TENANT))
                .authorities(new SimpleGrantedAuthority("ROLE_TENANT_ADMIN"));
    }
}
