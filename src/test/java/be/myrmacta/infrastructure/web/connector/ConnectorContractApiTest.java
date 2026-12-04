package be.myrmacta.infrastructure.web.connector;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import be.myrmacta.support.OidcClientTestConfiguration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.json.JsonMapper;

/** TODO §158 (D-CONTRACT-ADMIN-API) : chaîne HTTP, sécurité et PostgreSQL embarqué. */
@SpringBootTest(properties = "app.connector.crypto.master-key=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=")
@AutoConfigureMockMvc
@Import(OidcClientTestConfiguration.class)
class ConnectorContractApiTest {

    private static final String TENANT_ID = "tenant_dev";

    private static final String CONTRACT = """
            {
              "schemas": {
                "User": {"type": "object", "properties": {"id": {"type": "string"}}, "required": ["id"]}
              },
              "operations": [
                {
                  "operationId": "createUser", "method": "POST", "pathTemplate": "/users",
                  "summary": "Create a user",
                  "requestBody": {"contentType": "application/json", "schema": {
                    "type": "object", "properties": {"name": {"type": "string"}}, "required": ["name"]}},
                  "responses": {"201": {"contentType": "application/json", "schema": {"$ref": "#/schemas/User"}}}
                },
                {
                  "operationId": "getUser", "method": "GET", "pathTemplate": "/users/{id}",
                  "pathParams": {"type": "object", "properties": {"id": {"type": "string"}}, "required": ["id"]},
                  "responses": {"200": {"contentType": "application/json", "schema": {"$ref": "#/schemas/User"}}}
                }
              ]
            }
            """;

    private final JsonMapper mapper = JsonMapper.builder().build();

    @Autowired
    private MockMvc mockMvc;

