package be.myrmacta.infrastructure.security;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.slf4j.LoggerFactory;
import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.core.Authentication;

class SecurityAuditLogTest {

    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private Logger logger;

    @BeforeEach
    void attach() {
        logger = (Logger) LoggerFactory.getLogger("SECURITY_AUDIT");
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void detach() {
        logger.detachAppender(appender);
    }

    private String last() {
        return appender.list.get(appender.list.size() - 1).getFormattedMessage();
    }

    private static Authentication named(String name) {
        Authentication authentication = mock(Authentication.class);
        when(authentication.getName()).thenReturn(name);
        return authentication;
    }

    @Test
    void principalIsNamedOrAnonymous() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/x");
        UUID id = UUID.randomUUID();

        SecurityAuditLog.accessDenied(request, named("u1"), "r");
        assertThat(last()).contains("principal=u1 ");
        SecurityAuditLog.accessDenied(request, null, "r");
        assertThat(last()).contains("principal=anonymous ");

        SecurityAuditLog.sensitiveFieldChanged(request, named("u2"), id, "ssn");
        assertThat(last()).contains("u2");
        SecurityAuditLog.sensitiveFieldChanged(request, null, id, "ssn");
        assertThat(last()).contains("anonymous");

        SecurityAuditLog.dossierRead(request, named("u3"), id);
        assertThat(last()).contains("principal=u3");
        SecurityAuditLog.dossierRead(request, null, id);
        assertThat(last()).contains("principal=anonymous");

        SecurityAuditLog.elementContentRead(request, named("u4"), id);
        assertThat(last()).contains("u4");
        SecurityAuditLog.elementContentRead(request, null, id);
        assertThat(last()).contains("anonymous");

        SecurityAuditLog.incidentRetried("POST", "/p", named("u5"), id, "j");
        assertThat(last()).contains("principal=u5");
        SecurityAuditLog.incidentRetried("POST", "/p", null, id, "j");
        assertThat(last()).contains("principal=anonymous");
    }

    @Test
    void attachmentClassified_namesKeysOrDash() {
        MockHttpServletRequest request = new MockHttpServletRequest("PUT", "/p");
        UUID id = UUID.randomUUID();

        SecurityAuditLog.attachmentClassified(request, named("u"), id, id, "A", "B");
        assertThat(last()).contains("principal=u").endsWith("from=A to=B");
        SecurityAuditLog.attachmentClassified(request, null, id, id, null, null);
        assertThat(last()).contains("principal=anonymous").endsWith("from=- to=-");
    }

    @Test
    void precheckFindingDecided_namesDecisionsOrDash() {
        UUID id = UUID.randomUUID();

        SecurityAuditLog.precheckFindingDecided("p", id, id, id, "OLD", "NEW");
        assertThat(last()).endsWith("from=OLD to=NEW");
        SecurityAuditLog.precheckFindingDecided("p", id, id, id, null, null);
        assertThat(last()).endsWith("from=- to=-");
    }

    @Test
    void uiAppEvents_areWrittenWithTheirFields() {
        UUID id = UUID.randomUUID();

        SecurityAuditLog.uiAppApi("u", "app", "list", "ok", id);
        assertThat(last()).isEqualTo("event=ui_app_api principal=u appId=app operation=list dossierId=" + id + " outcome=ok");
        SecurityAuditLog.uiAppAccess("admin", "app", 3);
        assertThat(last()).isEqualTo("event=ui_app_access actor=admin appId=app groups=3");
    }

    @Test
    void tenantMismatch_doesNotThrow() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/dossiers");

        assertThatCode(() -> SecurityAuditLog.tenantMismatch(request, "other_tenant"))
                .doesNotThrowAnyException();
    }

    @Test
    void accessDenied_withAuthenticatedPrincipal_doesNotThrow() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/dossiers/1");
        Authentication authentication = mock(Authentication.class);
        when(authentication.getName()).thenReturn("u1");

        assertThatCode(() -> SecurityAuditLog.accessDenied(request, authentication, "Access denied for permission VIEW"))
                .doesNotThrowAnyException();
    }

    @Test
    void accessDenied_withoutAuthentication_doesNotThrow() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/dossiers/1");

        assertThatCode(() -> SecurityAuditLog.accessDenied(request, null, "denied"))
                .doesNotThrowAnyException();
    }

    @Test
    void sensitiveFieldChanged_withAuthenticatedPrincipal_doesNotThrow() {
        MockHttpServletRequest request = new MockHttpServletRequest("PATCH", "/api/dossiers/1/fields");
        Authentication authentication = mock(Authentication.class);
        when(authentication.getName()).thenReturn("u1");

        assertThatCode(() ->
                        SecurityAuditLog.sensitiveFieldChanged(request, authentication, UUID.randomUUID(), "ssn"))
                .doesNotThrowAnyException();
    }

    @Test
    void sensitiveFieldChanged_withoutAuthentication_doesNotThrow() {
        MockHttpServletRequest request = new MockHttpServletRequest("PATCH", "/api/dossiers/1/fields");

        assertThatCode(() -> SecurityAuditLog.sensitiveFieldChanged(request, null, UUID.randomUUID(), "ssn"))
                .doesNotThrowAnyException();
    }

    @Test
    void dossierRead_doesNotThrow() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/dossiers/1");
        Authentication authentication = mock(Authentication.class);
        when(authentication.getName()).thenReturn("u1");

        assertThatCode(() -> SecurityAuditLog.dossierRead(request, authentication, UUID.randomUUID()))
                .doesNotThrowAnyException();
    }

    @Test
    void elementContentRead_doesNotThrow() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/dossier-elements/1/content");

        assertThatCode(() -> SecurityAuditLog.elementContentRead(request, null, UUID.randomUUID()))
                .doesNotThrowAnyException();
    }
}
