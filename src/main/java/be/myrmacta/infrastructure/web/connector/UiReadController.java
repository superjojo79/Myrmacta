package be.myrmacta.infrastructure.web.connector;

import be.myrmacta.domain.connector.contract.ContractRules;
import be.myrmacta.domain.connector.contract.UiReadException;
import be.myrmacta.domain.connector.port.in.ExecuteUiReadUseCase;
import be.myrmacta.infrastructure.config.TenantProperties;
import be.myrmacta.infrastructure.config.UiReadsProperties;
import be.myrmacta.infrastructure.security.SecurityAuditLog;
import be.myrmacta.infrastructure.web.dossier.AccessContextFactory;
import be.myrmacta.infrastructure.web.document.SlidingWindowRateLimiter;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * Lecture exposée à l'interface applicative : {@code POST /api/connectors/{instance}/reads/{operationId}} (chaîne BFF :
 * utilisateur authentifié par OIDC, CSRF). Pas de rôle fixe : l'autorisation est celle de la configuration de l'instance
 * ({@code uiReads}, groupes d'utilisateurs), contrôlée par le cas d'usage. Le corps ne porte que {@code pathParams} et
 * {@code query}.
 */
@RestController
public class UiReadController {

    private final ExecuteUiReadUseCase useCase;
    private final TenantProperties tenantProperties;
    private final AccessContextFactory accessContextFactory;
    private final UiReadsProperties properties;
    private final ObjectMapper mapper;
    private final SlidingWindowRateLimiter rateLimiter = new SlidingWindowRateLimiter(Clock.systemUTC());

    public UiReadController(
            ExecuteUiReadUseCase useCase,
            TenantProperties tenantProperties,
            AccessContextFactory accessContextFactory,
            UiReadsProperties properties,
            ObjectMapper mapper) {
        this.useCase = useCase;
        this.tenantProperties = tenantProperties;
        this.accessContextFactory = accessContextFactory;
        this.properties = properties;
        this.mapper = mapper;
    }

    @PostMapping(value = "/api/connectors/{instance}/reads/{operationId}", produces = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, Object> read(
            @PathVariable("instance") UUID instance,
            @PathVariable("operationId") String operationId,
            @RequestBody(required = false) Map<String, Object> arguments,
            Authentication authentication,
            HttpServletRequest request) {
        String userId = accessContextFactory.user(authentication).userId();
        String loggedOperation = operationId != null && ContractRules.OPERATION_ID.matcher(operationId).matches() ? operationId : "?";
        if (!rateLimiter.tryConsume(userId, properties.rateLimitPerMinute())) {
            SecurityAuditLog.uiRead(request, userId, instance, loggedOperation, "RATE_LIMITED");
            throw new UiReadRateLimitExceededException();
        }
        try {
            Map<String, Object> result = useCase.read(tenantProperties.id(), userId, instance, operationId, arguments);
            SecurityAuditLog.uiRead(request, userId, instance, loggedOperation, "OK");
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", result.get("status"));
            out.put("body", json(String.valueOf(result.get("body"))));
            return out;
        } catch (UiReadException e) {
            SecurityAuditLog.uiRead(request, userId, instance, loggedOperation, e.reason().name());
            throw e;
        }
    }

    /** Le corps réduit est un texte JSON déjà valide ; vide (204) : {@code null}. */
    private Object json(String text) {
        if (text.isBlank()) {
            return null;
        }
        try {
            return mapper.readValue(text, Object.class);
        } catch (JacksonException e) {
            throw new UiReadException(UiReadException.Reason.UNAVAILABLE);
        }
    }
}