    @Test
    void replace_storesRevisionsAndGetReturnsTheActiveOne() throws Exception {
        String id = createInstance("http-rest", "contract-a-" + UUID.randomUUID());

        mockMvc.perform(get("/api/connectors/{id}/contract", id).with(user("admin", "TENANT_ADMIN")))
                .andExpect(status().isNotFound());

        mockMvc.perform(put("/api/connectors/{id}/contract", id)
                        .with(user("admin", "TENANT_ADMIN"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(CONTRACT))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.revision").value(1))
                .andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.createdBy").value("admin"))
                .andExpect(jsonPath("$.sha256").value(org.hamcrest.Matchers.matchesPattern("[0-9a-f]{64}")));

        mockMvc.perform(put("/api/connectors/{id}/contract", id)
                        .with(user("admin", "TENANT_ADMIN"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(CONTRACT.replace("Create a user", "Create a user (v2)")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.revision").value(2));

        mockMvc.perform(get("/api/connectors/{id}/contract", id).with(user("flow", "WORKFLOW_ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.revision").value(2))
                .andExpect(jsonPath("$.operations", hasSize(2)))
                .andExpect(jsonPath("$.operations[0].summary").value("Create a user (v2)"))
                .andExpect(jsonPath("$.operations[1].pathParams.required[0]").value("id"))
                .andExpect(jsonPath("$.schemas.User.type").value("object"));

        mockMvc.perform(get("/api/connectors/{id}/contract/revisions", id).with(user("admin", "TENANT_ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].revision").value(2))
                .andExpect(jsonPath("$[0].active").value(true))
                .andExpect(jsonPath("$[1].revision").value(1))
                .andExpect(jsonPath("$[1].active").value(false));

        mockMvc.perform(get("/api/connectors/{id}/contract/revisions/1", id).with(user("admin", "TENANT_ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.operations[0].summary").value("Create a user"));
        mockMvc.perform(get("/api/connectors/{id}/contract/revisions/9", id).with(user("admin", "TENANT_ADMIN")))
                .andExpect(status().isNotFound());
    }

    @Test
    void writeNeedsTenantAdminAndCsrf_readIsLimitedToAdminRoles() throws Exception {
        String id = createInstance("http-rest", "contract-b-" + UUID.randomUUID());

        mockMvc.perform(put("/api/connectors/{id}/contract", id)
                        .with(user("flow", "WORKFLOW_ADMIN"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(CONTRACT))
                .andExpect(status().isForbidden());
        mockMvc.perform(put("/api/connectors/{id}/contract", id)
                        .with(user("admin", "TENANT_ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(CONTRACT))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/connectors/{id}/contract", id).with(user("viewer", "DOSSIER_VIEWER")))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/connectors/{id}/contract/revisions", id).with(user("viewer", "DOSSIER_VIEWER")))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/connectors/{id}/contract", id)).andExpect(status().isUnauthorized());
    }

    @Test
    void invalidContents_areRefusedWithAPathAndNoStoredRevision() throws Exception {
        String id = createInstance("http-rest", "contract-c-" + UUID.randomUUID());

        // $ref distant, mot-clé inconnu, champ inconnu : trois refus distincts.
        assertRefused(id, CONTRACT.replace("#/schemas/User", "https://evil.example/schema.json"), "reference of the form");
        assertRefused(id, CONTRACT.replace("\"required\": [\"name\"]", "\"not\": {\"type\": \"null\"}"), "keyword not supported");
        assertRefused(id, CONTRACT.replace("\"responses\"", "\"reponses\""), "unreadable body");
        assertRefused(id, "{\"schemas\": {}, \"operations\": []}", "at least one operation");
        assertRefused(id, "not json", "unreadable body");

        mockMvc.perform(get("/api/connectors/{id}/contract", id).with(user("admin", "TENANT_ADMIN")))
                .andExpect(status().isNotFound());
    }

    @Test
    void dryRun_validatesWithoutStoring() throws Exception {
        String id = createInstance("http-rest", "contract-d-" + UUID.randomUUID());

        mockMvc.perform(put("/api/connectors/{id}/contract", id)
                        .param("dryRun", "true")
                        .with(user("admin", "TENANT_ADMIN"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(CONTRACT))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(true))
                .andExpect(jsonPath("$.operations").value(2));
        mockMvc.perform(get("/api/connectors/{id}/contract", id).with(user("admin", "TENANT_ADMIN")))
                .andExpect(status().isNotFound());
    }

    @Test
    void onlyAnHttpRestInstanceCarriesAContract_andUnknownInstancesAre404() throws Exception {
        String other = createInstance("flowable-signal", "contract-e-" + UUID.randomUUID());
        mockMvc.perform(put("/api/connectors/{id}/contract", other)
                        .with(user("admin", "TENANT_ADMIN"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(CONTRACT))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(containsString("Only an http-rest instance")));
        mockMvc.perform(get("/api/connectors/{id}/contract", UUID.randomUUID()).with(user("admin", "TENANT_ADMIN")))
                .andExpect(status().isNotFound());
    }

    @Test
    void oversizedBody_isRefused() throws Exception {
        String id = createInstance("http-rest", "contract-f-" + UUID.randomUUID());
        String padding = "x".repeat(ConnectorContractController.MAX_BODY_BYTES);
        mockMvc.perform(put("/api/connectors/{id}/contract", id)
                        .with(user("admin", "TENANT_ADMIN"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"schemas\":{},\"operations\":[],\"padding\":\"" + padding + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(containsString("exceeds")));
    }

    @Test
    void errorMessages_neverEchoStoredSecrets() throws Exception {
        String id = createInstance("http-rest", "contract-g-" + UUID.randomUUID());
        mockMvc.perform(put("/api/connectors/{id}/contract", id)
                        .with(user("admin", "TENANT_ADMIN"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(CONTRACT.replace("\"type\": \"object\", \"properties\": {\"name\"",
                                "\"type\": \"object\", \"default\": \"plain-secret-0123456789\", \"properties\": {\"name\"")))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(not(containsString("plain-secret-0123456789"))));
    }

    private static final String OPENAPI = """
            openapi: 3.0.3
            servers: [{url: "http://169.254.169.254"}]
            paths:
              /users/{id}:
                get:
                  operationId: getUser
                  tags: [users]
                  parameters: [{name: id, in: path, required: true, schema: {type: string}}]
                  responses:
                    "200":
                      content:
                        application/json:
                          schema: {$ref: '#/components/schemas/User'}
              /legacy:
                get:
                  operationId: legacy
                  responses:
                    "200": {description: xml only}
            components:
              schemas:
                User: {type: object, required: [id], properties: {id: {type: string}}}
            """;

    @Test
    void openApiImport_previewStoresNothing_thenApplyFreezesARevision() throws Exception {
        String id = createInstance("http-rest", "contract-h-" + UUID.randomUUID());

        mockMvc.perform(post("/api/connectors/{id}/contract/import", id)
                        .with(user("admin", "TENANT_ADMIN"))
                        .with(csrf())
                        .contentType("application/yaml")
                        .content(OPENAPI))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dryRun").value(true))
                .andExpect(jsonPath("$.operations", hasSize(2)))
                .andExpect(jsonPath("$.ignoredServers").value(1))
                .andExpect(jsonPath("$.schemas").value(1));
        mockMvc.perform(get("/api/connectors/{id}/contract", id).with(user("admin", "TENANT_ADMIN")))
                .andExpect(status().isNotFound());

        mockMvc.perform(post("/api/connectors/{id}/contract/import?dryRun=false&tag=users", id)
                        .with(user("admin", "TENANT_ADMIN"))
                        .with(csrf())
                        .contentType("application/yaml")
                        .content(OPENAPI))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dryRun").value(false))
                .andExpect(jsonPath("$.revision").value(1))
                .andExpect(jsonPath("$.operations", hasSize(1)))
                .andExpect(content().string(not(containsString("169.254"))));
        mockMvc.perform(get("/api/connectors/{id}/contract", id).with(user("flow", "WORKFLOW_ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.operations[0].operationId").value("getUser"))
                .andExpect(jsonPath("$.operations[0].responses.200.schema.$ref").value("#/schemas/User"))
                .andExpect(content().string(not(containsString("169.254"))));
    }

    @Test
    void openApiImport_isRestrictedAndRefusesHostileDocuments() throws Exception {
        String id = createInstance("http-rest", "contract-i-" + UUID.randomUUID());
        String remote = OPENAPI.replace("#/components/schemas/User", "http://169.254.169.254/x.json#/User");

        mockMvc.perform(post("/api/connectors/{id}/contract/import", id)
                        .with(user("flow", "WORKFLOW_ADMIN")).with(csrf()).content(OPENAPI))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/connectors/{id}/contract/import", id)
                        .with(user("admin", "TENANT_ADMIN")).content(OPENAPI))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/connectors/{id}/contract/import?dryRun=false", id)
                        .with(user("admin", "TENANT_ADMIN")).with(csrf()).content(remote))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(not(containsString("169.254"))));
        mockMvc.perform(get("/api/connectors/{id}/contract", id).with(user("admin", "TENANT_ADMIN")))
                .andExpect(status().isNotFound());
    }

    private void assertRefused(String id, String body, String message) throws Exception {
        mockMvc.perform(put("/api/connectors/{id}/contract", id)
                        .with(user("admin", "TENANT_ADMIN"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(containsString(message)));
    }

    private String createInstance(String type, String name) throws Exception {
        String config = "http-rest".equals(type)
                ? """
                  {"webhookEnabled": false}
                  """
                : "{\"signalName\":\"s\",\"processKey\":\"p\",\"dossierTypeCode\":\"CLAIM\"}";
        MvcResult result = mockMvc.perform(post("/api/connectors")
                        .with(user("admin", "TENANT_ADMIN"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"%s\",\"connectorType\":\"%s\",\"enabled\":true,\"config\":%s}"
                                .formatted(name, type, config)))
                .andExpect(status().isCreated())
                .andReturn();
        return mapper.readTree(result.getResponse().getContentAsString()).get("id").asText();
    }

    private static RequestPostProcessor user(String subject, String... roles) {
        return oidcLogin().idToken(token -> token.subject(subject).claim("tenant_id", TENANT_ID))
                .authorities(java.util.Arrays.stream(roles)
                        .map(role -> "ROLE_" + role)
                        .map(SimpleGrantedAuthority::new)
                        .toArray(SimpleGrantedAuthority[]::new));
    }
}
