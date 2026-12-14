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
import java.io.IOException;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;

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
    private final ObjectReader numbers;
    /** Taille maximale du corps de la requête : deux tables de paramètres courtes. */
    public static final int MAX_BODY_BYTES = 16 * 1024;

    private final Semaphore concurrent;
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
        this.concurrent = new Semaphore(properties.maxConcurrent());
        this.numbers = mapper.readerFor(JsonNode.class).with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    }

    @PostMapping(value = "/api/connectors/{instance}/reads/{operationId}", produces = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, Object> read(
            @PathVariable("instance") UUID instance,
            @PathVariable("operationId") String operationId,
            Authentication authentication,
            HttpServletRequest request)
            throws IOException {
        String userId = accessContextFactory.user(authentication).userId();
        String loggedOperation = operationId != null && ContractRules.OPERATION_ID.matcher(operationId).matches() ? operationId : "?";
        if (!rateLimiter.tryConsume(userId, properties.rateLimitPerMinute())) {
            SecurityAuditLog.uiRead(request, userId, instance, loggedOperation, "RATE_LIMITED");
            throw new UiReadRateLimitExceededException();
        }
        Map<String, Object> arguments = arguments(request);
        if (!concurrent.tryAcquire()) {
            SecurityAuditLog.uiRead(request, userId, instance, loggedOperation, "BUSY");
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
        } finally {
            concurrent.release();
        }
    }

    /**
     * Lit le corps ici et non par {@code @RequestBody} : la lecture est bornée même en transfert fragmenté, et elle a lieu après le
     * contrôle du plafond d'appels.
     */
    private Map<String, Object> arguments(HttpServletRequest request) throws IOException {
        byte[] raw = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
        if (raw.length > MAX_BODY_BYTES) {
            throw new UiReadBodyTooLargeException();
        }
        if (raw.length == 0) {
            return Map.of();
        }
        try {
            return mapper.readValue(raw, new tools.jackson.core.type.TypeReference<Map<String, Object>>() {});
        } catch (JacksonException e) {
            throw new IllegalArgumentException("the read request body is not a JSON object");
        }
    }

    /** Le corps réduit est un texte JSON déjà valide ; vide (204) : {@code null}. Les décimaux gardent toute leur précision. */
    private Object json(String text) {
        if (text.isBlank()) {
            return null;
        }
        try {
            return numbers.readValue(text);
        } catch (JacksonException e) {
            throw new UiReadException(UiReadException.Reason.UNAVAILABLE);
        }
    }
}
