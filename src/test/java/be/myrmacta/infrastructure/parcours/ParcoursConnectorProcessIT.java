package be.myrmacta.infrastructure.parcours;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import be.myrmacta.domain.connector.contract.ConnectorOperation;
import be.myrmacta.domain.connector.contract.ConnectorOperation.BodySpec;
import be.myrmacta.domain.connector.contract.ContractDigest;
import be.myrmacta.domain.connector.contract.ContractDraft;
import be.myrmacta.domain.connector.model.ConnectorInstanceData;
import be.myrmacta.domain.connector.port.out.ConnectorContractRepository;
import be.myrmacta.domain.connector.port.out.ConnectorInstanceRepository;
import be.myrmacta.domain.dossier.model.Dossier;
import be.myrmacta.domain.dossier.model.DossierStatus;
import be.myrmacta.domain.dossier.model.DossierWorkflowLink;
import be.myrmacta.domain.dossier.model.FieldDefinition;
import be.myrmacta.domain.dossier.model.FieldType;
import be.myrmacta.domain.dossier.port.out.DossierRepository;
import be.myrmacta.domain.dossier.port.out.DossierTypeRepository;
import be.myrmacta.domain.dossier.port.out.DossierWorkflowLinkRepository;
import be.myrmacta.domain.dossier.model.DossierType;
import be.myrmacta.domain.parcours.ParcoursCompiler;
import be.myrmacta.domain.parcours.model.CompiledParcours;
import be.myrmacta.domain.parcours.model.ParcoursDefinition;
import be.myrmacta.domain.workflow.model.StatusOutcome;
import be.myrmacta.domain.workflow.model.WorkflowStatusDefinition;
import be.myrmacta.support.OidcClientTestConfiguration;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.flowable.engine.ManagementService;
import org.flowable.engine.RepositoryService;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.runtime.ProcessInstance;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.flowable.job.api.Job;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;

