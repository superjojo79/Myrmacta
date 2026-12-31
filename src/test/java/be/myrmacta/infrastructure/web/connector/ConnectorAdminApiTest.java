package be.myrmacta.infrastructure.web.connector;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import be.myrmacta.domain.mailroom.port.out.EboxReadJournal;
import be.myrmacta.support.OidcClientTestConfiguration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultMatcher;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(
        properties = {
            "app.connector.crypto.master-key=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=",
            "app.connector.kafka.max-instances-per-tenant=1"
        })
@AutoConfigureMockMvc
@Import(OidcClientTestConfiguration.class)
class ConnectorAdminApiTest {

    private static final String TENANT_ID = "tenant_dev";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private EboxReadJournal eboxJournal;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void listDefinitions_requiresTenantAdminAndReturnsHttpRestDefinition() throws Exception {
        mockMvc.perform(get("/api/connector-definitions")
                        .with(user("connector-admin", "TENANT_ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[*].type", hasItem("http-rest")))
                .andExpect(jsonPath("$.content[*].type", hasItem("flowable-signal")))
                .andExpect(jsonPath("$.content", isSortedByTypeAscending()));
    }

    @Test
    void listDefinitions_acceptLanguageFr_returnsFrenchLabels_en_returnsEnglish() throws Exception {
        // D-CONNECTOR-CATALOG-I18N / #106 — textes déjà traduits selon Accept-Language.
        mockMvc.perform(get("/api/connector-definitions")
                        .param("size", "50")
                        .header("Accept-Language", "fr")
                        .with(user("connector-admin", "TENANT_ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[?(@.type=='smtp')].label").value(hasItem("SMTP (envoi d'e-mail ad hoc)")))
                .andExpect(jsonPath("$.content[?(@.type=='batch-import')].label")
                        .value(hasItem("Import par lot (SFTP, CSV/Excel, déclenchement cron)")))
                .andExpect(jsonPath("$.content[?(@.type=='http-rest')].configSchema[?(@.name=='oauthTokenUrl')].label")
                        .value(hasItem("URL du jeton OAuth2")));

        mockMvc.perform(get("/api/connector-definitions")
                        .param("size", "50")
                        .header("Accept-Language", "en")
                        .with(user("connector-admin", "TENANT_ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[?(@.type=='smtp')].label").value(hasItem("SMTP (ad hoc email send)")))
                .andExpect(jsonPath("$.content[?(@.type=='batch-import')].label")
                        .value(hasItem("Batch import (SFTP, CSV/Excel, cron trigger)")))
                .andExpect(jsonPath("$.content[?(@.type=='http-rest')].configSchema[?(@.name=='oauthTokenUrl')].label")
                        .value(hasItem("OAuth2 token URL")));
    }

    @Test
    void listDefinitions_sizeRespectedAndSortRejectsUnsupportedValue() throws Exception {
        mockMvc.perform(get("/api/connector-definitions")
                        .param("page", "0")
                        .param("size", "1")
                        .with(user("connector-admin", "TENANT_ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.size").value(1));

        mockMvc.perform(get("/api/connector-definitions")
                        .param("sort", "label,asc")
                        .with(user("connector-admin", "TENANT_ADMIN")))
                .andExpect(status().isBadRequest());
    }

    private static org.hamcrest.Matcher<Iterable<? extends java.util.Map<String, Object>>> isSortedByTypeAscending() {
        return new org.hamcrest.TypeSafeMatcher<>() {
            @Override
            protected boolean matchesSafely(Iterable<? extends java.util.Map<String, Object>> items) {
                String previous = null;
                for (var item : items) {
                    String type = String.valueOf(item.get("type"));
                    if (previous != null && previous.compareTo(type) > 0) {
                        return false;
                    }
                    previous = type;
                }
                return true;
            }

            @Override
            public void describeTo(org.hamcrest.Description description) {
                description.appendText("content sorted by type ascending");
            }
        };
    }

    @Test
    void listDefinitions_registersExactlyFifteenTypesWithoutCollision_connecteursCibleLotB1_D3cD3d_mailRoomEtEbox() throws Exception {
        // T-REG-REGISTRY-COUNT : les 6 connecteurs déjà livrés (http-rest, flowable-signal,
        // flowable-callback, scheduler, smtp, document-storage) + batch-import + kafka + (TODO §87, D3c/D3d) imap-inbound,
        // graph-mail-inbound (D3c-bis), azure-service-bus et (TODO §113, D-MAILROOM-PDF-SFTP) sftp-pdf-inbound et mail-deposit (D-MAILROOM-DEPOSIT) et (TODO §150) ebox-inbound et (TODO §155) ebox-outbound, tous
        // enregistrés sans collision de type au démarrage du contexte Spring réel (un doublon
        // ferait échouer ConnectorRegistry.init() et empêcherait ce test de démarrer).
        mockMvc.perform(get("/api/connector-definitions")
                        .param("size", "50")
                        .with(user("connector-admin", "TENANT_ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(15))
                .andExpect(jsonPath("$.content[*].type", hasItem("http-rest")))
                .andExpect(jsonPath("$.content[*].type", hasItem("flowable-signal")))
                .andExpect(jsonPath("$.content[*].type", hasItem("flowable-callback")))
                .andExpect(jsonPath("$.content[*].type", hasItem("scheduler")))
                .andExpect(jsonPath("$.content[*].type", hasItem("smtp")))
                .andExpect(jsonPath("$.content[*].type", hasItem("document-storage")))
                .andExpect(jsonPath("$.content[*].type", hasItem("batch-import")))
                .andExpect(jsonPath("$.content[*].type", hasItem("kafka")))
                .andExpect(jsonPath("$.content[*].type", hasItem("imap-inbound")))
                .andExpect(jsonPath("$.content[*].type", hasItem("graph-mail-inbound")))
                .andExpect(jsonPath("$.content[*].type", hasItem("azure-service-bus")))
                .andExpect(jsonPath("$.content[*].type", hasItem("sftp-pdf-inbound")))
                .andExpect(jsonPath("$.content[*].type", hasItem("mail-deposit")))
                .andExpect(jsonPath("$.content[*].type", hasItem("ebox-inbound")))
                .andExpect(jsonPath("$.content[*].type", hasItem("ebox-outbound")));
    }

    @Test
    void listDefinitions_declaresStructuredFieldsAsJsonObjects() throws Exception {
        // #326 : le formulaire d'admin envoie un objet JSON (jamais une chaîne) pour ces champs.
        // customHeaders reste SECRET_TEXTAREA (chiffré au repos) et uiReads reste STRING (texte JSON).
        mockMvc.perform(get("/api/connector-definitions")
                        .param("size", "50")
                        .with(user("connector-admin", "TENANT_ADMIN")))
                .andExpect(status().isOk())
                .andExpect(fieldType("http-rest", "mapping", "JSON"))
                .andExpect(fieldType("http-rest", "customHeaders", "SECRET_TEXTAREA"))
                .andExpect(fieldType("http-rest", "uiReads", "STRING"))
                .andExpect(fieldType("flowable-signal", "mapping", "JSON"))
                .andExpect(fieldType("flowable-callback", "mapping", "JSON"))
                .andExpect(fieldType("batch-import", "mapping", "JSON"))
                .andExpect(fieldType("kafka", "mapping", "JSON"))
                .andExpect(fieldType("azure-service-bus", "mapping", "JSON"))
                .andExpect(fieldType("imap-inbound", "mapping", "JSON"))
                .andExpect(fieldType("graph-mail-inbound", "mapping", "JSON"))
                .andExpect(fieldType("sftp-pdf-inbound", "mapping", "JSON"))
                .andExpect(fieldType("sftp-pdf-inbound", "defaultFields", "JSON"))
                .andExpect(fieldType("ebox-inbound", "mapping", "JSON"))
                .andExpect(fieldType("ebox-inbound", "defaultFields", "JSON"))
                .andExpect(fieldType("mail-deposit", "defaultFields", "JSON"));
    }

    private static ResultMatcher fieldType(String connectorType, String fieldName, String expectedType) {
        return jsonPath(
                "$.content[?(@.type=='%s')].configSchema[?(@.name=='%s')].type"
                        .formatted(connectorType, fieldName),
                hasItem(expectedType));
    }

    private static Stream<String> jsonSchemaConnectorTypes() {
        return Stream.of(
                "http-rest",
                "flowable-signal",
                "flowable-callback",
                "batch-import",
                "kafka",
                "azure-service-bus",
                "imap-inbound",
                "graph-mail-inbound");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("jsonSchemaConnectorTypes")
    void createAndUpdateConnector_structuredFieldMustBeAJsonObject(String connectorType) throws Exception {
        JsonMapper mapper = JsonMapper.builder().build();
        String invalidValue = "mapping-en-chaine-secrete-" + UUID.randomUUID();

        Map<String, Object> invalidCreate = new LinkedHashMap<>();
        invalidCreate.put("name", "Mapping invalide " + UUID.randomUUID());
        invalidCreate.put("connectorType", connectorType);
        invalidCreate.put("enabled", false);
        invalidCreate.put("config", validConfigWithMapping(connectorType, invalidValue));

        MvcResult refusedCreate = mockMvc.perform(post("/api/connectors")
                        .with(user("connector-admin", "TENANT_ADMIN"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(invalidCreate)))
                .andExpect(status().isBadRequest())
                .andReturn();
        String refusedCreateBody = refusedCreate.getResponse().getContentAsString();
        assertThat(refusedCreateBody).contains("mapping").doesNotContain(invalidValue);

        Map<String, Object> validCreate = new LinkedHashMap<>();
        validCreate.put("name", "Mapping valide " + UUID.randomUUID());
        validCreate.put("connectorType", connectorType);
        validCreate.put("enabled", false);
        validCreate.put(
                "config", validConfigWithMapping(connectorType, Map.of("fields", Map.of("nom", "$.nom"))));

        MvcResult created = mockMvc.perform(post("/api/connectors")
                        .with(user("connector-admin", "TENANT_ADMIN"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(validCreate)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.config.mapping.fields.nom").value("$.nom"))
                .andReturn();
        String id = mapper.readTree(created.getResponse().getContentAsString())
                .get("id")
                .asString();
        try {
            MvcResult refusedUpdate = mockMvc.perform(patch("/api/connectors/{id}", id)
                            .with(user("connector-admin", "TENANT_ADMIN"))
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(mapper.writeValueAsString(
                                    Map.of("config", Map.of("mapping", invalidValue)))))
                    .andExpect(status().isBadRequest())
                    .andReturn();
            String refusedUpdateBody = refusedUpdate.getResponse().getContentAsString();
            assertThat(refusedUpdateBody).contains("mapping").doesNotContain(invalidValue);

            mockMvc.perform(patch("/api/connectors/{id}", id)
                            .with(user("connector-admin", "TENANT_ADMIN"))
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(mapper.writeValueAsString(Map.of(
                                    "config",
                                    Map.of("mapping", Map.of("fields", Map.of("nom", "$.updated")))))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.config.mapping.fields.nom").value("$.updated"));
        } finally {
            mockMvc.perform(delete("/api/connectors/{id}", id)
                    .with(user("connector-admin", "TENANT_ADMIN"))
                    .with(csrf()));
        }
    }

    @Test
    void updateConnector_toggleEnabledOnExistingInstanceWithUntouchedLegacyMapping_doesNotRevalidateJson() throws Exception {
        JsonMapper mapper = JsonMapper.builder().build();
        Map<String, Object> createPayload = new LinkedHashMap<>();
        createPayload.put("name", "Legacy mapping toggle " + UUID.randomUUID());
        createPayload.put("connectorType", "flowable-signal");
        createPayload.put("enabled", false);
        createPayload.put(
                "config",
                validConfigWithMapping(
                        "flowable-signal", Map.of("fields", Map.of("nom", "$.nom"))));

        MvcResult created = mockMvc.perform(post("/api/connectors")
                        .with(user("connector-admin", "TENANT_ADMIN"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(createPayload)))
                .andExpect(status().isCreated())
                .andReturn();
        String id = mapper.readTree(created.getResponse().getContentAsString())
                .get("id")
                .asString();
        jdbc.update(
                "update connector_instance set config = ((config::jsonb || '{\"mapping\":\"legacy-string\"}'::jsonb)::text)::json where id = ?::uuid",
                id);
        try {
            mockMvc.perform(patch("/api/connectors/{id}", id)
                            .with(user("connector-admin", "TENANT_ADMIN"))
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"enabled\": true}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.enabled").value(true))
                    .andExpect(jsonPath("$.config.mapping").value("legacy-string"));

            mockMvc.perform(patch("/api/connectors/{id}", id)
                            .with(user("connector-admin", "TENANT_ADMIN"))
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"enabled\": false}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.enabled").value(false))
                    .andExpect(jsonPath("$.config.mapping").value("legacy-string"));
        } finally {
            mockMvc.perform(delete("/api/connectors/{id}", id)
                    .with(user("connector-admin", "TENANT_ADMIN"))
                    .with(csrf()));
        }
    }

    @Test
    void updateConnector_nullMappingRemovesKey_preservesSecretAndDisabledStatus() throws Exception {
        JsonMapper mapper = JsonMapper.builder().build();
        Map<String, Object> createPayload = new LinkedHashMap<>();
        createPayload.put("name", "Retrait mapping " + UUID.randomUUID());
        createPayload.put("connectorType", "http-rest");
        createPayload.put("enabled", false);
        createPayload.put(
                "config",
                validConfigWithMapping(
                        "http-rest", Map.of("fields", Map.of("nom", "$.nom"))));

        MvcResult created = mockMvc.perform(post("/api/connectors")
                        .with(user("connector-admin", "TENANT_ADMIN"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(createPayload)))
                .andExpect(status().isCreated())
                .andReturn();
        String id = mapper.readTree(created.getResponse().getContentAsString())
                .get("id")
                .asString();
        try {
            Map<String, Object> updateConfig = new LinkedHashMap<>();
            updateConfig.put("mapping", null);
            updateConfig.put("webhookSecret", null);
            Map<String, Object> patchPayload = new LinkedHashMap<>();
            String newName = "Mapping retiré " + UUID.randomUUID();
            patchPayload.put("name", newName);
            patchPayload.put("config", updateConfig);

            mockMvc.perform(patch("/api/connectors/{id}", id)
                            .with(user("connector-admin", "TENANT_ADMIN"))
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(mapper.writeValueAsString(patchPayload)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.name").value(newName))
                    .andExpect(jsonPath("$.enabled").value(false))
                    .andExpect(jsonPath("$.config.mapping").doesNotExist())
                    .andExpect(jsonPath("$.config.webhookSecret").value("********"))
                    .andExpect(jsonPath("$.secretConfigured.webhookSecret").value(true));
        } finally {
            mockMvc.perform(delete("/api/connectors/{id}", id)
                    .with(user("connector-admin", "TENANT_ADMIN"))
                    .with(csrf()));
        }
    }

    private static Map<String, Object> validConfigWithMapping(String connectorType, Object mapping) {
        Map<String, Object> config = new LinkedHashMap<>();
        switch (connectorType) {
            case "http-rest" -> {
                config.put("webhookAuthType", "SHARED_SECRET_TOKEN");
                config.put("webhookSecret", "plain-secret-0123456789");
                config.put("processKey", "smokeProcess");
                config.put("dossierTypeCode", "CLAIM");
            }
            case "flowable-signal" -> {
                config.put("signalName", "smoke-signal");
                config.put("processKey", "smokeProcess");
                config.put("dossierTypeCode", "CLAIM");
            }
            case "flowable-callback" -> {
                config.put("webhookAuthType", "SHARED_SECRET_TOKEN");
                config.put("webhookSecret", "plain-secret-0123456789");
                config.put("messageName", "smoke-message");
                config.put("correlationVariableName", "callbackCorrelation");
                config.put("correlationValuePath", "$.orderId");
            }
            case "batch-import" -> {
                config.put("sftpHost", "sftp.example.com");
                config.put("sftpPort", 22);
                config.put("sftpUsername", "myrmacta");
                config.put("sftpAuthType", "PASSWORD");
                config.put("sftpPassword", "secret12345678901234");
                config.put("sftpHostKeyFingerprint", "SHA256:abcdefghijklmnopqrstuvwxyz0123456789ABCDEFG");
                config.put("remoteDirectory", "/in");
                config.put("filenamePattern", "*.csv");
                config.put("archiveDirectory", "/archive");
                config.put("cronExpression", "0 0 * * * *");
                config.put("processKey", "importProcess");
                config.put("dossierTypeCode", "IMPORT");
            }
            case "kafka" -> {
                config.put("bootstrapServers", "localhost:9092");
                config.put("topic", "claims.events");
                config.put("groupId", "myrmacta-json-test");
                config.put("securityProtocol", "PLAINTEXT");
                config.put("processKey", "smokeProcess");
                config.put("dossierTypeCode", "CLAIM");
            }
            case "azure-service-bus" -> {
                config.put("namespaceHost", "microsoft.servicebus.windows.net");
                config.put("entityPath", "claims-events");
                config.put("sasKeyName", "listen");
                config.put("sasKey", "c2VjcmV0LWtleQ==");
                config.put("processKey", "smokeProcess");
                config.put("dossierTypeCode", "CLAIM");
            }
            case "imap-inbound" -> {
                config.put("host", "93.184.216.34");
                config.put("security", "SSL");
                config.put("username", "claims@example.com");
                config.put("password", "pw");
                config.put("processKey", "smokeProcess");
                config.put("dossierTypeCode", "CLAIM");
            }
            case "graph-mail-inbound" -> {
                config.put("mailbox", "dossiers@example.com");
                config.put("oauthTokenUrl", "https://93.184.216.34/oauth/token");
                config.put("oauthClientId", "app");
                config.put("oauthClientSecret", "client-secret-0123456789");
                config.put("oauthScope", "https://graph.microsoft.com/.default");
                config.put("processKey", "smokeProcess");
                config.put("dossierTypeCode", "CLAIM");
            }
            default -> throw new IllegalArgumentException("Unknown connector type: " + connectorType);
        }
        config.put("mapping", mapping);
        return config;
    }

    @Test
    void listDefinitions_nonAdmin_returns403() throws Exception {
        mockMvc.perform(get("/api/connector-definitions")
                        .with(user("viewer", "DOSSIER_VIEWER")))
                .andExpect(status().isForbidden());
    }

    @Test
    void createConnector_kafkaInstanceExceedingQuota_returns409_wiredThroughRealConfig() throws Exception {
        // Revue adversariale (connecteurs-cible, lot B1) : preuve bout en bout que
        // app.connector.kafka.max-instances-per-tenant (surchargé à 1 pour cette classe) atteint
        // bien ManageConnectorInstanceUseCaseImpl via le vrai câblage Spring (ConnectorConfig),
        // pas seulement au niveau unitaire mocké.
        String firstId = createKafka("Kafka quota 1 " + UUID.randomUUID());
        try {
            mockMvc.perform(post("/api/connectors")
                            .with(user("connector-admin", "TENANT_ADMIN"))
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(kafkaPayload("Kafka quota 2 " + UUID.randomUUID())))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.status").value(409));
        } finally {
            // Ne laisse pas une instance kafka activée dans la base après ce test : le
            // réconciliateur (poll @Scheduled réel dans ce contexte Spring) la reprendrait sinon
            // pour le reste de la suite.
            mockMvc.perform(delete("/api/connectors/{id}", firstId)
                    .with(user("connector-admin", "TENANT_ADMIN"))
                    .with(csrf()));
        }
    }

    @Test
    void createConnector_masksWebhookSecretInResponse() throws Exception {
        String name = "Claims webhook " + UUID.randomUUID();

        mockMvc.perform(post("/api/connectors")
                        .with(user("connector-admin", "TENANT_ADMIN"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(httpRestPayload(name, "SHARED_SECRET_TOKEN")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value(name))
                .andExpect(jsonPath("$.config.webhookSecret").value("********"))
                .andExpect(jsonPath("$.secretConfigured.webhookSecret").value(true));
    }

    @Test
    void createConnector_masksAuthHeaderValueInResponse() throws Exception {
        // authHeaderValue matches no name heuristic (webhookSecret does) — only the connector
        // type's declared PASSWORD schema field catches it (adversarial review follow-up).
        String name = "Claims webhook " + UUID.randomUUID();

        mockMvc.perform(post("/api/connectors")
                        .with(user("connector-admin", "TENANT_ADMIN"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "%s",
                                  "connectorType": "http-rest",
                                  "enabled": true,
                                  "config": {
                                    "webhookAuthType": "SHARED_SECRET_TOKEN",
                                    "webhookSecret": "plain-secret-0123456789",
                                    "processKey": "smokeProcess",
                                    "dossierTypeCode": "CLAIM",
                                    "baseUrl": "https://93.184.216.34/api/v1",
                                    "authHeaderValue": "Bearer plain-credential-0123456789"
                                  }
                                }
                                """.formatted(name)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.config.authHeaderValue").value("********"))
                .andExpect(jsonPath("$.secretConfigured.authHeaderValue").value(true));
    }

    private static String oauthPayload(String name, String extra) {
        return """
                {
                  "name": "%s",
                  "connectorType": "http-rest",
                  "enabled": true,
                  "config": {
                    "webhookAuthType": "SHARED_SECRET_TOKEN",
                    "webhookSecret": "plain-secret-0123456789",
                    "processKey": "smokeProcess",
                    "dossierTypeCode": "CLAIM",
                    "authMode": "OAUTH2_CLIENT_CREDENTIALS",
                    "oauthTokenUrl": "https://93.184.216.34/tenant/oauth2/v2.0/token",
                    "oauthClientId": "app-1",
                    "oauthClientSecret": "client-secret-0123456789",
                    "oauthAllowedHosts": "erp.example.com"%s
                  }
                }
                """.formatted(name, extra);
    }

    /** D3a : la vraie chaîne HTTP/sécurité/chiffrement — secrets OAuth chiffrés puis masqués, validation appliquée. */
    @Test
    void createConnector_oauth2ClientCredentials_masksBothSecretsAndKeepsPublicFields() throws Exception {
        String name = "ERP oauth " + UUID.randomUUID();
        MvcResult created = mockMvc.perform(post("/api/connectors")
                        .with(user("connector-admin", "TENANT_ADMIN"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(oauthPayload(name, ",\n\"oauthPrivateKey\": \"-----BEGIN PRIVATE KEY-----\\nQUJD\\n-----END PRIVATE KEY-----\"")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.config.oauthClientSecret").value("********"))
                .andExpect(jsonPath("$.config.oauthPrivateKey").value("********"))
                .andExpect(jsonPath("$.secretConfigured.oauthClientSecret").value(true))
                .andExpect(jsonPath("$.secretConfigured.oauthPrivateKey").value(true))
                .andExpect(jsonPath("$.config.oauthClientId").value("app-1"))
                .andExpect(jsonPath("$.config.authMode").value("OAUTH2_CLIENT_CREDENTIALS"))
                .andReturn();
        String body = created.getResponse().getContentAsString();
        org.assertj.core.api.Assertions.assertThat(body).doesNotContain("client-secret-0123456789", "QUJD");
        String id = JsonMapper.builder().build().readTree(body).get("id").asString();

        String fetched = mockMvc.perform(get("/api/connectors/{id}", id)
                        .with(user("connector-admin", "TENANT_ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.config.oauthClientSecret").value("********"))
                .andReturn().getResponse().getContentAsString();
        org.assertj.core.api.Assertions.assertThat(fetched).doesNotContain("client-secret-0123456789");
    }

    /** Migration STATIC_HEADER → OAuth2 sans recréer l'instance : l'ancien en-tête (masqué, conservé) est simplement ignoré. */
    @Test
    void updateConnector_fromStaticHeaderToOauth2_isPossibleWithoutRecreating() throws Exception {
        String name = "Migrating " + UUID.randomUUID();
        MvcResult created = mockMvc.perform(post("/api/connectors")
                        .with(user("connector-admin", "TENANT_ADMIN"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(httpRestPayload(name, "SHARED_SECRET_TOKEN").replace("\"config\": {",
                                "\"config\": {\"baseUrl\": \"https://93.184.216.34/api/v1\", \"authHeaderValue\": \"Bearer legacy-credential-0123\",")))
                .andExpect(status().isCreated()).andReturn();
        String id = JsonMapper.builder().build().readTree(created.getResponse().getContentAsString()).get("id").asString();

        mockMvc.perform(patch("/api/connectors/{id}", id)
                        .with(user("connector-admin", "TENANT_ADMIN"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"config": {"authMode": "OAUTH2_CLIENT_CREDENTIALS",
                                  "oauthTokenUrl": "https://93.184.216.34/token", "oauthClientId": "app-1",
                                  "oauthClientSecret": "client-secret-0123456789", "oauthAllowedHosts": "erp.example.com"}}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.config.authMode").value("OAUTH2_CLIENT_CREDENTIALS"))
                .andExpect(jsonPath("$.config.oauthClientSecret").value("********"));
    }

    /** TODO §196 : authHeaderValue sans baseUrl refusé à l'enregistrement, sans répéter la valeur. */
    @Test
    void createConnector_authHeaderValueWithoutBaseUrl_returns400WithoutRepeatingTheValue() throws Exception {
        MvcResult refused = mockMvc.perform(post("/api/connectors")
                        .with(user("connector-admin", "TENANT_ADMIN"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(httpRestPayload("Static header " + UUID.randomUUID(), "SHARED_SECRET_TOKEN")
                                .replace("\"config\": {", "\"config\": {\"authHeaderValue\": \"Bearer refus-0123\", ")))
                .andReturn();
        org.assertj.core.api.Assertions.assertThat(refused.getResponse().getStatus()).isEqualTo(400);
        String body = refused.getResponse().getContentAsString();
        org.assertj.core.api.Assertions.assertThat(body).contains("baseUrl");
        org.assertj.core.api.Assertions.assertThat(body).doesNotContain("refus-0123");
    }

    /**
     * TODO §196 : instance enregistrée avant la règle (authHeaderValue, pas de baseUrl) — l'administrateur ajoute
     * baseUrl sans ressaisir le secret : la fusion garde le secret chiffré, la validation passe. Vider le secret
     * reste impossible (vide ou masque = conservé) : l'administrateur ajoute baseUrl, il ne peut pas effacer le secret.
     */
    @Test
    void updateConnector_legacyAuthHeaderValueWithoutBaseUrl_addingBaseUrlKeepsTheSecret() throws Exception {
        MvcResult created = mockMvc.perform(post("/api/connectors")
                        .with(user("connector-admin", "TENANT_ADMIN"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(httpRestPayload("Legacy header " + UUID.randomUUID(), "SHARED_SECRET_TOKEN")
                                .replace("\"config\": {",
                                        "\"config\": {\"baseUrl\": \"https://93.184.216.34/api/v1\", \"authHeaderValue\": \"Bearer ancien-0123\", ")))
                .andExpect(status().isCreated())
                .andReturn();
        String id = JsonMapper.builder().build().readTree(created.getResponse().getContentAsString()).get("id").asString();
        // État « d'avant la règle » : le baseUrl est retiré en base, le secret (chiffré) reste.
        jdbc.update("update connector_instance set config = ((config::jsonb - 'baseUrl')::text)::json where id = ?::uuid", id);

        // Un PATCH au secret vide ne change pas la configuration (la fusion le conserve, effacement impossible) :
        // rien n'est revalidé, l'instance reste administrable, le secret reste en place.
        mockMvc.perform(patch("/api/connectors/{id}", id)
                        .with(user("connector-admin", "TENANT_ADMIN"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"config\": {\"authHeaderValue\": \"\"}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.config.baseUrl").doesNotExist())
                .andExpect(jsonPath("$.config.authHeaderValue").value("********"))
                .andExpect(jsonPath("$.secretConfigured.authHeaderValue").value(true));

        // L'administrateur ajoute baseUrl sans ressaisir le secret : la fusion le conserve.
        mockMvc.perform(patch("/api/connectors/{id}", id)
                        .with(user("connector-admin", "TENANT_ADMIN"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"config\": {\"baseUrl\": \"https://93.184.216.34/api/v2\"}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.config.baseUrl").value("https://93.184.216.34/api/v2"))
                .andExpect(jsonPath("$.config.authHeaderValue").value("********"))
                .andExpect(jsonPath("$.secretConfigured.authHeaderValue").value(true));

        mockMvc.perform(get("/api/connectors/{id}", id).with(user("connector-admin", "TENANT_ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.secretConfigured.authHeaderValue").value(true));
    }

    @Test
    void updateConnector_legacyAuthHeaderValueWithoutBaseUrl_disableAndRenameStayPossible() throws Exception {
        MvcResult created = mockMvc.perform(post("/api/connectors")
                        .with(user("connector-admin", "TENANT_ADMIN"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(httpRestPayload("Legacy header " + UUID.randomUUID(), "SHARED_SECRET_TOKEN")
                                .replace("\"config\": {",
                                        "\"config\": {\"baseUrl\": \"https://93.184.216.34/api/v1\", \"authHeaderValue\": \"Bearer ancien-0123\", ")))
                .andExpect(status().isCreated())
                .andReturn();
        String id = JsonMapper.builder().build().readTree(created.getResponse().getContentAsString()).get("id").asString();
        // État « d'avant la règle » : le baseUrl est retiré en base, le secret (chiffré) reste.
        jdbc.update("update connector_instance set config = ((config::jsonb - 'baseUrl')::text)::json where id = ?::uuid", id);

        // L'interrupteur tel que l'écran l'envoie (PATCH {"enabled": false}) : désactiver une instance d'avant la
        // règle doit rester possible, sinon son webhook entrant resterait actif sans moyen de l'éteindre.
        mockMvc.perform(patch("/api/connectors/{id}", id)
                        .with(user("connector-admin", "TENANT_ADMIN"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\": false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false));

        // Renommer non plus : la configuration inchangée n'est pas revalidée.
        mockMvc.perform(patch("/api/connectors/{id}", id)
                        .with(user("connector-admin", "TENANT_ADMIN"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\": \"Legacy header renomme\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Legacy header renomme"));

        // Réactiver reste refusé : le passage de désactivé à activé revalide la configuration (secrète, sans baseUrl).
        mockMvc.perform(patch("/api/connectors/{id}", id)
                        .with(user("connector-admin", "TENANT_ADMIN"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\": true}"))
                .andExpect(status().isBadRequest());

        // Tout changement de configuration reste validé : le refus tient toujours.
        mockMvc.perform(patch("/api/connectors/{id}", id)
                        .with(user("connector-admin", "TENANT_ADMIN"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"config\": {\"webhookEnabled\": false}}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void createConnector_withAMaskedPlaceholderAsASecret_returns400() throws Exception {
        mockMvc.perform(post("/api/connectors")
                        .with(user("connector-admin", "TENANT_ADMIN"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(oauthPayload("Masked " + UUID.randomUUID(), "")
                                .replace("client-secret-0123456789", "********")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void createConnector_oauth2WithALoopbackTokenUrl_returns400() throws Exception {
        mockMvc.perform(post("/api/connectors")
                        .with(user("connector-admin", "TENANT_ADMIN"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(oauthPayload("Loopback " + UUID.randomUUID(), "")
                                .replace("93.184.216.34", "127.0.0.1")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void createConnector_ipAllowlist_returns400() throws Exception {
        mockMvc.perform(post("/api/connectors")
                        .with(user("connector-admin", "TENANT_ADMIN"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "Blocked %s",
                                  "connectorType": "http-rest",
                                  "enabled": true,
                                  "config": {
                                    "webhookAuthType": "IP_ALLOWLIST",
                                    "webhookSecret": "x",
                                    "processKey": "smokeProcess",
                                    "dossierTypeCode": "CLAIM"
                                  }
                                }
                                """.formatted(UUID.randomUUID())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));
    }

    @Test
    void createConnector_duplicateActiveName_returns409() throws Exception {
        String name = "Dup name " + UUID.randomUUID();
        createHttpRest(name);

        mockMvc.perform(post("/api/connectors")
                        .with(user("connector-admin", "TENANT_ADMIN"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(httpRestPayload(name, "SHARED_SECRET_TOKEN")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409));
    }

    @Test
    void softDelete_hidesFromListAndGetReturns404_restoreMakesVisibleAgain() throws Exception {
        String name = "Soft del " + UUID.randomUUID();
        String id = createHttpRest(name);

        mockMvc.perform(delete("/api/connectors/{id}", id)
                        .with(user("connector-admin", "TENANT_ADMIN"))
                        .with(csrf()))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/connectors/{id}", id)
                        .with(user("connector-admin", "TENANT_ADMIN")))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/api/connectors")
                        .with(user("connector-admin", "TENANT_ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[*].name", not(hasItem(name))));

        mockMvc.perform(get("/api/connectors")
                        .param("sort", "name,desc")
                        .with(user("connector-admin", "TENANT_ADMIN")))
                .andExpect(status().isBadRequest());

        mockMvc.perform(patch("/api/connectors/{id}", id)
                        .with(user("connector-admin", "TENANT_ADMIN"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"restore\": true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value(name))
                .andExpect(jsonPath("$.enabled").value(true));

        mockMvc.perform(get("/api/connectors/{id}", id)
                        .with(user("connector-admin", "TENANT_ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value(name));
    }

    @Test
    void softDelete_thenReuseSameName_succeeds() throws Exception {
        String name = "Reuse name " + UUID.randomUUID();
        String id = createHttpRest(name);

        mockMvc.perform(delete("/api/connectors/{id}", id)
                        .with(user("connector-admin", "TENANT_ADMIN"))
                        .with(csrf()))
                .andExpect(status().isNoContent());

        mockMvc.perform(post("/api/connectors")
                        .with(user("connector-admin", "TENANT_ADMIN"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(httpRestPayload(name, "SHARED_SECRET_TOKEN")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value(name));
    }

    @Test
    void listConnectors_returnsEnvelopeDefaultsAndRejectsOversizedPage() throws Exception {
        mockMvc.perform(get("/api/connectors")
                        .with(user("connector-admin", "TENANT_ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isArray())
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(20))
                .andExpect(jsonPath("$.totalElements").value(org.hamcrest.Matchers.greaterThanOrEqualTo(0)))
                .andExpect(jsonPath("$.totalPages").value(org.hamcrest.Matchers.greaterThanOrEqualTo(0)));

        mockMvc.perform(get("/api/connectors")
                        .param("size", "101")
                        .with(user("connector-admin", "TENANT_ADMIN")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void patchRestore_nonAdmin_returns403() throws Exception {
        String id = createHttpRest("Restore denied " + UUID.randomUUID());
        mockMvc.perform(delete("/api/connectors/{id}", id)
                        .with(user("connector-admin", "TENANT_ADMIN"))
                        .with(csrf()))
                .andExpect(status().isNoContent());

        mockMvc.perform(patch("/api/connectors/{id}", id)
                        .with(user("viewer", "DOSSIER_VIEWER"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"restore\": true}"))
                .andExpect(status().isForbidden());
    }

    private String createHttpRest(String name) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/connectors")
                        .with(user("connector-admin", "TENANT_ADMIN"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(httpRestPayload(name, "SHARED_SECRET_TOKEN")))
                .andExpect(status().isCreated())
                .andReturn();
        return JsonMapper.builder().build()
                .readTree(result.getResponse().getContentAsString())
                .get("id")
                .asText();
    }

    private String createKafka(String name) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/connectors")
                        .with(user("connector-admin", "TENANT_ADMIN"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(kafkaPayload(name)))
                .andExpect(status().isCreated())
                .andReturn();
        return JsonMapper.builder().build()
                .readTree(result.getResponse().getContentAsString())
                .get("id")
                .asText();
    }

    private static String kafkaPayload(String name) {
        return """
                {
                  "name": "%s",
                  "connectorType": "kafka",
                  "enabled": true,
                  "config": {
                    "bootstrapServers": "localhost:9092",
                    "topic": "claims.events",
                    "groupId": "myrmacta-quota-test",
                    "securityProtocol": "PLAINTEXT",
                    "processKey": "smokeProcess",
                    "dossierTypeCode": "CLAIM"
                  }
                }
                """.formatted(name);
    }

    private static String httpRestPayload(String name, String authType) {
        return """
                {
                  "name": "%s",
                  "connectorType": "http-rest",
                  "enabled": true,
                  "config": {
                    "webhookAuthType": "%s",
                    "webhookSecret": "plain-secret-0123456789",
                    "processKey": "smokeProcess",
                    "dossierTypeCode": "CLAIM"
                  }
                }
                """.formatted(name, authType);
    }

    @Test
    void eboxFailuresAreListedForTheTenantAdminAndHiddenFromAManager() throws Exception {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                insert into connector_instance (id, tenant_id, name, connector_type, enabled, config, created_at, updated_at)
                values (?, ?, ?, 'ebox-inbound', true, '{}', now(), now())
                """, id, TENANT_ID, "eBox " + id);
        eboxJournal.recordFailure(TENANT_ID, id, "0212345678", "socsec_v3", "m-1", "HTTP_403",
                Instant.parse("2026-11-20T09:00:00Z"));

        mockMvc.perform(get("/api/connectors/{id}/ebox-failures", id).with(user("admin-ebox-fail", "TENANT_ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].messageId").value("m-1"))
                .andExpect(jsonPath("$[0].registryId").value("socsec_v3"))
                .andExpect(jsonPath("$[0].failureCount").value(1))
                .andExpect(jsonPath("$[0].reason").value("HTTP_403"))
                .andExpect(jsonPath("$[0].enterpriseNumber").doesNotExist());
        mockMvc.perform(get("/api/connectors/{id}/ebox-failures", id).with(user("mgr-ebox-fail", "DOSSIER_MANAGER")))
                .andExpect(status().isForbidden());

        MvcResult created = mockMvc.perform(post("/api/connectors")
                        .with(csrf())
                        .with(user("admin-ebox-other", "TENANT_ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(httpRestPayload("pas-ebox", "HMAC_SHA256")))
                .andExpect(status().isCreated())
                .andReturn();
        String other = JsonMapper.builder().build().readTree(created.getResponse().getContentAsString()).get("id").asString();
        mockMvc.perform(get("/api/connectors/{id}/ebox-failures", other).with(user("admin-ebox-other", "TENANT_ADMIN")))
                .andExpect(status().isNotFound());
    }

    private static RequestPostProcessor user(String subject, String... roles) {
        return oidcLogin().idToken(token -> token
                        .subject(subject)
                        .claim("tenant_id", TENANT_ID))
                .authorities(java.util.Arrays.stream(roles)
                        .map(role -> role.startsWith("ROLE_") ? role : "ROLE_" + role)
                        .map(SimpleGrantedAuthority::new)
                        .toArray(SimpleGrantedAuthority[]::new));
    }
}
