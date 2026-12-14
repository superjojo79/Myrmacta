package be.myrmacta.infrastructure.web.connector;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import be.myrmacta.domain.connector.port.in.ExecuteConnectorUseCase;
import be.myrmacta.domain.user.port.in.UserGroupsUseCase;
import be.myrmacta.support.NoopEmailPortTestConfiguration;
import be.myrmacta.support.OidcClientTestConfiguration;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.json.JsonMapper;

/**
 * Lecture exposée à l'interface sur la vraie chaîne HTTP et sécurité : authentification, CSRF, groupes, exposition, entrée,
 * réduction de la sortie. Le service distant est remplacé au niveau du connecteur ; le reste est réel.
 */
@SpringBootTest(properties = {
    "app.connector.crypto.master-key=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=",
    "app.connector.ui-reads.rate-limit-per-minute=5"
})
@AutoConfigureMockMvc
@Import({OidcClientTestConfiguration.class, NoopEmailPortTestConfiguration.class})
class UiReadApiTest {

    private static final String TENANT_ID = "tenant_dev";
    private static final String CONTRACT = """
            {
              "schemas": {"Client": {"type": "object", "properties": {"id": {"type": "string"}, "name": {"type": "string"}, "amount": {"type": "number"}}}},
              "operations": [
                {"operationId": "getClient", "method": "GET", "pathTemplate": "/clients/{id}",
                 "pathParams": {"type": "object", "properties": {"id": {"type": "string"}}, "required": ["id"]},
                 "responses": {"200": {"contentType": "application/json", "schema": {"$ref": "#/schemas/Client"}}}},
                {"operationId": "createClient", "method": "POST", "pathTemplate": "/clients",
                 "responses": {"200": {"contentType": "application/json", "schema": {"$ref": "#/schemas/Client"}}}}
              ]
            }
            """;

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private ExecuteConnectorUseCase execute;

    @MockitoBean
    private UserGroupsUseCase groups;

    @MockitoBean
    private be.myrmacta.infrastructure.notification.OutboundUrlGuard outboundUrlGuard;

    private String instance;
    private String agent;
    private String outsider;

    @BeforeEach
    void setUp() throws Exception {
        reset(execute, groups);
        agent = "agent-" + UUID.randomUUID();
        outsider = "outsider-" + UUID.randomUUID();
        instance = createInstance("{\\\"getClient\\\":[\\\"AGENTS\\\"],\\\"createClient\\\":[\\\"AGENTS\\\"]}");
        when(groups.groupsOf(agent)).thenReturn(Set.of("AGENTS"));
        when(groups.groupsOf(outsider)).thenReturn(Set.of("OTHERS"));
        when(execute.execute(any(), anyString(), any(), any()))
                .thenReturn(Map.of("status", 200, "body", "{\"id\":\"7\",\"name\":\"A\",\"iban\":\"BE00 SECRET\"}"));
    }

