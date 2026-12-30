package be.myrmacta.infrastructure.parcours;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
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
import be.myrmacta.support.OidcClientTestConfiguration;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.flowable.engine.ManagementService;
import org.flowable.engine.RepositoryService;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.TaskService;
import org.flowable.job.api.Job;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/**
 * Lot 2 (#315, registre §195) — rappel et expiration sur une question : le BPMN compilé passe le <b>chemin de
 * déploiement réel</b> (le {@code boundaryEvent} à {@code timeDuration} littérale n'élargit ni liste blanche ni
 * scanner), puis l'exécution sur le vrai moteur prouve : le rappel n'interrompt pas la tâche, l'expiration l'interrompt
 * et rejoint sa cible, une tâche traitée avant l'échéance ne laisse aucun minuteur, et l'échec d'envoi du rappel reste
 * un incident visible.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(OidcClientTestConfiguration.class)
class ParcoursTimerProcessIT {

    private static final tools.jackson.databind.ObjectMapper MAPPER = tools.jackson.databind.json.JsonMapper.builder().build();
    private static final String TENANT = "tenant_dev";

    /** Comme l'exemple OnboardingOrchestration : l'exécuteur asynchrone est coupé, les jobs sont pilotés par le test. */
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
    @Autowired private MockMvc mockMvc;

    @MockitoBean private SendNotificationUseCase sendNotificationUseCase;

    private final List<String> deployments = new ArrayList<>();

    /** Les e-mails réellement aboutis : une invocation qui lève n'a jamais quitté l'application. */
    private final List<be.myrmacta.domain.notification.model.NotificationEvent> delivered = new ArrayList<>();
    private java.util.function.Predicate<be.myrmacta.domain.notification.model.NotificationEvent> failingSends;

    @BeforeEach
    void reset() {
        if (dossierTypes.findByCode(TENANT, "PARCOURS").isEmpty()) {
            dossierTypes.save(new DossierType(UUID.randomUUID(), TENANT, "PARCOURS", "Parcours", "parcoursProcess", true,
                    true, List.of(), null, false, null, List.of(), List.of(), "test", "test"));
        }
        delivered.clear();
        failingSends = null;
        org.mockito.Mockito.doAnswer(invocation -> {
                    be.myrmacta.domain.notification.model.NotificationEvent event = invocation.getArgument(0);
                    if (failingSends != null && failingSends.test(event)) {
                        throw new RuntimeException("boîte du destinataire pleine");
                    }
                    delivered.add(event);
                    return List.of();
                }).when(sendNotificationUseCase).send(any(), any());
    }

    @AfterEach
    void undeploy() {
        deployments.forEach(id -> repositoryService.deleteDeployment(id, true));
        deployments.clear();
    }

    // ---- exécution ------------------------------------------------------------------------------------------------

    /**
     * Le rappel sonne sans interrompre : la tâche reste ouverte, un seul e-mail part, puis la tâche traitée termine le
     * parcours — la clôture du lien dossier/workflow suit la fin du processus, une seule fois.
     */
    @Test
    void aReminderFiresWithoutInterruptingTheTaskAndTheParcoursEnds() throws Exception {
        String key = "rappelParcours" + System.nanoTime();
        deploy(key, reminderParcours());
        Started started = start(key);

        // le minuteur du rappel est le seul job en attente : il sonne (ici, sans attendre l'échéance réelle)
        Job timer = managementService.createTimerJobQuery().processInstanceId(started.process.getId()).singleResult();
        assertThat(timer).as("le minuteur de la bordure non interrompante").isNotNull();
        managementService.executeJob(managementService.moveTimerToExecutableJob(timer.getId()).getId());

        // un seul e-mail, au destinataire du rappel ; la tâche principale est toujours ouverte
        assertThat(emails()).singleElement().satisfies(email -> {
            assertThat(email.to()).isEqualTo("participant@example.org");
            assertThat(email.subject()).isEqualTo("Pensez à répondre");
            assertThat(email.body()).isEqualTo("Merci de compléter le dossier.");
        });
        assertThat(taskService.createTaskQuery().processInstanceId(started.process.getId()).count())
                .as("la tâche reste ouverte après le rappel").isEqualTo(1);

        // la tâche traitée termine le parcours : le lien se clôt une seule fois, aucun e-mail de plus
        taskService.complete(currentTaskId(started.process.getId()));
        assertThat(runtimeService.createProcessInstanceQuery().processInstanceId(started.process.getId()).count())
                .as("le parcours finit quand la tâche et la branche du rappel sont finies").isZero();
        DossierWorkflowLink link = links.findByProcessInstanceId(TENANT, started.process.getId()).orElseThrow();
        assertThat(link.isTerminated()).as("le lien dossier/workflow se clôt à la fin du processus").isTrue();
        assertThat(emails()).as("aucun e-mail de plus après la fin").hasSize(1);
    }

    /**
     * L'expiration interrompt : la tâche disparaît dans la transaction du minuteur, puis la suite part dans SON
     * PROPRE job asynchrone (relecture lot 2) et rejoint timeoutNext : le parcours finit.
     */
    @Test
    void anExpirationInterruptsTheTaskAndFlowsToItsTarget() throws Exception {
        String key = "expirationParcours" + System.nanoTime();
        deploy(key, expirationParcours());
        Started started = start(key);

        assertThat(taskService.createTaskQuery().processInstanceId(started.process.getId()).count()).isEqualTo(1);
        Job timer = managementService.createTimerJobQuery().processInstanceId(started.process.getId()).singleResult();
        assertThat(timer).isNotNull();
        managementService.executeJob(managementService.moveTimerToExecutableJob(timer.getId()).getId());

        assertThat(taskService.createTaskQuery().processInstanceId(started.process.getId()).count())
                .as("la tâche interrompue disparaît").isZero();
        // relecture lot 2 : la cible n'a pas encore tourné — un seul job asynchrone attend, aucun e-mail parti
        assertThat(emails()).as("la cible n'a pas encore tourné").isEmpty();
        Job hop = managementService.createJobQuery().processInstanceId(started.process.getId()).singleResult();
        assertThat(hop).as("le saut asynchrone de l'expiration").isNotNull();
        managementService.executeJob(hop.getId());

        // la cible de l'expiration est une étape « Notifier » : le flux y arrive
        assertThat(emails()).hasSize(1);
        assertThat(runtimeService.createProcessInstanceQuery().processInstanceId(started.process.getId()).count())
                .as("le parcours finit par la cible de l'expiration").isZero();
        assertThat(links.findByProcessInstanceId(TENANT, started.process.getId()).orElseThrow().isTerminated()).isTrue();
    }

    /**
     * Relecture lot 2 (bloquant) — un échec en aval de l'expiration ne l'annule plus : l'interruption est validée dans
     * la transaction du minuteur (la tâche ne réapparaît pas), l'échec devient un incident visible, épuise ses
     * retentes jusqu'à la lettre morte, puis se rejoue par l'API applicative.
     */
    @Test
    void aDownstreamFailureAfterTheExpirationNeverReopensTheExpiredTask() throws Exception {
        String key = "expirationEchecAval" + System.nanoTime();
        deploy(key, decisionTimeoutParcours());
        Started started = start(key);

        Job timer = managementService.createTimerJobQuery().processInstanceId(started.process.getId()).singleResult();
        managementService.executeJob(managementService.moveTimerToExecutableJob(timer.getId()).getId());
        assertThat(taskService.createTaskQuery().processInstanceId(started.process.getId()).count())
                .as("l'interruption est validée").isZero();

        // la cible est une décision sur une variable jamais posée : le saut asynchrone échoue dans SON job
        Job hop = managementService.createJobQuery().processInstanceId(started.process.getId()).singleResult();
        assertThatThrownBy(() -> managementService.executeJob(hop.getId())).hasStackTraceContaining("avis");

        // la tâche ne réapparaît pas, le processus attend : l'échec aval n'a rien annulé
        assertThat(taskService.createTaskQuery().processInstanceId(started.process.getId()).count())
                .as("l'échec en aval ne rouvre pas la tâche expirée").isZero();
        DossierWorkflowLink link = links.findByProcessInstanceId(TENANT, started.process.getId()).orElseThrow();
        assertThat(incidents(link).size()).as("l'échec aval est un incident visible").isEqualTo(1);
        assertThat(incidents(link).get(0).get("state").asText()).isEqualTo("RETRYING");

        // les retentes du moteur s'épuisent : lettre morte, incident relançable par l'API applicative
        int attempts = 0;
        Job pending = managementService.createTimerJobQuery().processInstanceId(started.process.getId())
                .withException().singleResult();
        while (pending != null && attempts < 5) {
            attempts++;
            Job toRun = pending;
            assertThatThrownBy(() -> managementService.executeJob(
                    managementService.moveTimerToExecutableJob(toRun.getId()).getId()))
                    .hasStackTraceContaining("avis");
            pending = managementService.createTimerJobQuery().processInstanceId(started.process.getId())
                    .withException().singleResult();
        }
        assertThat(attempts).as("les retentes du moteur se sont épuisées").isGreaterThanOrEqualTo(1);
        var deadLetter = incidents(link).get(0);
        assertThat(deadLetter.get("state").asText()).isEqualTo("INCIDENT");
        String jobId = deadLetter.get("jobId").asText();
        mockMvc.perform(MockMvcRequestBuilders
                        .post("/api/workflow-links/{id}/incidents/{jobId}/retry", link.id(), jobId).with(admin()).with(csrf()))
                .andExpect(status().isNoContent());
        Job replayed = managementService.createJobQuery().processInstanceId(started.process.getId()).singleResult();
        assertThat(replayed).as("le rejeu remet le job en exécution").isNotNull();
        assertThatThrownBy(() -> managementService.executeJob(replayed.getId()))
                .as("le rejeu retente la cible (toujours en échec : la variable manque toujours)")
                .hasStackTraceContaining("avis");
        assertThat(taskService.createTaskQuery().processInstanceId(started.process.getId()).count())
                .as("même rejoué, l'échec ne rouvre pas la tâche expirée").isZero();
    }

    /** « end » avec clôture : l'expiration clôt le dossier quand le parcours le demande (relecture lot 2). */
    @Test
    void anExpiredParcoursClosesTheDossierWhenTimeoutNextIsTheEndWithClosure() throws Exception {
        String key = "expirationCloture" + System.nanoTime();
        deploy(key, closingTimeoutParcours());
        Started started = start(key);

        Job timer = managementService.createTimerJobQuery().processInstanceId(started.process.getId()).singleResult();
        managementService.executeJob(managementService.moveTimerToExecutableJob(timer.getId()).getId());
        assertThat(taskService.createTaskQuery().processInstanceId(started.process.getId()).count())
                .as("la tâche interrompue disparaît").isZero();
        managementService.executeJob(managementService.createJobQuery()
                .processInstanceId(started.process.getId()).singleResult().getId());

        assertThat(runtimeService.createProcessInstanceQuery().processInstanceId(started.process.getId()).count())
                .as("le parcours finit par l'expiration").isZero();
        assertThat(links.findByProcessInstanceId(TENANT, started.process.getId()).orElseThrow().isTerminated()).isTrue();
        assertThat(dossiers.findById(started.dossier.id()).orElseThrow().status())
                .as("« end » clôt le dossier, pour l'expiration comme pour toute arête")
                .isEqualTo(DossierStatus.CLOTURE);
    }

    /**
     * Relecture lot 2 (M2) — le rappel sans objet ni corps envoie ses textes LITTÉRAUX par défaut : des variables de
     * process portant les noms que la brique « Notifier » lit en repli (notificationSubject, notificationBody,
     * notificationUserId, notificationPayload) ne fournissent ni l'objet ni le corps.
     */
    @Test
    void aReminderWithoutTextsSendsTheDefaultLiteralsNotTheProcessVariables() throws Exception {
        String key = "rappelDefaut" + System.nanoTime();
        deploy(key, reminderParcoursWithoutTexts());
        Started started = start(key);

        runtimeService.setVariables(started.process.getId(), Map.of(
                "notificationSubject", "Objet detourne par la variable",
                "notificationBody", "Corps detourne par la variable",
                "notificationUserId", "utilisateur-detourne",
                "notificationPayload", Map.of("sensible", "valeur-detournee")));

        Job timer = managementService.createTimerJobQuery().processInstanceId(started.process.getId()).singleResult();
        managementService.executeJob(managementService.moveTimerToExecutableJob(timer.getId()).getId());

        assertThat(emails()).singleElement().satisfies(email -> {
            assertThat(email.to()).isEqualTo("participant@example.org");
            assertThat(email.subject()).as("l'objet littéral par défaut, jamais la variable")
                    .isEqualTo("Rappel : Votre avis");
            assertThat(email.body()).as("le corps littéral par défaut, jamais la variable")
                    .isEqualTo("Une réponse à l'étape « Votre avis » est attendue.");
        });
        assertThat(taskService.createTaskQuery().processInstanceId(started.process.getId()).count())
                .as("la tâche reste ouverte après le rappel").isEqualTo(1);
    }

    /** Une tâche traitée avant l'échéance n'a plus aucun minuteur : le parcours finit, rien ne sonne après coup. */
    @Test
    void aTaskCompletedBeforeTheDeadlineLeavesNoTimerBehind() throws Exception {
        String key = "avantEcheance" + System.nanoTime();
        deploy(key, reminderAndExpirationParcours());
        Started started = start(key);

        assertThat(managementService.createTimerJobQuery().processInstanceId(started.process.getId()).count())
                .as("deux minuteurs armés : rappel et expiration").isEqualTo(2);
        taskService.complete(currentTaskId(started.process.getId()));

        assertThat(managementService.createTimerJobQuery().processInstanceId(started.process.getId()).count())
                .as("aucun minuteur restant après le traitement de la tâche").isZero();
        assertThat(managementService.createJobQuery().processInstanceId(started.process.getId()).count()).isZero();
        assertThat(runtimeService.createProcessInstanceQuery().processInstanceId(started.process.getId()).count())
                .as("le parcours finit").isZero();
        assertThat(emails()).as("rien ne sonne après coup").isEmpty();
        assertThat(links.findByProcessInstanceId(TENANT, started.process.getId()).orElseThrow().isTerminated()).isTrue();
    }

    /**
     * Réserve du 30/12 — l'échec d'envoi du rappel est un incident visible (état RETRYING, message réservé aux
     * administrateurs) et la retente du moteur envoie l'e-mail <b>une seule fois</b> : la bordure ne s'étant pas
     * persistée (une seule transaction : déclenchement + envoi, annulée ensemble), chaque tentative repart de zéro.
     */
    @Test
    void aReminderSendFailureIsAVisibleIncidentAndTheEngineRetrySendsItOnce() throws Exception {
        String key = "rappelEchoue" + System.nanoTime();
        deploy(key, reminderParcours());
        Started started = start(key);

        // seul l'e-mail du rappel échoue : les autres notifications (suivi BROWSER) continuent de passer
        failingSends = event -> event.channels().contains(
                be.myrmacta.domain.notification.model.NotificationChannel.EMAIL)
                && "participant@example.org".equals(event.to());
        Job timer = managementService.createTimerJobQuery().processInstanceId(started.process.getId()).singleResult();
        assertThatThrownBy(() -> managementService.executeJob(
                managementService.moveTimerToExecutableJob(timer.getId()).getId()))
                .hasStackTraceContaining("boîte du destinataire pleine");

        // l'échec est visible par la vraie interface : job avec exception, en attente de retente
        DossierWorkflowLink link = links.findByProcessInstanceId(TENANT, started.process.getId()).orElseThrow();
        var found = MAPPER.readTree(mockMvc.perform(
                        org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                                .get("/api/workflow-links/{id}/incidents", link.id()).with(admin()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(found.size()).as("l'échec d'envoi est un incident visible").isEqualTo(1);
        assertThat(found.get(0).get("state").asText()).isEqualTo("RETRYING");
        // l'incident pointe la bordure du rappel : l'envoi n'ayant jamais persisté, le job resté en échec est le minuteur
        assertThat(found.get(0).get("activityId").asText()).isEqualTo("questionReminder");
        assertThat(found.get(0).get("message").asText()).contains("boîte du destinataire pleine");

        // la retente du moteur (ici déclenchée comme le ferait l'exécuteur asynchrone) : l'e-mail part une fois
        Job retried = managementService.createTimerJobQuery().processInstanceId(started.process.getId())
                .withException().singleResult();
        assertThat(retried).as("le job reporté porte son exception").isNotNull();
        failingSends = null;
        managementService.executeJob(managementService.moveTimerToExecutableJob(retried.getId()).getId());
        assertThat(emails()).as("une seule tentative réussie = un seul e-mail").hasSize(1);
        assertThat(managementService.createTimerJobQuery().processInstanceId(started.process.getId()).count())
                .as("plus aucun job en attente").isZero();

        // l'incident disparaît de la liste et la tâche principale reste traitable : le parcours finit
        assertThat(MAPPER.readTree(mockMvc.perform(
                        org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                                .get("/api/workflow-links/{id}/incidents", link.id()).with(admin()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).size()).isZero();
        taskService.complete(currentTaskId(started.process.getId()));
        assertThat(runtimeService.createProcessInstanceQuery().processInstanceId(started.process.getId()).count())
                .as("le parcours finit après le rappel retenté").isZero();
        assertThat(links.findByProcessInstanceId(TENANT, started.process.getId()).orElseThrow().isTerminated()).isTrue();
    }

    /**
     * Réserve du 30/12, tranchée par ce test — l'échec d'envoi du rappel ne bloque pas la fin du parcours : le
     * déclenchement de la bordure et l'envoi forment une seule transaction, l'échec l'annule en entier, donc le jeton
     * du rappel ne s'installe jamais. La tâche principale reste traitable, le processus et le lien se ferment ; le job
     * en échec est alors supprimé avec l'instance (la trace de l'échec ne survit pas à la fin, elle reste dans
     * l'historique et les journaux du moteur).
     */
    @Test
    void aReminderSendFailureDoesNotBlockTheParcoursEnd() throws Exception {
        String key = "rappelBloque" + System.nanoTime();
        deploy(key, reminderParcours());
        Started started = start(key);

        failingSends = event -> event.channels().contains(
                be.myrmacta.domain.notification.model.NotificationChannel.EMAIL)
                && "participant@example.org".equals(event.to());
        Job timer = managementService.createTimerJobQuery().processInstanceId(started.process.getId()).singleResult();
        assertThatThrownBy(() -> managementService.executeJob(
                managementService.moveTimerToExecutableJob(timer.getId()).getId()))
                .hasStackTraceContaining("boîte du destinataire pleine");

        // la tâche principale reste traitable : le parcours finit et le lien se clôt malgré l'échec du rappel
        taskService.complete(currentTaskId(started.process.getId()));
        assertThat(runtimeService.createProcessInstanceQuery().processInstanceId(started.process.getId()).count())
                .as("l'échec du rappel ne bloque pas la fin du parcours").isZero();
        assertThat(links.findByProcessInstanceId(TENANT, started.process.getId()).orElseThrow().isTerminated())
                .as("le lien se clôt : le workflow suivant peut démarrer").isTrue();
        assertThat(managementService.createTimerJobQuery().processInstanceId(started.process.getId()).count())
                .as("le job en échec part avec l'instance : il ne peut plus sonner pour rien").isZero();
    }

    /** Une nouvelle version compilée du parcours ne touche pas les instances en cours : la vôtre garde sa définition. */
    @Test
    void aNewVersionOfTheParcoursDoesNotTouchItsRunningInstances() throws Exception {
        String key = "republication" + System.nanoTime();
        deploy(key, reminderParcours());
        Started started = start(key);
        String firstDefinition = started.process.getProcessDefinitionId();

        // une seconde version du même parcours est déposée pendant que l'instance tourne
        String xml = ParcoursCompiler.compile(key, "Parcours minuteurs v2", expirationParcours(),
                k -> java.util.Set.of(), new be.myrmacta.infrastructure.expression.JsonataConnectorRequestParser()).xml();
        deployments.add(repositoryService.createDeployment().addString("p-v2.bpmn20.xml", xml)
                .tenantId(TENANT).deploy().getId());

        assertThat(runtimeService.createProcessInstanceQuery().processInstanceId(started.process.getId())
                .singleResult().getProcessDefinitionId())
                .as("l'instance en cours garde la définition sur laquelle elle a démarré").isEqualTo(firstDefinition);
        assertThat(repositoryService.createProcessDefinitionQuery().processDefinitionKey(key).count())
                .as("la nouvelle version existe bien à côté").isEqualTo(2);

        // l'instance se termine sur sa définition d'origine : la tâche est traitée, le parcours finit
        taskService.complete(currentTaskId(started.process.getId()));
        assertThat(runtimeService.createProcessInstanceQuery().processInstanceId(started.process.getId()).count())
                .as("l'instance démarrée avant la nouvelle version finit normalement").isZero();
    }

    /** Les e-mails envoyés (canal EMAIL) : les notifications BROWSER de suivi de workflow ne comptent pas. */
    private List<be.myrmacta.domain.notification.model.NotificationEvent> emails() {
        return delivered.stream()
                .filter(e -> e.channels().contains(be.myrmacta.domain.notification.model.NotificationChannel.EMAIL))
                .toList();
    }

    /** Les incidents du lien, lus par la vraie interface (administrateur). */
    private tools.jackson.databind.JsonNode incidents(DossierWorkflowLink link) throws Exception {
        return MAPPER.readTree(mockMvc.perform(MockMvcRequestBuilders
                        .get("/api/workflow-links/{id}/incidents", link.id()).with(admin()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    // ---- configuration --------------------------------------------------------------------------------------------

    private record Started(Dossier dossier, org.flowable.engine.runtime.ProcessInstance process) {}

    private static ParcoursDefinition reminderParcours() {
        return new ParcoursDefinition(statuses(), List.of(DossierStatus.OUVERT), null, List.of(
                new ParcoursDefinition.Step("question", "Votre avis", ParcoursDefinition.Kind.QUESTION,
                        Map.of("schemaKey", "avis", "reminderAfter", "PT1H", "reminderTo", "participant@example.org",
                                "reminderSubject", "Pensez à répondre", "reminderBody", "Merci de compléter le dossier."),
                        null, null, null)));
    }

    private static ParcoursDefinition expirationParcours() {
        return new ParcoursDefinition(statuses(), List.of(DossierStatus.OUVERT), null, List.of(
                new ParcoursDefinition.Step("question", "Votre avis", ParcoursDefinition.Kind.QUESTION,
                        Map.of("schemaKey", "avis", "timeoutAfter", "P1D", "timeoutNext", "relance"), null, null, null),
                new ParcoursDefinition.Step("relance", "Relancer par e-mail", ParcoursDefinition.Kind.NOTIFY,
                        Map.of("notificationChannels", "EMAIL", "notificationTo", "participant@example.org"),
                        null, null, null)));
    }

    private static ParcoursDefinition reminderAndExpirationParcours() {
        return new ParcoursDefinition(statuses(), List.of(DossierStatus.OUVERT), null, List.of(
                new ParcoursDefinition.Step("question", "Votre avis", ParcoursDefinition.Kind.QUESTION,
                        Map.of("schemaKey", "avis", "reminderAfter", "PT1H", "reminderTo", "participant@example.org",
                                "timeoutAfter", "P2D", "timeoutNext", "end"), null, null, null)));
    }

    /** Rappel sans objet ni corps : le BPMN compilé porte les textes littéraux par défaut (relecture M2). */
    private static ParcoursDefinition reminderParcoursWithoutTexts() {
        return new ParcoursDefinition(statuses(), List.of(DossierStatus.OUVERT), null, List.of(
                new ParcoursDefinition.Step("question", "Votre avis", ParcoursDefinition.Kind.QUESTION,
                        Map.of("schemaKey", "avis", "reminderAfter", "PT1H", "reminderTo", "participant@example.org"),
                        null, null, null)));
    }

    /** L'expiration vise une décision sur une variable que personne ne pose : la cible échoue à l'exécution. */
    private static ParcoursDefinition decisionTimeoutParcours() {
        return new ParcoursDefinition(statuses(), List.of(DossierStatus.OUVERT), null, List.of(
                new ParcoursDefinition.Step("question", "Votre avis", ParcoursDefinition.Kind.QUESTION,
                        Map.of("schemaKey", "avis", "timeoutAfter", "PT1H", "timeoutNext", "choix"), null, null, null),
                new ParcoursDefinition.Step("choix", "Choix", ParcoursDefinition.Kind.DECISION, Map.of(), null,
                        List.of(new ParcoursDefinition.Branch("avis", ParcoursDefinition.Operator.EQ, "x", "fin")), "fin"),
                new ParcoursDefinition.Step("fin", "Fin", ParcoursDefinition.Kind.SET_WORKFLOW_STATUS,
                        Map.of("targetWorkflowStatus", "VALIDE"), null, null, null)));
    }

    /** L'expiration vise « end » et le parcours demande la clôture du dossier à la fin. */
    private static ParcoursDefinition closingTimeoutParcours() {
        var base = new ParcoursDefinition(statuses(), List.of(DossierStatus.OUVERT), null, List.of(
                new ParcoursDefinition.Step("question", "Votre avis", ParcoursDefinition.Kind.QUESTION,
                        Map.of("schemaKey", "avis", "timeoutAfter", "PT1H", "timeoutNext", "end"), null, null, null)));
        return new ParcoursDefinition(base.statuses(), base.allowedDossierStatuses(), null, base.steps(), null, true);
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
        String xml = ParcoursCompiler.compile(key, "Parcours minuteurs", definition, k -> java.util.Set.of(),
                new be.myrmacta.infrastructure.expression.JsonataConnectorRequestParser()).xml();
        mockMvc.perform(multipart("/api/workflow-bpmn-deployments")
                .file(new MockMultipartFile("file", "p.bpmn20.xml", "application/xml", xml.getBytes(StandardCharsets.UTF_8)))
                .with(admin()).with(csrf())).andExpect(status().isCreated())
                .andDo(result -> deployments.add(MAPPER.readTree(result.getResponse().getContentAsString())
                        .get("deploymentId").asText()));
    }

    /** Démarrage par le vrai chemin applicatif : le lien dossier/processus existe et porte l'identifiant du processus. */
    private Started start(String key) throws Exception {
        Dossier dossier = dossiers.save(new Dossier(UUID.randomUUID(), TENANT, "REF-" + System.nanoTime(), "PARCOURS",
                "Parcours", DossierStatus.OUVERT, Map.of(), null, 0L, "test", Instant.now(), "test", Instant.now(), null, null, null));
        mockMvc.perform(post("/api/dossiers/{id}/workflows", dossier.id()).with(admin()).with(csrf())
                        .header("Idempotency-Key", "minuteurs-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(MAPPER.writeValueAsString(Map.of("processDefinitionKey", key, "variables", Map.of()))))
                .andExpect(status().isCreated());
        org.flowable.engine.runtime.ProcessInstance process = runtimeService.createProcessInstanceQuery()
                .variableValueEquals("dossierId", dossier.id().toString()).singleResult();
        assertThat(process).isNotNull();
        return new Started(dossier, process);
    }

    private String currentTaskId(String processInstanceId) {
        return taskService.createTaskQuery().processInstanceId(processInstanceId).singleResult().getId();
    }

    private static org.springframework.test.web.servlet.request.RequestPostProcessor admin() {
        return oidcLogin().idToken(token -> token.subject("admin-parcours").claim("tenant_id", TENANT))
                .authorities(new SimpleGrantedAuthority("ROLE_TENANT_ADMIN"));
    }
}
