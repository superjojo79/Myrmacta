package be.myrmacta.infrastructure.web.connector;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import be.myrmacta.domain.connector.contract.UiReadException;
import be.myrmacta.domain.connector.port.in.ExecuteUiReadUseCase;
import be.myrmacta.domain.dossier.model.AccessContext;
import be.myrmacta.infrastructure.config.TenantProperties;
import be.myrmacta.infrastructure.config.UiReadsProperties;
import be.myrmacta.infrastructure.web.dossier.AccessContextFactory;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.core.Authentication;
import tools.jackson.databind.json.JsonMapper;

/** Plafond de lectures simultanées : une lecture qui tient son thread ne laisse pas passer la suivante, et libère sa place. */
class UiReadControllerTest {

    private final ExecuteUiReadUseCase useCase = mock(ExecuteUiReadUseCase.class);
    private final AccessContextFactory factory = mock(AccessContextFactory.class);
    private final Authentication authentication = mock(Authentication.class);
    private final UUID instance = UUID.randomUUID();

    private UiReadController controller(int maxConcurrent) {
        when(factory.user(any())).thenReturn(AccessContext.user("u1", Set.of()));
        return new UiReadController(useCase, new TenantProperties("tenant_dev"), factory,
                new UiReadsProperties(1000, maxConcurrent), JsonMapper.builder().build());
    }

    private MockHttpServletRequest request() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/connectors/x/reads/getClient");
        request.setContent("{}".getBytes());
        return request;
    }

    @Test
    void aReadHoldingTheOnlyPermitRefusesTheNextOneThenReleasesIt() throws Exception {
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(useCase.read(anyString(), anyString(), any(), anyString(), any())).thenAnswer(call -> {
            inside.countDown();
            release.await(10, TimeUnit.SECONDS);
            return Map.of("status", 200, "body", "{}");
        });
        UiReadController controller = controller(1);
        Thread first = new Thread(() -> {
            try {
                controller.read(instance, "getClient", authentication, request());
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        first.start();
        assertThat(inside.await(10, TimeUnit.SECONDS)).isTrue();

        ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger("SECURITY_AUDIT");
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender = new ch.qos.logback.core.read.ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            assertThatThrownBy(() -> controller.read(instance, "getClient", authentication, request()))
                    .isInstanceOf(UiReadRateLimitExceededException.class);
            assertThat(appender.list.stream().map(e -> e.getFormattedMessage()))
                    .anyMatch(m -> m.contains("event=ui_read") && m.contains("outcome=BUSY") && m.contains("principal=u1"));
        } finally {
            logger.detachAppender(appender);
        }

        release.countDown();
        first.join(10_000);
        assertThat(controller.read(instance, "getClient", authentication, request())).containsEntry("status", 200);
    }

    @Test
    void thePermitIsReleasedWhenTheReadIsRefused() throws Exception {
        when(useCase.read(anyString(), anyString(), any(), anyString(), any()))
                .thenThrow(new UiReadException(UiReadException.Reason.FORBIDDEN))
                .thenReturn(Map.of("status", 200, "body", "{}"));
        UiReadController controller = controller(1);
        assertThatThrownBy(() -> controller.read(instance, "getClient", authentication, request()))
                .isInstanceOf(UiReadException.class);
        assertThat(controller.read(instance, "getClient", authentication, request())).containsEntry("status", 200);
    }
}
