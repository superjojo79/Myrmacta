package be.myrmacta.infrastructure.connector.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
import be.myrmacta.domain.dossier.model.DossierType;
import be.myrmacta.domain.dossier.port.out.DossierTypeRepository;
import be.myrmacta.domain.dossier.model.DossierStatus;
import be.myrmacta.domain.dossier.port.out.DossierRepository;
import be.myrmacta.support.OidcClientTestConfiguration;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.flowable.engine.RepositoryService;
import org.flowable.engine.RuntimeService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;

/**
 * TODO §158 (D-CONTRACT-EXECUTION) — sur le vrai moteur et un faux service local : une opération du contrat part avec la méthode,
 * le chemin et le {@code Content-Type} du contrat ; une requête hors contrat ne part jamais ; une réponse hors contrat est
 * rapportée (ou fait échouer l'activité en {@code ENFORCE}) ; le BPMN ne peut ni choisir la méthode ni viser une opération
 * absente du contrat.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(OidcClientTestConfiguration.class)
class ConnectorContractProcessIT {

    private static final String TENANT = "tenant_dev";
    private static final FakeService SERVICE = new FakeService();

    @Autowired private RepositoryService repositoryService;
    @Autowired private RuntimeService runtimeService;
    @Autowired private ConnectorInstanceRepository instances;
    @Autowired private ConnectorContractRepository contracts;
    @Autowired private DossierRepository dossiers;
    @Autowired private DossierTypeRepository dossierTypes;
    @Autowired private MockMvc mockMvc;

    private final List<String> deployments = new ArrayList<>();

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
        // BusinessExpressionContext a besoin du type du dossier (champs sensibles).
        if (dossierTypes.findByCode(TENANT, "DEMANDE").isEmpty()) {
            dossierTypes.save(new DossierType(UUID.randomUUID(), TENANT, "DEMANDE", "Demande", "contractProcess", true, true,
                    List.of(), null, false, null, List.of(), List.of(), "test", "test"));
        }
    }

    @AfterEach
    void undeploy() {
        deployments.forEach(id -> repositoryService.deleteDeployment(id, true));
        deployments.clear();
    }

    @Test
    void anOperationSendsTheContractsMethodPathAndContentType() {
        UUID instance = instance(Map.of());
        String key = deploy(instance, "createUser", "{'body': {'name': 'Ada'}}");

        Map<String, Object> result = run(key, Map.of());

        assertThat(SERVICE.received()).singleElement().satisfies(request -> {
            assertThat(request.line()).isEqualTo("POST /api/users");
            assertThat(request.contentType()).isEqualTo("application/json");
            assertThat(request.body()).isEqualTo("{\"name\":\"Ada\"}");
        });
        assertThat(result).containsEntry("status", 201);
        assertThat(contract(result)).containsEntry("operation", "createUser").containsEntry("valid", true);
    }

    @Test
    void aRequestThatBreaksTheContractIsNeverSent() {
        UUID instance = instance(Map.of());
        String key = deploy(instance, "createUser", "{'body': {'nom': 'Ada'}}");

        assertThatThrownBy(() -> run(key, Map.of()))
                .hasStackTraceContaining("contract request violation on operation createUser")
                .hasStackTraceContaining("$.body");
        assertThat(SERVICE.received()).isEmpty();
    }

    @Test
    void aResponseThatBreaksTheContractIsReportedInWarnMode_andFailsTheActivityInEnforceMode() {
        SERVICE.respond("POST /api/users", 201, "{\"id\": 5}");
        String warnKey = deploy(instance(Map.of()), "createUser", "{'body': {'name': 'Ada'}}");

        Map<String, Object> result = run(warnKey, Map.of());

        assertThat(contract(result)).containsEntry("valid", false);
        assertThat(violations(result)).singleElement().satisfies(violation -> {
            assertThat(violation).containsEntry("side", "response").containsEntry("path", "$.body.id");
            assertThat(violation.get("rule")).isEqualTo("type");
        });

        String enforceKey = deploy(instance(Map.of("contractResponseMode", "ENFORCE")), "createUser", "{'body': {'name': 'Ada'}}");
        assertThatThrownBy(() -> run(enforceKey, Map.of()))
                .hasStackTraceContaining("contract response violation on operation createUser");
    }

    @Test
    void aStatusTheContractDoesNotDeclareIsReported() {
        SERVICE.respond("POST /api/users", 500, "{\"error\": \"boom\"}");
        Map<String, Object> result = run(deploy(instance(Map.of()), "createUser", "{'body': {'name': 'Ada'}}"), Map.of());

        assertThat(result).containsEntry("status", 500);
        assertThat(violations(result)).singleElement()
                .satisfies(violation -> assertThat(violation).containsEntry("path", "$.status"));
    }

    @Test
    void theProcessCannotChooseTheMethodOrThePath_norForgeItThroughConnectorInput() {
        UUID instance = instance(Map.of());
        String forged = deploy(instance, "createUser", "{'method': 'DELETE', 'path': '/users/1', 'body': {'name': 'Ada'}}");
        assertThatThrownBy(() -> run(forged, Map.of())).hasStackTraceContaining("the method and the path come from the contract");

        String key = deploy(instance, "createUser", "{'body': {'name': 'Ada'}}");
        run(key, Map.of("connectorInput", Map.of("method", "DELETE", "path", "/users/1")));

        assertThat(SERVICE.received()).extracting(FakeService.Received::line).containsExactly("POST /api/users");
    }

    @Test
    void pathParamsAreValidatedAndEncodedByTheExistingRules() {
        SERVICE.respond("GET /api/users/a%20b", 200, "{\"id\": \"a b\"}");
        UUID instance = instance(Map.of());

        Map<String, Object> result = run(deploy(instance, "getUser", "{'pathParams': {'id': 'a b'}}"), Map.of());

        assertThat(SERVICE.received()).extracting(FakeService.Received::line).containsExactly("GET /api/users/a%20b");
        assertThat(contract(result)).containsEntry("valid", true);
        assertThatThrownBy(() -> run(deploy(instance, "getUser", "{'pathParams': {'id': 5}}"), Map.of()))
                .hasStackTraceContaining("contract request violation");
    }

    @Test
    void theDeploymentRefusesAnOperationThatIsNotInTheInstancesContract() throws Exception {
        UUID withContract = instance(Map.of());
        UUID withoutContract = instanceWithoutContract();
        String known = "contractKnown" + System.nanoTime();
        workflowConfig(known);

        deployThroughApi(known, withContract, "createUser").andExpect(status().isCreated());
        deployThroughApi("contractUnknown" + System.nanoTime(), withContract, "dropTable")
                .andExpect(status().is4xxClientError())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("dropTable")));
        deployThroughApi("contractNone" + System.nanoTime(), withoutContract, "createUser")
                .andExpect(status().is4xxClientError());
    }

    // ---- configuration ------------------------------------------------------------------------------------------

    private static ConnectorOperation createUser() {
        return new ConnectorOperation("createUser", "POST", "/users", null, null, null, null,
                new BodySpec("application/json", Map.of("type", "object", "required", List.of("name"),
                        "properties", Map.of("name", Map.of("type", "string")))),
                Map.of("201", new BodySpec("application/json", Map.of("type", "object", "required", List.of("id"),
                        "properties", Map.of("id", Map.of("type", "string"))))));
    }

    private static ConnectorOperation getUser() {
        return new ConnectorOperation("getUser", "GET", "/users/{id}", null,
                Map.of("type", "object", "required", List.of("id"), "properties", Map.of("id", Map.of("type", "string"))),
                null, null, null,
                Map.of("200", new BodySpec("application/json", Map.of("type", "object"))));
    }

    private UUID instance(Map<String, Object> extra) {
        UUID id = instanceWithoutContract(extra);
        ContractDraft draft = new ContractDraft(Map.of(), List.of(createUser(), getUser()));
        contracts.appendRevision(TENANT, id, draft, ContractDigest.of(draft), Instant.now(), "test");
        return id;
    }

    private UUID instanceWithoutContract() {
        return instanceWithoutContract(Map.of());
    }

    private UUID instanceWithoutContract(Map<String, Object> extra) {
        Map<String, Object> config = new LinkedHashMap<>(extra);
        config.put("webhookEnabled", false);
        config.put("baseUrl", SERVICE.baseUrl() + "/api");
        return instances.save(new ConnectorInstanceData(
                UUID.randomUUID(), TENANT, "Contract " + UUID.randomUUID(), "http-rest", true, config)).id();
    }

    private static String bpmn(String key, UUID instance, String operation, String request) {
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
                             xmlns:flowable="http://flowable.org/bpmn" targetNamespace="http://myrmacta/test">
                  <process id="%s" isExecutable="true">
                    <startEvent id="start"/>
                    <serviceTask id="call" flowable:delegateExpression="${connectorServiceTask}"
                                 flowable:connectorInstanceId="%s" flowable:connectorOperation="%s"
                                 flowable:connectorRequest="%s"/>
                    <userTask id="wait" flowable:assignee="actor-1"/>
                    <endEvent id="end"/>
                    <sequenceFlow id="f1" sourceRef="start" targetRef="call"/>
                    <sequenceFlow id="f2" sourceRef="call" targetRef="wait"/>
                    <sequenceFlow id="f3" sourceRef="wait" targetRef="end"/>
                  </process>
                </definitions>
                """.formatted(key, instance, operation, request.replace("\"", "&quot;"));
    }

    private String deploy(UUID instance, String operation, String request) {
        String key = "contractProcess" + System.nanoTime();
        deployments.add(repositoryService.createDeployment()
                .addString(key + ".bpmn20.xml", bpmn(key, instance, operation, request)).deploy().getId());
        return key;
    }

    private Map<String, Object> run(String key, Map<String, Object> variables) {
        Dossier dossier = dossiers.save(new Dossier(UUID.randomUUID(), TENANT, "REF-" + System.nanoTime(), "DEMANDE",
                "Contrat", DossierStatus.OUVERT, Map.of(), null, 0L, "test", Instant.now(), "test", Instant.now(), null, null, null));
        Map<String, Object> start = new LinkedHashMap<>(variables);
        start.put("dossierId", dossier.id().toString());
        start.put("tenantId", TENANT);
        String id = runtimeService.startProcessInstanceByKey(key, start).getId();
        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) runtimeService.getVariable(id, "connectorResult");
        return result;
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

    private org.springframework.test.web.servlet.ResultActions deployThroughApi(String key, UUID instance, String operation)
            throws Exception {
        if (!key.startsWith("contractKnown")) {
            workflowConfig(key);
        }
        return mockMvc.perform(multipart("/api/workflow-bpmn-deployments")
                .file(new MockMultipartFile("file", "d.bpmn20.xml", "application/xml",
                        bpmn(key, instance, operation, "{'body': {'name': 'Ada'}}").getBytes(StandardCharsets.UTF_8)))
                .with(admin()).with(csrf()));
    }

    private static org.springframework.test.web.servlet.request.RequestPostProcessor admin() {
        return oidcLogin().idToken(token -> token.subject("admin-contract").claim("tenant_id", TENANT))
                .authorities(new SimpleGrantedAuthority("ROLE_TENANT_ADMIN"));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> contract(Map<String, Object> result) {
        return (Map<String, Object>) result.get("contract");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> violations(Map<String, Object> result) {
        return (List<Map<String, Object>>) contract(result).get("violations");
    }

    // ---- faux service -------------------------------------------------------------------------------------------

    private static final class FakeService {
        record Received(String method, String path, String contentType, String body) {
            String line() {
                return method + " " + path;
            }
        }

        private final List<Received> received = Collections.synchronizedList(new ArrayList<>());
        private final Map<String, int[]> statuses = new java.util.concurrent.ConcurrentHashMap<>();
        private final Map<String, String> bodies = new java.util.concurrent.ConcurrentHashMap<>();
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

        void reset() {
            received.clear();
            statuses.clear();
            bodies.clear();
        }

        void respond(String line, int status, String body) {
            statuses.put(line, new int[] {status});
            bodies.put(line, body);
        }

        List<Received> received() {
            return List.copyOf(received);
        }

        private void handle(HttpExchange exchange) throws IOException {
            String path = exchange.getRequestURI().getRawPath();
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            received.add(new Received(exchange.getRequestMethod(), path,
                    exchange.getRequestHeaders().getFirst("Content-Type"), body));
            String line = exchange.getRequestMethod() + " " + path;
            int status = statuses.containsKey(line) ? statuses.get(line)[0] : 201;
            String response = bodies.getOrDefault(line, "{\"id\":\"u-1\"}");
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        }
    }
}