    @Test
    void aGroupMemberGetsTheReducedAnswerWithStatusAndParsedBody() throws Exception {
        mockMvc.perform(read(instance, "getClient", agent, "{\"pathParams\":{\"id\":\"7\"}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value(200))
                .andExpect(jsonPath("$.body.name").value("A"))
                .andExpect(jsonPath("$.body.iban").doesNotExist());
    }

    @Test
    void anonymousIs401AndMissingCsrfIs403() throws Exception {
        mockMvc.perform(post("/api/connectors/{i}/reads/getClient", instance).with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/connectors/{i}/reads/getClient", instance).with(user(agent))
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
        verify(execute, never()).execute(any(), anyString(), any(), any());
    }

    @Test
    void aUserOutsideTheGroupsIs403WithoutCallingTheService() throws Exception {
        mockMvc.perform(read(instance, "getClient", outsider, "{\"pathParams\":{\"id\":\"7\"}}"))
                .andExpect(status().isForbidden());
        verify(execute, never()).execute(any(), anyString(), any(), any());
    }

    @Test
    void anOperationNotMarkedOrNotAGetOrUnknownIsNotFound() throws Exception {
        String other = createInstance("{\\\"getClient\\\":[\\\"AGENTS\\\"]}");
        mockMvc.perform(read(other, "createClient", agent, "{}")).andExpect(status().isNotFound());
        mockMvc.perform(read(instance, "createClient", agent, "{}")).andExpect(status().isNotFound());
        mockMvc.perform(read(instance, "unknown", agent, "{}")).andExpect(status().isNotFound());
        mockMvc.perform(read(UUID.randomUUID().toString(), "getClient", agent, "{}")).andExpect(status().isNotFound());
        verify(execute, never()).execute(any(), anyString(), any(), any());
    }

    @Test
    void undeclaredOrForbiddenArgumentsAreRefusedWith400() throws Exception {
        mockMvc.perform(read(instance, "getClient", agent, "{\"pathParams\":{\"id\":\"7\"},\"query\":{\"$filter\":\"x\"}}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(read(instance, "getClient", agent, "{\"pathParams\":{\"id\":\"7\"},\"headers\":{\"x\":\"y\"}}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(read(instance, "getClient", agent, "{}"))
                .andExpect(status().isBadRequest());
        verify(execute, never()).execute(any(), anyString(), any(), any());
    }

    @Test
    void aFailingServiceIs502WithoutItsContent() throws Exception {
        when(execute.execute(any(), anyString(), any(), any())).thenReturn(Map.of("status", 500, "body", "stacktrace SECRET"));
        mockMvc.perform(read(instance, "getClient", agent, "{\"pathParams\":{\"id\":\"7\"}}"))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("SECRET"))));
    }

    @Test
    void theRateLimitIsPerUser() throws Exception {
        String limited = "limited-" + UUID.randomUUID();
        for (int i = 0; i < 5; i++) {
            mockMvc.perform(read(instance, "getClient", limited, "{\"pathParams\":{\"id\":\"7\"}}")).andExpect(status().isForbidden());
        }
        mockMvc.perform(read(instance, "getClient", limited, "{\"pathParams\":{\"id\":\"7\"}}")).andExpect(status().isTooManyRequests());
        mockMvc.perform(read(instance, "getClient", agent, "{\"pathParams\":{\"id\":\"7\"}}")).andExpect(status().isOk());
    }

    @Test
    void everyOutcomeIsAuditedWithoutParametersOrAnswerAndAnInvalidOperationIdIsMasked() throws Exception {
        ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger("SECURITY_AUDIT");
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender = new ch.qos.logback.core.read.ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            mockMvc.perform(read(instance, "getClient", agent, "{\"pathParams\":{\"id\":\"secret-id\"}}")).andExpect(status().isOk());
            mockMvc.perform(read(instance, "getClient", outsider, "{}")).andExpect(status().isForbidden());
            mockMvc.perform(read(instance, "bad-id", agent, "{}")).andExpect(status().isNotFound());
            java.util.List<String> lines = appender.list.stream().map(e -> e.getFormattedMessage()).filter(m -> m.contains("event=ui_read")).toList();
            org.assertj.core.api.Assertions.assertThat(lines).hasSize(3);
            org.assertj.core.api.Assertions.assertThat(lines.get(0)).contains("principal=" + agent, "instanceId=" + instance, "operationId=getClient", "outcome=OK");
            org.assertj.core.api.Assertions.assertThat(lines.get(1)).contains("principal=" + outsider, "outcome=FORBIDDEN");
            org.assertj.core.api.Assertions.assertThat(lines.get(2)).contains("operationId=?", "outcome=NOT_EXPOSED").doesNotContain("bad-id");
            org.assertj.core.api.Assertions.assertThat(String.join("\n", lines)).doesNotContain("secret-id").doesNotContain("BE00");
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void theRateLimitedCallIsAudited() throws Exception {
        ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger("SECURITY_AUDIT");
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender = new ch.qos.logback.core.read.ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        String limited = "limited-" + UUID.randomUUID();
        try {
            for (int i = 0; i < 6; i++) {
                mockMvc.perform(read(instance, "getClient", limited, "{}"));
            }
            org.assertj.core.api.Assertions.assertThat(appender.list.stream().map(e -> e.getFormattedMessage())
                    .filter(m -> m.contains("outcome=RATE_LIMITED")).count()).isEqualTo(1);
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void anOversizedBodyIs413AtTheCapAndOkJustBelow() throws Exception {
        String pad = "x".repeat(UiReadController.MAX_BODY_BYTES);
        mockMvc.perform(read(instance, "getClient", agent, "{\"pathParams\":{\"id\":\"7\"},\"query\":{\"p\":\"" + pad + "\"}}"))
                .andExpect(status().isPayloadTooLarge());
        String exact = "{\"pathParams\":{\"id\":\"7\"}}";
        String atCap = exact + " ".repeat(UiReadController.MAX_BODY_BYTES - exact.length());
        mockMvc.perform(read(instance, "getClient", agent, atCap)).andExpect(status().isOk());
        mockMvc.perform(read(instance, "getClient", agent, atCap + " ")).andExpect(status().isPayloadTooLarge());
    }

    @Test
    void invalidOrNonScalarBodiesAreRefusedWith400WithoutCallingTheService() throws Exception {
        mockMvc.perform(read(instance, "getClient", agent, "{not json")).andExpect(status().isBadRequest());
        mockMvc.perform(read(instance, "getClient", agent, "[1]")).andExpect(status().isBadRequest());
        mockMvc.perform(read(instance, "getClient", agent, "{\"pathParams\":{\"id\":{\"a\":[1]}}}")).andExpect(status().isBadRequest());
        verify(execute, never()).execute(any(), anyString(), any(), any());
    }

    @Test
    void decimalsKeepTheirPrecisionAndTheAnswerIsNotCacheable() throws Exception {
        when(execute.execute(any(), anyString(), any(), any())).thenReturn(Map.of("status", 200,
                "body", "{\"amount\":12345678901234567890.123456789,\"name\":\"A\"}"));
        mockMvc.perform(post("/api/connectors/{i}/reads/{o}", instance, "getClient")
                        .with(user(agent)).with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{\"pathParams\":{\"id\":\"7\"}}"))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().string(org.hamcrest.Matchers.containsString("12345678901234567890.123456789")));
    }

    @Test
    void aMissingBodyIsAnEmptyArgumentSet() throws Exception {
        mockMvc.perform(post("/api/connectors/{i}/reads/{o}", instance, "getClient").with(user(agent)).with(csrf()))
                .andExpect(status().isBadRequest());
    }

    @Test
    void aContractThatRedefinesAnExposedReadIsReportedAtDryRunAndAuditedWhenActivated() throws Exception {
        String changed = CONTRACT.replace("\"/clients/{id}\"", "\"/clients/{id}/full\"");
        mockMvc.perform(put("/api/connectors/{id}/contract", instance).param("dryRun", "true")
                        .with(user("seed-admin", "TENANT_ADMIN")).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(changed))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(true))
                .andExpect(jsonPath("$.exposedReadsRedefined[0]").value("getClient"));
        mockMvc.perform(put("/api/connectors/{id}/contract", instance).param("dryRun", "true")
                        .with(user("seed-admin", "TENANT_ADMIN")).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(CONTRACT))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.exposedReadsRedefined").isEmpty());

        ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger("SECURITY_AUDIT");
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender = new ch.qos.logback.core.read.ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            mockMvc.perform(put("/api/connectors/{id}/contract", instance)
                            .with(user("seed-admin", "TENANT_ADMIN")).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(changed))
                    .andExpect(status().isOk());
            org.assertj.core.api.Assertions.assertThat(appender.list.stream().map(e -> e.getFormattedMessage()))
                    .anyMatch(m -> m.contains("event=ui_read_redefined") && m.contains("instanceId=" + instance)
                            && m.contains("operationId=getClient") && m.contains("actor=seed-admin"));
        } finally {
            logger.detachAppender(appender);
        }
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder read(
            String instanceId, String operationId, String userId, String body) {
        return post("/api/connectors/{i}/reads/{o}", instanceId, operationId)
                .with(user(userId)).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private String createInstance(String uiReadsEscaped) throws Exception {
        MvcResult created = mockMvc.perform(post("/api/connectors")
                        .with(user("seed-admin", "TENANT_ADMIN")).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name": "reads %s", "connectorType": "http-rest", "enabled": true,
                                 "config": {"baseUrl": "https://api.example.org", "webhookAuthType": "HMAC_SHA256", "webhookSecret": "webhook-secret-0123456789", "processKey": "smokeProcess", "dossierTypeCode": "CLAIM", "uiReads": "%s"}}
                                """.formatted(UUID.randomUUID(), uiReadsEscaped)))
                .andExpect(status().isCreated()).andReturn();
        String id = JsonMapper.builder().build().readTree(created.getResponse().getContentAsString()).get("id").asText();
        mockMvc.perform(put("/api/connectors/{id}/contract", id)
                        .with(user("seed-admin", "TENANT_ADMIN")).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(CONTRACT))
                .andExpect(status().isOk());
        return id;
    }

    private static RequestPostProcessor user(String subject, String... roles) {
        return oidcLogin().idToken(token -> token.subject(subject).claim("tenant_id", TENANT_ID))
                .authorities(java.util.Arrays.stream(roles).map(r -> new SimpleGrantedAuthority("ROLE_" + r))
                        .toArray(SimpleGrantedAuthority[]::new));
    }
}