/**
 * TODO §88/#315 (D-PARCOURS-HTTP) — un parcours dont l'étape CONNECTOR porte une opération du contrat et une requête
 * construite : le BPMN compilé passe le <b>chemin de déploiement réel</b> (parseur, liste blanche, vérification de
 * l'opération au contrat actif de l'instance), puis l'exécution sur le vrai moteur envoie la requête au faux service
 * local, et les sorties se mappent par l'étape « Renseigner des champs » ({@code connectorResult.json}). Un parcours est
 * refusé là où le BPMN équivalent l'est (opération absente du contrat).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(OidcClientTestConfiguration.class)
class ParcoursConnectorProcessIT {

    private static final tools.jackson.databind.ObjectMapper MAPPER = tools.jackson.databind.json.JsonMapper.builder().build();
    private static final String TENANT = "tenant_dev";
    private static final FakeService SERVICE = new FakeService();

    /** Comme l'exemple OnboardingOrchestration : l'exécuteur asynchrone est coupé, les jobs sont pilotés par le test. */
    @DynamicPropertySource
    static void jobs(DynamicPropertyRegistry registry) {
        registry.add("flowable.async-executor-activate", () -> "false");
    }

    @Autowired private RepositoryService repositoryService;
    @Autowired private ManagementService managementService;
    @Autowired private RuntimeService runtimeService;
    @Autowired private org.flowable.engine.TaskService taskService;
    @Autowired private ConnectorInstanceRepository instances;
    @Autowired private ConnectorContractRepository contracts;
    @Autowired private DossierRepository dossiers;
    @Autowired private DossierTypeRepository dossierTypes;
    @Autowired private DossierWorkflowLinkRepository links;
    @Autowired private MockMvc mockMvc;

    private final List<String> deployments = new ArrayList<>();
    private final List<String> publishedKeys = new ArrayList<>();

    @BeforeAll
    static void startService() throws IOException {
        SERVICE.start();
    }

    @AfterAll
    static void stopService() {
        SERVICE.stop();
    }

    @BeforeEach
    void reset() {
        SERVICE.reset();
        if (dossierTypes.findByCode(TENANT, "PARCOURS").isEmpty()) {
            // fieldMappingTask n'écrit que des champs déclarés (revue D3b B4) : « score » doit exister sur le type.
            dossierTypes.save(new DossierType(UUID.randomUUID(), TENANT, "PARCOURS", "Parcours", "parcoursProcess", true,
                    true, List.of(new FieldDefinition("score", "Score", FieldType.STRING, false, null, null, null, false)),
                    null, false, null, List.of(), List.of(), "test", "test"));
        }
    }

    @AfterEach
    void undeploy() {
        deployments.forEach(id -> repositoryService.deleteDeployment(id, true));
        deployments.clear();
        publishedKeys.forEach(key -> repositoryService.createProcessDefinitionQuery().processDefinitionKey(key).list()
                .forEach(definition -> repositoryService.deleteDeployment(definition.getDeploymentId(), true)));
        publishedKeys.clear();
    }

    @Test
    void theCompiledParcoursDeploysThroughTheRealPathAndTheOperationSendsTheRequest() throws Exception {
        UUID instance = instance();
        CompiledParcours compiled = ParcoursCompiler.compile("parcoursContract", "Parcours contrat",
                parcours(instance, "createUser"), key -> java.util.Set.of(), new be.myrmacta.infrastructure.expression.JsonataConnectorRequestParser());
        workflowConfig("parcoursContract");

        mockMvc.perform(multipart("/api/workflow-bpmn-deployments")
                .file(new MockMultipartFile("file", "p.bpmn20.xml", "application/xml",
                        compiled.xml().getBytes(StandardCharsets.UTF_8)))
                .with(admin()).with(csrf())).andExpect(status().isCreated())
                .andDo(result -> deployments.add(MAPPER.readTree(result.getResponse().getContentAsString())
                        .get("deploymentId").asText()));

        Dossier dossier = run("parcoursContract");

        assertThat(SERVICE.received()).singleElement().satisfies(request -> {
            assertThat(request.line()).isEqualTo("POST /api/users");
            assertThat(request.body()).isEqualTo("{\"name\":\"Ada\"}");
        });
        // Sorties de l'étape HTTP : mappées par l'étape « Renseigner des champs » (connectorResult.json).
        assertThat(dossiers.findById(dossier.id()).orElseThrow().fields()).containsEntry("score", "u-1");
    }

    @Test
    void theCompiledParcoursIsRefusedWhereTheEquivalentBpmnIs_anOperationMissingFromTheContract() throws Exception {
        UUID instance = instance();
        String key = "parcoursUnknown" + System.nanoTime();
        CompiledParcours compiled = ParcoursCompiler.compile(key, "Inconnu",
                parcours(instance, "dropTable"), k -> java.util.Set.of(), new be.myrmacta.infrastructure.expression.JsonataConnectorRequestParser());
        workflowConfig(key);

        mockMvc.perform(multipart("/api/workflow-bpmn-deployments")
                .file(new MockMultipartFile("file", "p.bpmn20.xml", "application/xml",
                        compiled.xml().getBytes(StandardCharsets.UTF_8)))
                .with(admin()).with(csrf()))
                .andExpect(status().is4xxClientError())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("dropTable")));
        assertThat(SERVICE.received()).isEmpty();
    }

    @Test
    void theCompiledParcoursIsRefusedWhereTheEquivalentBpmnIs_anInternalUrlIsRefusedByTheSsrfGuard() throws Exception {
        // 169.254.169.254 (métadonnées du cloud, link-local) : refusé par la garde SSRF dans tout l'environnement,
        // là où la boucle locale est permise en environnement local de test.
        UUID instance = instanceWithoutBaseUrl();
        String request = "{'url': 'https://169.254.169.254/latest/meta-data', 'method': 'GET'}";
        String key = "parcoursSsrf" + System.nanoTime();
        deployThroughApi(key, ParcoursCompiler.compile(key, "Interne",
                parcoursRequest(instance, request), k -> java.util.Set.of(), new be.myrmacta.infrastructure.expression.JsonataConnectorRequestParser()).xml());

        // Le BPMN équivalent, écrit à la main, passe le même déploiement et échoue de la même façon à l'exécution.
        String bpmnKey = "parcoursSsrfBpmn" + System.nanoTime();
        deployThroughApi(bpmnKey, handWrittenBpmn(bpmnKey, instance, request));

        assertThatThrownBy(() -> run(key)).hasStackTraceContaining("not allowed");
        assertThatThrownBy(() -> run(bpmnKey)).hasStackTraceContaining("not allowed");
        assertThat(SERVICE.received()).isEmpty();
    }

    @Test
    void aRequestThatTriesToEscapeTheBaseUrlIsRefused() throws Exception {
        UUID instance = instanceWithBaseUrlNoContract();
        List<String[]> cases = List.of(
                new String[] {"{'url': 'https://example.com/api/users', 'method': 'GET'}",
                        "url is not accepted when the connector has a baseUrl"},
                new String[] {"{'path': '/../escape', 'method': 'GET'}", "path must not contain . or .. segments"},
                new String[] {"{'path': '/users/{id}', 'pathParams': {'id': '..'}, 'method': 'GET'}",
                        "pathParams.id must not be empty, . or .."});
        for (String[] c : cases) {
            String key = "parcoursEscape" + System.nanoTime();
            deployThroughApi(key, ParcoursCompiler.compile(key, "Évasion",
                    parcoursRequest(instance, c[0]), k -> java.util.Set.of(), new be.myrmacta.infrastructure.expression.JsonataConnectorRequestParser()).xml());
            assertThatThrownBy(() -> run(key))
                    .as("refusé : %s", c[0])
                    .hasStackTraceContaining(c[1]);
            assertThat(SERVICE.received()).as("aucune requête ne part : %s", c[0]).isEmpty();
        }
    }

    /**
     * Revue de sécurité #315 (B4) — le parcours passe par le <b>vrai chemin de mise en service</b>, pas seulement par le
     * point d'accès BPMN : enregistrement, compilation par le cas d'usage (brouillon BPMN déposé), publication réelle
     * par l'écran « Brouillons à publier », puis exécution sur le vrai moteur : un seul POST, sorties mappées.
     */
    @Test
    void theParcoursIsCompiledByTheUseCaseThenReallyPublishedAndRuns() throws Exception {
        UUID instance = instance();
        String key = "parcoursPublish" + System.nanoTime();

        mockMvc.perform(put("/api/parcours/" + key).with(admin()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(MAPPER.writeValueAsString(Map.of("label", "Parcours", "definition", parcours(instance, "createUser")))))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/parcours/" + key + "/compile").with(admin()).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("appel")));

        // Publication réelle : l'horodatage du brouillon est relu comme l'écran le fait.
        String drafts = mockMvc.perform(get("/api/admin/drafts").with(admin())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String updatedAt = java.util.stream.StreamSupport.stream(MAPPER.readTree(drafts).spliterator(), false)
                .filter(d -> key.equals(d.get("key").asText()) && "BPMN".equals(d.get("type").asText()))
                .findFirst().orElseThrow().get("updatedAt").asText();
        mockMvc.perform(post("/api/admin/drafts/BPMN/" + key + "/publish").with(admin()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedUpdatedAt\":\"%s\"}".formatted(updatedAt)))
                .andExpect(status().isOk());
        publishedKeys.add(key);

        Dossier dossier = run(key);
        assertThat(SERVICE.received()).singleElement().satisfies(request ->
                assertThat(request.line()).isEqualTo("POST /api/users"));
        assertThat(dossiers.findById(dossier.id()).orElseThrow().fields()).containsEntry("score", "u-1");
    }

    // ---- configuration -------------------------------------------------------------------------------------------

    /**
     * Revue de sécurité #315 (H2) — rejeu d'un POST prouvé (trois complétions = trois POST) : l'appel est asynchrone
     * et l'activité qui le suit directement aussi. Un échec en aval (ici un champ non déclaré sur le type de dossier)
     * échoue dans <b>son propre</b> job : un seul POST est reçu, la retente du job échouant ne rejoue jamais l'appel,
     * et l'incident est visible dans l'administration.
     */
    @Test
    void aDownstreamFailureIsAnIncidentAndNeverReplaysThePost() throws Exception {
        UUID instance = instance();
        List<WorkflowStatusDefinition> statuses = List.of(
                new WorkflowStatusDefinition("OUVERT", "Ouvert", true, StatusOutcome.NONE));
        List<ParcoursDefinition.Step> steps = List.of(
                new ParcoursDefinition.Step("appel", "Appeler l'annuaire", ParcoursDefinition.Kind.CONNECTOR,
                        Map.of("connectorInstanceId", instance.toString(), "connectorOperation", "createUser",
                                "connectorRequest", "{'body': {'name': 'Ada'}}"), "copie", null, null),
                // « inconnu » n'est pas un champ du type PARCOURS : le mapping échoue à l'exécution
                new ParcoursDefinition.Step("copie", "Copier l'identifiant", ParcoursDefinition.Kind.MAP_FIELDS,
                        Map.of("fieldMapping", "inconnu = connectorResult.json.id"), null, null, null));
        ParcoursDefinition def = new ParcoursDefinition(statuses, List.of(DossierStatus.OUVERT), null, steps);
        String key = "parcoursRejeu" + System.nanoTime();
        deployThroughApi(key, ParcoursCompiler.compile(key, "Rejeu", def, k -> java.util.Set.of(),
                new be.myrmacta.infrastructure.expression.JsonataConnectorRequestParser()).xml());
        Dossier dossier = dossiers.save(new Dossier(UUID.randomUUID(), TENANT, "REF-" + System.nanoTime(), "PARCOURS",
                "Parcours", DossierStatus.OUVERT, Map.of(), null, 0L, "test", Instant.now(), "test", Instant.now(), null, null, null));
        // Démarrage par le vrai chemin applicatif : le lien dossier-processus rattache l'incident au dossier.
        mockMvc.perform(post("/api/dossiers/{id}/workflows", dossier.id()).with(admin()).with(csrf())
                        .header("Idempotency-Key", "rejeu-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(MAPPER.writeValueAsString(Map.of("processDefinitionKey", key, "variables", Map.of()))))
                .andExpect(status().isCreated());
        org.flowable.engine.runtime.ProcessInstance process = runtimeService.createProcessInstanceQuery()
                .variableValueEquals("dossierId", dossier.id().toString()).singleResult();

        // Job de l'appel : un seul POST, validé dans sa propre transaction.
        List<Job> jobs = managementService.createJobQuery().processInstanceId(process.getId()).list();
        assertThat(jobs).hasSize(1);
        managementService.executeJob(jobs.getFirst().getId());
        assertThat(SERVICE.received()).singleElement().satisfies(request ->
                assertThat(request.line()).isEqualTo("POST /api/users"));

        // Job du mapping : il échoue (champ non déclaré) — le POST n'est pas rejoué.
        List<Job> mappingJobs = managementService.createJobQuery().processInstanceId(process.getId()).list();
        assertThat(mappingJobs).hasSize(1);
        assertThatThrownBy(() -> managementService.executeJob(mappingJobs.getFirst().getId()))
                .hasStackTraceContaining("inconnu")
                .hasStackTraceContaining("not declared");
        assertThat(SERVICE.received()).as("un seul POST malgré l'échec en aval").hasSize(1);

        // L'échec a déplacé le job vers les minuteurs (retente différée, avec exception) : le moteur retente
        // cette activité seule — l'appel n'est toujours pas rejoué.
        Job timer = managementService.createTimerJobQuery().processInstanceId(process.getId()).withException()
                .singleResult();
        assertThat(timer).as("l'activité en échec est reportée avec son exception").isNotNull();
        Job executable = managementService.moveTimerToExecutableJob(timer.getId());
        assertThatThrownBy(() -> managementService.executeJob(executable.getId()))
                .hasStackTraceContaining("not declared");
        assertThat(SERVICE.received()).as("la retente ne rejoue pas le POST").hasSize(1);

        // L'incident est visible dans l'administration : l'activité fautive est le mapping, pas l'appel.
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/api/admin/incidents").with(admin()))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("copie")));
    }

    /**
     * Relecture lot 2 (#315) — l'expiration d'une question vise un appel : l'interruption est validée dans la
     * transaction du minuteur, puis la suite part dans son job asynchrone. L'appel reste asynchrone avec une
     * seule tentative (§194) : un échec en aval ne rejoue jamais le POST, et la tâche fermée ne réapparaît pas.
     */
    @Test
    void anExpiredQuestionCallsTheConnectorOnceAndADownstreamFailureNeverReplaysThePost() throws Exception {
        UUID instance = instance();
        List<WorkflowStatusDefinition> statuses = List.of(
                new WorkflowStatusDefinition("OUVERT", "Ouvert", true, StatusOutcome.NONE));
        List<ParcoursDefinition.Step> steps = List.of(
                new ParcoursDefinition.Step("question", "Votre avis", ParcoursDefinition.Kind.QUESTION,
                        Map.of("schemaKey", "avis", "timeoutAfter", "PT2H", "timeoutNext", "appel"), null, null, null),
                new ParcoursDefinition.Step("appel", "Appeler l'annuaire", ParcoursDefinition.Kind.CONNECTOR,
                        Map.of("connectorInstanceId", instance.toString(), "connectorOperation", "createUser",
                                "connectorRequest", "{'body': {'name': 'Ada'}}"), "copie", null, null),
                // « inconnu » n'est pas un champ du type PARCOURS : le mapping échoue à l'exécution
                new ParcoursDefinition.Step("copie", "Copier l'identifiant", ParcoursDefinition.Kind.MAP_FIELDS,
                        Map.of("fieldMapping", "inconnu = connectorResult.json.id"), null, null, null));
        ParcoursDefinition def = new ParcoursDefinition(statuses, List.of(DossierStatus.OUVERT), null, steps);
        String key = "parcoursExpirationAppel" + System.nanoTime();
        deployThroughApi(key, ParcoursCompiler.compile(key, "Expiration puis appel", def, k -> java.util.Set.of(),
                new be.myrmacta.infrastructure.expression.JsonataConnectorRequestParser()).xml());
        Dossier dossier = dossiers.save(new Dossier(UUID.randomUUID(), TENANT, "REF-" + System.nanoTime(), "PARCOURS",
                "Parcours", DossierStatus.OUVERT, Map.of(), null, 0L, "test", Instant.now(), "test", Instant.now(), null, null, null));
        mockMvc.perform(post("/api/dossiers/{id}/workflows", dossier.id()).with(admin()).with(csrf())
                        .header("Idempotency-Key", "expiration-appel-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(MAPPER.writeValueAsString(Map.of("processDefinitionKey", key, "variables", Map.of()))))
                .andExpect(status().isCreated());
        org.flowable.engine.runtime.ProcessInstance process = runtimeService.createProcessInstanceQuery()
                .variableValueEquals("dossierId", dossier.id().toString()).singleResult();
        assertThat(taskService.createTaskQuery().processInstanceId(process.getId()).count())
                .as("la question attend une réponse").isEqualTo(1);

        // l'expiration sonne : la question est fermée dans la transaction du minuteur, avant l'appel
        Job timer = managementService.createTimerJobQuery().processInstanceId(process.getId()).singleResult();
        managementService.executeJob(managementService.moveTimerToExecutableJob(timer.getId()).getId());
        assertThat(taskService.createTaskQuery().processInstanceId(process.getId()).count())
                .as("la question expirée ne réapparaît pas").isZero();

        // le saut asynchrone, puis l'appel dans son propre job : un seul POST
        managementService.executeJob(managementService.createJobQuery().processInstanceId(process.getId()).singleResult().getId());
        assertThat(SERVICE.received()).as("l'appel n'a pas encore tourné au saut").isEmpty();
        managementService.executeJob(managementService.createJobQuery().processInstanceId(process.getId()).singleResult().getId());
        assertThat(SERVICE.received()).singleElement().satisfies(request ->
                assertThat(request.line()).isEqualTo("POST /api/users"));

        // le mapping échoue dans son propre job : le POST n'est pas rejoué, la question reste fermée
        List<Job> mappingJobs = managementService.createJobQuery().processInstanceId(process.getId()).list();
        assertThatThrownBy(() -> managementService.executeJob(mappingJobs.getFirst().getId()))
                .hasStackTraceContaining("not declared");
        assertThat(SERVICE.received()).as("un seul POST malgré l'échec en aval").hasSize(1);
        Job retried = managementService.createTimerJobQuery().processInstanceId(process.getId()).withException().singleResult();
        assertThatThrownBy(() -> managementService.executeJob(managementService.moveTimerToExecutableJob(retried.getId()).getId()))
                .hasStackTraceContaining("not declared");
        assertThat(SERVICE.received()).as("la retente ne rejoue pas le POST").hasSize(1);
        assertThat(taskService.createTaskQuery().processInstanceId(process.getId()).count())
                .as("la question expirée reste fermée malgré l'échec en aval").isZero();
    }

    @Test
    void savingAParcoursRefusesAComputedAuthenticationHeaderNameAndKeepsTheStoredDefinitionReadable() throws Exception {
        // Revue #315 (H1) : le contournement prouvé — un nom d'en-tête construit par concaténation — est refusé
        // dès l'enregistrement (PUT /api/parcours), par la même analyse d'arbre qu'à la compilation.
        UUID instance = instance();
        String key = "parcoursSave" + System.nanoTime();
        String bypass = "{'headers': {'Author' & 'ization': 'Bearer x'}}";

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .put("/api/parcours/" + key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(MAPPER.writeValueAsString(Map.of("label", "Parcours", "definition", parcoursRequest(instance, bypass))))
                        .with(admin()).with(csrf()))
                .andExpect(status().is4xxClientError())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("step appel")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("connector configuration")))
                // le message ne répète jamais la valeur
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("Bearer"))));

        // la définition valide s'enregistre, puis reste lisible après un refus : un parcours existant n'est pas perdu
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .put("/api/parcours/" + key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(MAPPER.writeValueAsString(Map.of("label", "Parcours", "definition", parcoursRequest(instance,
                                "{'url': '%s/api/users', 'method': 'POST', 'body': {'name': 'Ada'}}".formatted(SERVICE.baseUrl())))))
                        .with(admin()).with(csrf()))
                .andExpect(status().isOk());
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .put("/api/parcours/" + key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(MAPPER.writeValueAsString(Map.of("label", "Parcours", "definition", parcoursRequest(instance, bypass),
                                "expectedVersion", 1)))
                        .with(admin()).with(csrf()))
                .andExpect(status().is4xxClientError());
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/api/parcours/" + key)
                        .with(admin()))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("name")));
    }


    /**
     * Relecture #315 (N3) — une requête de connecteur imbriquée à saturation (sous la limite de 2000 caractères) est
     * refusée proprement à l'enregistrement (PUT /api/parcours) : un refus 4xx avec un message borné, jamais un 500.
     */
    @Test
    void savingAParcoursRefusesATooDeeplyNestedRequestInsteadOfFailing() throws Exception {
        UUID instance = instanceWithoutBaseUrl();
        String key = "parcoursProfond" + System.nanoTime();
        String bomb = "[".repeat(999) + "]".repeat(999);

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .put("/api/parcours/" + key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(MAPPER.writeValueAsString(Map.of("label", "Parcours",
                                "definition", parcoursRequest(instance, bomb))))
                        .with(admin()).with(csrf()))
                .andExpect(status().is4xxClientError())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("step appel")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("too complex")));

        // un enregistrement valide suit sans état résiduel : le parcours n'a pas été créé par le refus
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .put("/api/parcours/" + key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(MAPPER.writeValueAsString(Map.of("label", "Parcours", "definition", parcoursRequest(instance,
                                "{'url': '%s/api/users', 'method': 'POST', 'body': {'name': 'Ada'}}".formatted(SERVICE.baseUrl())))))
                        .with(admin()).with(csrf()))
                .andExpect(status().isOk());
    }

    /**
     * Revue de sécurité #315 (point 5) — délai dépassé : le POST n'est envoyé qu'une seule fois (R1/PT0S posé par le
     * compilateur sur la seule étape d'appel), l'échec devient un incident visible (lettre morte) et relançable à la
     * main par la vraie interface des incidents. La relance renvoie le POST : après un délai dépassé, vérifier d'abord
     * chez le destinataire si le premier appel a abouti.
     */
    @Test
    void aTimedOutCallSendsOnePostThenARetrievableIncident() throws Exception {
        UUID instance = instanceWithoutBaseUrl();
        String request = "{'url': '%s/api/users', 'method': 'POST', 'body': {'name': 'Ada'}}".formatted(SERVICE.baseUrl());
        String key = "delaiDepasse" + System.nanoTime();
        deployThroughApi(key, ParcoursCompiler.compile(key, "Sonde", parcoursRequest(instance, request),
                k -> java.util.Set.of(), new be.myrmacta.infrastructure.expression.JsonataConnectorRequestParser()).xml());
        Dossier dossier = dossiers.save(new Dossier(UUID.randomUUID(), TENANT, "REF-" + System.nanoTime(), "PARCOURS",
                "Parcours", DossierStatus.OUVERT, Map.of(), null, 0L, "test", Instant.now(), "test", Instant.now(), null, null, null));
        org.flowable.engine.runtime.ProcessInstance process = runtimeService.startProcessInstanceByKeyAndTenantId(
                key, dossier.reference(), Map.of("dossierId", dossier.id().toString(), "tenantId", TENANT), TENANT);
        // le lien de workflow que l'administrateur voit, comme au démarrage réel
        UUID linkId = UUID.randomUUID();
        links.save(new DossierWorkflowLink(linkId, dossier.id(), TENANT, process.getId(), key, 1, "ACTIVE",
                dossier.reference(), Instant.now(), null, null, "admin-parcours"));
        // le destinataire reçoit le POST puis coupe la connexion sans répondre : délai dépassé côté client
        SERVICE.cutNext(true);
        List<Job> jobs = managementService.createJobQuery().processInstanceId(process.getId()).list();
        assertThat(jobs).hasSize(1);
        try {
            managementService.executeJob(jobs.getFirst().getId());
        } catch (RuntimeException expected) {
        }
        // un seul envoi : aucune reprise automatique (R1), aucun minuteur d'attente
        assertThat(SERVICE.received()).hasSize(1);
        assertThat(managementService.createTimerJobQuery().processInstanceId(process.getId()).count()).isZero();
        // l'incident est visible par la vraie interface (TA/WA) : une lettre morte, relançable
        String incidents = mockMvc.perform(get("/api/workflow-links/{id}/incidents", linkId).with(admin()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        var found = MAPPER.readTree(incidents);
        assertThat(found.size()).isEqualTo(1);
        assertThat(found.get(0).get("state").asText()).isEqualTo("INCIDENT");
        String jobId = found.get(0).get("jobId").asText();
        // relance par l'administrateur : le POST repart une fois — vérifier d'abord chez le destinataire
        mockMvc.perform(post("/api/workflow-links/{id}/incidents/{job}/retry", linkId, jobId).with(admin()).with(csrf()))
                .andExpect(status().isNoContent());
        SERVICE.cutNext(false);
        // l'exécuteur asynchrone rejoue le job déplacé (puis l'événement de fin asynchrone) : le parcours finit
        runJobs(process.getId());
        assertThat(SERVICE.received()).hasSize(2);
        assertThat(runtimeService.createProcessInstanceQuery().processInstanceId(process.getId()).count()).isZero();
    }

    private static ParcoursDefinition parcours(UUID instance, String operation) {
        List<WorkflowStatusDefinition> statuses = List.of(
                new WorkflowStatusDefinition("OUVERT", "Ouvert", true, StatusOutcome.NONE),
                new WorkflowStatusDefinition("VALIDE", "Validé", false, StatusOutcome.COMPLETED));
        List<ParcoursDefinition.Step> steps = List.of(
                new ParcoursDefinition.Step("appel", "Appeler l'annuaire", ParcoursDefinition.Kind.CONNECTOR,
                        Map.of("connectorInstanceId", instance.toString(), "connectorOperation", operation,
                                "connectorRequest", "{'body': {'name': 'Ada'}}"),
                        null, null, null),
                new ParcoursDefinition.Step("copie", "Copier l'identifiant", ParcoursDefinition.Kind.MAP_FIELDS,
                        Map.of("fieldMapping", "score = connectorResult.json.id"), null, null, null));
        return new ParcoursDefinition(statuses, List.of(DossierStatus.OUVERT), null, steps);
    }

    private static ConnectorOperation createUser() {
        return new ConnectorOperation("createUser", "POST", "/users", null, null, null, null,
                new BodySpec("application/json", Map.of("type", "object", "required", List.of("name"),
                        "properties", Map.of("name", Map.of("type", "string")))),
                Map.of("201", new BodySpec("application/json", Map.of("type", "object", "required", List.of("id"),
                        "properties", Map.of("id", Map.of("type", "string"))))));
    }

    /** Parcours d'une seule étape CONNECTOR à requête construite, sans opération : l'URL ou le chemin vient de la requête. */
    private static ParcoursDefinition parcoursRequest(UUID instance, String request) {
        List<WorkflowStatusDefinition> statuses = List.of(
                new WorkflowStatusDefinition("OUVERT", "Ouvert", true, StatusOutcome.NONE),
                new WorkflowStatusDefinition("VALIDE", "Validé", false, StatusOutcome.COMPLETED));
        List<ParcoursDefinition.Step> steps = List.of(
                new ParcoursDefinition.Step("appel", "Appeler", ParcoursDefinition.Kind.CONNECTOR,
                        Map.of("connectorInstanceId", instance.toString(), "connectorRequest", request), null, null, null));
        return new ParcoursDefinition(statuses, List.of(DossierStatus.OUVERT), null, steps);
    }

    /** Instance `http-rest` sans `baseUrl` : l'URL absolue vient de la requête, la garde SSRF la contrôle. */
    private UUID instanceWithoutBaseUrl() {
        UUID id = UUID.randomUUID();
        instances.save(new ConnectorInstanceData(id, TENANT, "Parcours " + id, "http-rest", true,
                Map.of("webhookEnabled", false)));
        return id;
    }

    /** Instance `http-rest` à `baseUrl` (le faux service), sans contrat : la requête ne peut ni `url` ni remonter (`..`). */
    private UUID instanceWithBaseUrlNoContract() {
        UUID id = UUID.randomUUID();
        instances.save(new ConnectorInstanceData(id, TENANT, "Parcours " + id, "http-rest", true,
                Map.of("webhookEnabled", false, "baseUrl", SERVICE.baseUrl() + "/api")));
        return id;
    }

    /** Le BPMN équivalent, écrit à la main comme l'éditeur : mêmes attributs, hors parcours. */
    private static String handWrittenBpmn(String key, UUID instance, String request) {
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
                             xmlns:flowable="http://flowable.org/bpmn" targetNamespace="http://myrmacta/test">
                  <process id="%s" isExecutable="true">
                    <startEvent id="start"/>
                    <serviceTask id="call" flowable:delegateExpression="${connectorServiceTask}"
                                 flowable:connectorInstanceId="%s" flowable:connectorRequest="%s"/>
                    <userTask id="wait" flowable:assignee="actor-1"/>
                    <endEvent id="end"/>
                    <sequenceFlow id="f1" sourceRef="start" targetRef="call"/>
                    <sequenceFlow id="f2" sourceRef="call" targetRef="wait"/>
                    <sequenceFlow id="f3" sourceRef="wait" targetRef="end"/>
                  </process>
                </definitions>
                """.formatted(key, instance, request.replace("\"", "&quot;"));
    }

    /** Déploiement par le vrai chemin (API multipart) ; l'identifiant est retenu pour le nettoyage. */
    private void deployThroughApi(String key, String xml) throws Exception {
        workflowConfig(key);
        mockMvc.perform(multipart("/api/workflow-bpmn-deployments")
                .file(new MockMultipartFile("file", "p.bpmn20.xml", "application/xml", xml.getBytes(StandardCharsets.UTF_8)))
                .with(admin()).with(csrf())).andExpect(status().isCreated())
                .andDo(result -> deployments.add(MAPPER.readTree(result.getResponse().getContentAsString())
                        .get("deploymentId").asText()));
    }

    private UUID instance() {
        UUID id = UUID.randomUUID();
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("webhookEnabled", false);
        config.put("baseUrl", SERVICE.baseUrl() + "/api");
        instances.save(new ConnectorInstanceData(id, TENANT, "Parcours " + id, "http-rest", true, config));
        ContractDraft draft = new ContractDraft(Map.of(), List.of(createUser()));
        contracts.appendRevision(TENANT, id, draft, ContractDigest.of(draft), Instant.now(), "test");
        return id;
    }

    private void workflowConfig(String key) throws Exception {
        mockMvc.perform(post("/api/workflow-type-configs").with(admin()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"workflowKey": "%s", "label": "L %s",
                                 "statusDefinitions": [{"code": "STARTED", "label": "Started", "initial": true, "outcome": "NONE"}],
                                 "allowedDossierStatuses": ["OUVERT"], "observerUserIds": []}
                                """.formatted(key, key)))
                .andExpect(status().isCreated());
    }

    private Dossier run(String key) {
        Dossier dossier = dossiers.save(new Dossier(UUID.randomUUID(), TENANT, "REF-" + System.nanoTime(), "PARCOURS",
                "Parcours", DossierStatus.OUVERT, Map.of(), null, 0L, "test", Instant.now(), "test", Instant.now(), null, null, null));
        Map<String, Object> start = new LinkedHashMap<>();
        start.put("dossierId", dossier.id().toString());
        start.put("tenantId", TENANT);
        org.flowable.engine.runtime.ProcessInstance process =
                runtimeService.startProcessInstanceByKeyAndTenantId(key, dossier.reference(), start, TENANT);
        // Revue #315 (H2) : l'appel est asynchrone — les jobs s'exécutent jusqu'à la prochaine attente ou la fin.
        runJobs(process.getId());
        assertThat(runtimeService.createProcessInstanceQuery().processInstanceId(process.getId()).count())
                .as("le parcours s'exécute jusqu'à la fin").isZero();
        return dossier;
    }

    /** Exécute les jobs du moteur (un par activité asynchrone) ; le premier échec est propagé au test. */
    private void runJobs(String instanceId) {
        for (int i = 0; i < 40; i++) {
            List<Job> jobs = managementService.createJobQuery().processInstanceId(instanceId).list();
            if (jobs.isEmpty()) {
                return;
            }
            managementService.executeJob(jobs.getFirst().getId());
        }
        throw new AssertionError("too many jobs");
    }

    private static org.springframework.test.web.servlet.request.RequestPostProcessor admin() {
        return oidcLogin().idToken(token -> token.subject("admin-parcours").claim("tenant_id", TENANT))
                .authorities(new SimpleGrantedAuthority("ROLE_TENANT_ADMIN"));
    }

    // ---- faux service -------------------------------------------------------------------------------------------

    private static final class FakeService {
        record Received(String method, String path, String contentType, String body) {
            String line() {
                return method + " " + path;
            }
        }

        private final List<Received> received = java.util.Collections.synchronizedList(new ArrayList<>());
        private HttpServer server;

        void start() throws IOException {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext("/", this::handle);
            server.start();
        }

        void stop() {
            server.stop(0);
        }

        String baseUrl() {
            return "http://localhost:" + server.getAddress().getPort();
        }

        private volatile boolean cutNext;

        void reset() {
            received.clear();
            cutNext = false;
        }

        /** Reçoit la requête puis coupe, sans répondre — l'appel échoue après l'envoi (délai dépassé). */
        void cutNext(boolean cut) {
            this.cutNext = cut;
        }

        List<Received> received() {
            return List.copyOf(received);
        }

        private void handle(HttpExchange exchange) throws IOException {
            String path = exchange.getRequestURI().getRawPath();
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            received.add(new Received(exchange.getRequestMethod(), path,
                    exchange.getRequestHeaders().getFirst("Content-Type"), body));
            if (cutNext) {
                // la requête est reçue, puis la connexion est coupée sans réponse
                exchange.close();
                return;
            }
            byte[] bytes = "{\"id\":\"u-1\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(201, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        }
    }
}
