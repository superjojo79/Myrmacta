package be.myrmacta.infrastructure.connector.builtin;

import be.myrmacta.domain.connector.model.ConfigField;
import be.myrmacta.domain.connector.model.ConfigFieldType;
import be.myrmacta.domain.connector.model.ConnectorCallContext;
import be.myrmacta.domain.connector.model.ConnectorCapability;
import be.myrmacta.domain.connector.model.ConnectorDefinition;
import be.myrmacta.domain.connector.model.ConnectorInstanceData;
import be.myrmacta.domain.connector.model.ConnectorValidationException;
import be.myrmacta.domain.connector.model.ServiceConnector;
import be.myrmacta.domain.connector.model.TriggerConnector;
import be.myrmacta.domain.connector.model.WebhookAuthType;
import be.myrmacta.domain.connector.model.WebhookSecretPolicy;
import be.myrmacta.domain.connector.model.WorkflowTriggerEvent;
import be.myrmacta.infrastructure.config.ConnectorProperties;
import be.myrmacta.infrastructure.connector.mapping.SimpleJsonPathMapper;
import be.myrmacta.infrastructure.notification.OutboundUrlGuard;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * TODO §48 (connecteur-http-rest-service) : `http-rest` en rôle SERVICE en plus de TRIGGER —
 * capability {@link ConnectorCapability#BOTH}. Fusionne l'ancien skeleton
 * {@code HttpRestServiceConnector} (non enregistré, D-CAPABILITY-SCOPE) : le registre de
 * connecteurs n'admet qu'un bean par {@link #getType()}, la capacité SERVICE doit donc être
 * portée par cette même classe.
 */
@Component
public class HttpRestConnector implements ConnectorDefinition, TriggerConnector, ServiceConnector {

    private static final String STATIC_HEADER = "STATIC_HEADER";
    /** TODO §157 (D-HTTP-BASIC) : Basic construit côté serveur depuis basicUsername et basicPassword. */
    static final String BASIC = "BASIC";
    /** TODO §157 (D-HTTP-INSTANCE-HEADERS) : borne du nombre d'en-têtes statiques d'une instance. */
    static final int MAX_CUSTOM_HEADERS = 20;
    static final int MAX_CUSTOM_HEADER_VALUE = 4096;
    static final int MAX_CUSTOM_HEADERS_JSON = 16384;
    /** TODO §116 (D-HTTP-PATCH) : PATCH avec corps, comme POST et PUT. GET et DELETE restent sans corps (§112). */
    private static final Set<String> SUPPORTED_METHODS = Set.of("GET", "POST", "PUT", "PATCH", "DELETE");
    private static final Set<String> BODYLESS_METHODS = Set.of("GET", "DELETE");
    /** TODO §112 — bornes d'une requête construite par le process (D-ORCH-BASEURL). */
    static final int MAX_PATH_PARAMS = 20;
    static final int MAX_QUERY_PARAMS = 50;
    static final int MAX_URL_CHARS = 8192;
    /** Quantificateurs possessifs (revue §112, M1) : aucun retour arrière, donc aucun débordement de pile. */
    private static final Pattern PATH_TEMPLATE = Pattern.compile(
            "(?:/(?:[A-Za-z0-9\\-._~!$&'()*+,;=:@]++|%[0-9A-Fa-f]{2}|\\{[A-Za-z][A-Za-z0-9_]{0,59}\\})*+)*+");
    private static final Set<String> FRAMING_HEADERS = Set.of(
            "transfer-encoding", "content-length", "connection", "expect", "upgrade", "te", "trailer", "keep-alive");
    /** RFC 7230 {@code token} : nom d'en-tête (revue §112, B3). */
    private static final Pattern HEADER_NAME = Pattern.compile("[!#$%&'*+.^_`|~0-9A-Za-z-]{1,256}");
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([A-Za-z][A-Za-z0-9_]{0,59})\\}");

    @FunctionalInterface
    interface HttpSender {
        HttpCallResponse send(HttpCallRequest request) throws IOException;
    }

    record HttpCallRequest(
            String url,
            InetAddress pinnedAddress,
            String method,
            byte[] body,
            Map<String, String> headers,
            Duration connectTimeout,
            Duration requestTimeout,
            String tlsHostname,
            long maxResponseBytes) {}

    record HttpCallResponse(int status, String body) {}

    private final SimpleJsonPathMapper mapper;
    private final OutboundUrlGuard outboundUrlGuard;
    private final ObjectMapper objectMapper;
    private final ConnectorProperties connectorProperties;
    private final HttpSender httpSender;
    private final OAuth2TokenProvider tokenProvider;

    @Autowired
    public HttpRestConnector(
            SimpleJsonPathMapper mapper,
            OutboundUrlGuard outboundUrlGuard,
            ObjectMapper objectMapper,
            ConnectorProperties connectorProperties) {
        this(mapper, outboundUrlGuard, objectMapper, connectorProperties, PinnedHttpClient.sender());
    }

    HttpRestConnector(
            SimpleJsonPathMapper mapper,
            OutboundUrlGuard outboundUrlGuard,
            ObjectMapper objectMapper,
            ConnectorProperties connectorProperties,
            HttpSender httpSender) {
        this(mapper, outboundUrlGuard, objectMapper, connectorProperties, httpSender, Clock.systemUTC());
    }

    HttpRestConnector(
            SimpleJsonPathMapper mapper,
            OutboundUrlGuard outboundUrlGuard,
            ObjectMapper objectMapper,
            ConnectorProperties connectorProperties,
            HttpSender httpSender,
            Clock clock) {
        this.mapper = mapper;
        this.outboundUrlGuard = Objects.requireNonNull(outboundUrlGuard, "outboundUrlGuard");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
        this.connectorProperties = Objects.requireNonNull(connectorProperties, "connectorProperties");
        this.httpSender = Objects.requireNonNull(httpSender, "httpSender");
        this.tokenProvider =
                new OAuth2TokenProvider(outboundUrlGuard, objectMapper, connectorProperties, httpSender, clock);
    }

    @Override
    public String getType() {
        return "http-rest";
    }

    @Override
    public String getLabel() {
        return "HTTP REST (webhook trigger + outbound call)";
    }

    @Override
    public ConnectorCapability getCapability() {
        return ConnectorCapability.BOTH;
    }

    @Override
    public List<ConfigField> getConfigSchema() {
        return List.of(
                new ConfigField(
                        "webhookEnabled",
                        "Inbound webhook enabled",
                        ConfigFieldType.BOOLEAN,
                        false,
                        "true",
                        List.of(),
                        "Uncheck for a SERVICE-only instance (outbound calls only): the webhook fields below are then "
                                + "not required and the inbound webhook of this instance answers 404."),
                new ConfigField(
                        "baseUrl",
                        "Base URL (SERVICE calls)",
                        ConfigFieldType.URL,
                        false,
                        null,
                        List.of(),
                        "https base URL of the called API, e.g. https://hr.example.com/api/v2. When set, a call gives a "
                                + "relative path (with encoded pathParams and query) and an absolute url is refused: the "
                                + "authentication header never leaves this host."),
                new ConfigField(
                        "webhookAuthType",
                        "Webhook auth",
                        ConfigFieldType.SELECT,
                        false,
                        WebhookAuthType.HMAC_SHA256.name(),
                        List.of(
                                WebhookAuthType.HMAC_SHA256.name(),
                                WebhookAuthType.SHARED_SECRET_TOKEN.name()),
                        "IP_ALLOWLIST is not supported in V1. HMAC_SHA256 requires an"
                                + " X-Webhook-Timestamp header (Unix epoch seconds) and covers"
                                + " timestamp + \".\" + Idempotency-Key + \".\" + body"
                                + " (X-Signature-256), checked against a 5-minute freshness window"),
                new ConfigField(
                        "webhookSecret",
                        "Webhook secret",
                        ConfigFieldType.PASSWORD,
                        false,
                        null,
                        List.of(),
                        "HMAC or shared token secret -- at least " + WebhookSecretPolicy.MIN_LENGTH
                                + " characters. Required when the inbound webhook is enabled."),
                new ConfigField(
                        "processKey",
                        "Process key",
                        ConfigFieldType.STRING,
                        false,
                        null,
                        List.of(),
                        "Required when the inbound webhook is enabled."),
                new ConfigField(
                        "dossierTypeCode",
                        "Dossier type",
                        ConfigFieldType.STRING,
                        false,
                        null,
                        List.of(),
                        "Required when the inbound webhook is enabled."),
                new ConfigField(
                        "authHeaderValue",
                        "Authorization header value",
                        ConfigFieldType.PASSWORD,
                        false,
                        null,
                        List.of(),
                        "Sent verbatim as the Authorization header on SERVICE calls, "
                                + "e.g. 'Bearer xxx' or 'Basic yyy'. It always wins over a caller-supplied Authorization header. "
                                + "Leave empty for no auth header (a caller-supplied Authorization is then forwarded). "
                                + "Ignored (never sent) when authMode is BASIC or OAUTH2_CLIENT_CREDENTIALS. "
                                + "Requires baseUrl: without it the secret could be sent to the URL given by each call."),
                new ConfigField(
                        "authMode",
                        "Outbound authentication",
                        ConfigFieldType.SELECT,
                        false,
                        STATIC_HEADER,
                        List.of(STATIC_HEADER, BASIC, OAuth2TokenProvider.MODE),
                        "SERVICE calls only. STATIC_HEADER sends authHeaderValue as is (default). "
                                + "BASIC builds 'Authorization: Basic base64(user:password)' from basicUsername "
                                + "and basicPassword. "
                                + "OAUTH2_CLIENT_CREDENTIALS obtains, caches and renews a Bearer token "
                                + "(e.g. Microsoft Entra ID for D365 F&O, Dataverse, Graph)."),
                new ConfigField(
                        "contractRequestMode",
                        "Contract: request validation",
                        ConfigFieldType.SELECT,
                        false,
                        "ENFORCE",
                        List.of("ENFORCE", "WARN", "OFF"),
                        "Used by operations declared in the instance contract. ENFORCE (default) refuses a request that "
                                + "does not match the contract before sending it; WARN sends it and reports the "
                                + "differences in connectorResult.contract; OFF does not validate."),
                new ConfigField(
                        "contractResponseMode",
                        "Contract: response validation",
                        ConfigFieldType.SELECT,
                        false,
                        "WARN",
                        List.of("ENFORCE", "WARN", "OFF"),
                        "Used by operations declared in the instance contract. WARN (default) reports a response that "
                                + "does not match the contract in connectorResult.contract; ENFORCE fails the activity "
                                + "(the request has already been sent); OFF does not validate."),
                new ConfigField(
                        UiReadsConfig.KEY,
                        "Reads exposed to the application interface",
                        ConfigFieldType.STRING,
                        false,
                        null,
                        List.of(),
                        "JSON object {\"operationId\": [\"GROUP_CODE\", ...]}. Only read operations (GET) of the instance "
                                + "contract can be called from the interface, by users of the listed groups; the browser never "
                                + "calls the service itself. Empty: nothing is exposed."),
                new ConfigField(
                        "basicUsername",
                        "Basic user name",
                        ConfigFieldType.STRING,
                        false,
                        null,
                        List.of(),
                        "Used only when authMode is BASIC. Must not contain ':' or a control character."),
                new ConfigField(
                        "basicPassword",
                        "Basic password",
                        ConfigFieldType.PASSWORD,
                        false,
                        null,
                        List.of(),
                        "Encrypted at rest. Required when authMode is BASIC. Sent UTF-8 encoded."),
                new ConfigField(
                        "customHeaders",
                        "Static headers",
                        ConfigFieldType.SECRET_TEXTAREA,
                        false,
                        null,
                        List.of(),
                        "JSON object {\"X-Api-Key\":\"...\"} of at most 20 headers added to every SERVICE call. "
                                + "Encrypted at rest. A caller header of the same name is ignored. Authorization, "
                                + "Host, framing and Proxy-* headers are refused: use authMode for authentication."),
                new ConfigField(
                        "oauthTokenUrl",
                        "OAuth2 token URL",
                        ConfigFieldType.URL,
                        false,
                        null,
                        List.of(),
                        "https token endpoint, e.g. https://login.microsoftonline.com/<tenant>/oauth2/v2.0/token. "
                                + "Used only when authMode is OAUTH2_CLIENT_CREDENTIALS."),
                new ConfigField(
                        "oauthClientId",
                        "OAuth2 client id",
                        ConfigFieldType.STRING,
                        false,
                        null,
                        List.of(),
                        "Application (client) id. Used only with OAUTH2_CLIENT_CREDENTIALS."),
                new ConfigField(
                        "oauthClientAuthMethod",
                        "OAuth2 client authentication",
                        ConfigFieldType.SELECT,
                        false,
                        OAuth2TokenProvider.METHOD_POST,
                        List.of(OAuth2TokenProvider.METHOD_POST, OAuth2TokenProvider.METHOD_BASIC,
                                OAuth2TokenProvider.METHOD_JWT),
                        "CLIENT_SECRET_POST / CLIENT_SECRET_BASIC use oauthClientSecret; PRIVATE_KEY_JWT "
                                + "(certificate) uses oauthPrivateKey and oauthCertThumbprint."),
                new ConfigField(
                        "oauthClientSecret",
                        "OAuth2 client secret",
                        ConfigFieldType.PASSWORD,
                        false,
                        null,
                        List.of(),
                        "Encrypted at rest. Required for CLIENT_SECRET_POST and CLIENT_SECRET_BASIC."),
                new ConfigField(
                        "oauthPrivateKey",
                        "OAuth2 certificate private key",
                        ConfigFieldType.SECRET_TEXTAREA,
                        false,
                        null,
                        List.of(),
                        "PEM PKCS#8 RSA private key (BEGIN PRIVATE KEY). Encrypted at rest. "
                                + "Required for PRIVATE_KEY_JWT."),
                new ConfigField(
                        "oauthCertThumbprint",
                        "OAuth2 certificate thumbprint",
                        ConfigFieldType.STRING,
                        false,
                        null,
                        List.of(),
                        "Hexadecimal SHA-1 (40 chars, as shown by the Entra portal) or SHA-256 (64 chars) "
                                + "thumbprint of the uploaded certificate. Required for PRIVATE_KEY_JWT."),
                new ConfigField(
                        "oauthAllowedHosts",
                        "OAuth2 allowed API hosts",
                        ConfigFieldType.STRING,
                        false,
                        null,
                        List.of(),
                        "Comma-separated host names that may receive the Bearer token, e.g. "
                                + "'myorg.operations.dynamics.com, *.crm4.dynamics.com'. A call to any other host is "
                                + "refused before a token is requested. Required with OAUTH2_CLIENT_CREDENTIALS."),
                new ConfigField(
                        "oauthScope",
                        "OAuth2 scope",
                        ConfigFieldType.STRING,
                        false,
                        null,
                        List.of(),
                        "e.g. https://<org>.operations.dynamics.com/.default. Optional."),
                new ConfigField(
                        "mapping",
                        "Payload mapping",
                        ConfigFieldType.STRING,
                        false,
                        null,
                        List.of(),
                        "JSON object of JSONPath mappings (itemsPath, processKeyPath, …)."));
    }

    @Override
    public void validate(Map<String, Object> config) {
        if (config == null) {
            throw new ConnectorValidationException("config is required");
        }
        validateBaseUrl(config.get("baseUrl"));
        if (webhookEnabled(config)) {
            validateWebhook(config);
        }
        validateOutboundAuth(config);
        validateContractModes(config);
        validateUiReads(config);
        Map<String, String> instanceHeaders = validateCustomHeaders(config.get("customHeaders"));
        // D-HTTP-BASIC / D-HTTP-INSTANCE-HEADERS / D-HTTP-STATIC-AUTH-BASEURL : sans baseUrl l'URL est libre,
        // les secrets d'instance fuiraient vers l'hôte choisi à chaque appel.
        boolean hasBaseUrl = stringOr(config.get("baseUrl"), null) != null;
        String authMode = stringOr(config.get("authMode"), STATIC_HEADER);
        if (!hasBaseUrl && BASIC.equals(authMode)) {
            throw new ConnectorValidationException("BASIC requires baseUrl so credentials cannot leave the base host");
        }
        if (!hasBaseUrl && !instanceHeaders.isEmpty()) {
            throw new ConnectorValidationException(
                    "customHeaders requires baseUrl so headers cannot leave the base host; to clear, send {}");
        }
        if (!hasBaseUrl && sendsStaticAuthHeaderValue(config)) {
            // Le message ne répète jamais la valeur : elle est secrète (registre §196).
            throw new ConnectorValidationException("authHeaderValue requires baseUrl so the secret cannot leave "
                    + "the base host; set baseUrl and give a path instead of a url in processes and parcours");
        }
    }

    /**
     * Lectures exposées à l'interface : forme, bornes et codes de groupes contrôlés à l'enregistrement. Que l'opération existe, soit un
     * GET et déclare une réponse est contrôlé à l'appel, car le contrat peut changer après coup.
     */
    private void validateUiReads(Map<String, Object> config) {
        try {
            new UiReadsConfig(objectMapper).parse(config.get(UiReadsConfig.KEY));
        } catch (IllegalArgumentException e) {
            throw new ConnectorValidationException(e.getMessage());
        }
    }

    /** TODO §158 (D-CONTRACT-MODES) : politiques de validation du contrat, refusées à l'enregistrement si inconnues. */
    private static void validateContractModes(Map<String, Object> config) {
        for (String key : List.of("contractRequestMode", "contractResponseMode")) {
            try {
                be.myrmacta.domain.connector.contract.ContractMode.parse(config.get(key), be.myrmacta.domain.connector.contract.ContractMode.WARN);
            } catch (IllegalArgumentException e) {
                throw new ConnectorValidationException(key + " must be ENFORCE, WARN or OFF");
            }
        }
    }

    /** TODO §157 (D-HTTP-INSTANCE-HEADERS) : refus à l'enregistrement d'un {@code customHeaders} inutilisable. */
    private Map<String, String> validateCustomHeaders(Object raw) {
        try {
            return parseCustomHeaders(raw);
        } catch (IllegalArgumentException ex) {
            throw new ConnectorValidationException("customHeaders: " + ex.getMessage());
        }
    }

    /** Objet JSON {@code {"Nom":"valeur"}} ; vide ou absent = aucun en-tête. Mêmes contrôles que {@link #applyHeaders}. */
    private Map<String, String> parseCustomHeaders(Object raw) {
        if (raw == null || (raw instanceof String text && text.isBlank())) {
            return Map.of();
        }
        if (!(raw instanceof String json)) {
            throw new IllegalArgumentException("must be a JSON object");
        }
        if (json.length() > MAX_CUSTOM_HEADERS_JSON) {
            throw new IllegalArgumentException("is too large (at most " + MAX_CUSTOM_HEADERS_JSON + " characters)");
        }
        Object parsed;
        try {
            parsed = objectMapper.readValue(json, Object.class);
        } catch (JacksonException ex) {
            throw new IllegalArgumentException("is not valid JSON");
        }
        if (!(parsed instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("must be a JSON object");
        }
        if (map.size() > MAX_CUSTOM_HEADERS) {
            throw new IllegalArgumentException("accepts at most " + MAX_CUSTOM_HEADERS + " headers");
        }
        Map<String, String> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            String name = String.valueOf(entry.getKey()).strip();
            Object value = entry.getValue();
            if (value == null || value instanceof Map<?, ?> || value instanceof List<?>) {
                throw new IllegalArgumentException("header " + name + " must have a text value");
            }
            checkHeader(name, String.valueOf(value));
            checkInstanceValue(name, String.valueOf(value));
            String lower = name.toLowerCase(Locale.ROOT);
            if ("host".equals(lower) || "authorization".equals(lower)) {
                throw new IllegalArgumentException("header " + name + " is not allowed (use authMode for authentication)");
            }
            if (result.keySet().stream().anyMatch(n -> n.equalsIgnoreCase(name))) {
                throw new IllegalArgumentException("header " + name + " is duplicated");
            }
            result.put(name, String.valueOf(value));
        }
        return result;
    }

    /** TODO §112 (D-ORCH-SERVICE-ONLY) : absent = vrai (comportement d'avant) ; seul un faux explicite le coupe. */
    private static boolean webhookEnabled(Map<String, Object> config) {
        Object value = config.get(ConnectorInstanceData.WEBHOOK_ENABLED);
        if (value == null || value instanceof Boolean) {
            return !Boolean.FALSE.equals(value);
        }
        String text = String.valueOf(value).strip().toLowerCase(Locale.ROOT);
        return switch (text) {
            case "", "true" -> true;
            case "false" -> false;
            default -> throw new ConnectorValidationException("webhookEnabled must be true or false");
        };
    }

    /** TODO §112 (D-ORCH-BASEURL) : https public (garde SSRF), sans identifiants, requête ni fragment. */
    private void validateBaseUrl(Object raw) {
        if (raw == null || String.valueOf(raw).isBlank()) {
            return;
        }
        String text = String.valueOf(raw).strip();
        URI uri;
        try {
            uri = new URI(text);
        } catch (java.net.URISyntaxException ex) {
            throw new ConnectorValidationException("baseUrl is not a valid URL");
        }
        if (uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null
                || uri.getHost() == null) {
            throw new ConnectorValidationException("baseUrl must be scheme://host[:port][/path], without credentials, "
                    + "query or fragment");
        }
        try {
            outboundUrlGuard.assertSafe(text);
        } catch (IllegalArgumentException ex) {
            throw new ConnectorValidationException("baseUrl is not an acceptable https endpoint");
        }
    }

    private static void validateWebhook(Map<String, Object> config) {
        Object authType = config.get("webhookAuthType");
        if (authType == null) {
            throw new ConnectorValidationException("webhookAuthType is required");
        }
        String auth = String.valueOf(authType);
        if ("IP_ALLOWLIST".equals(auth)) {
            throw new ConnectorValidationException("IP_ALLOWLIST is not supported in V1");
        }
        try {
            WebhookAuthType.valueOf(auth);
        } catch (IllegalArgumentException ex) {
            throw new ConnectorValidationException("Unsupported webhookAuthType: " + auth);
        }
        WebhookSecretPolicy.validate(requireString(config, "webhookSecret"));
        requireString(config, "processKey");
        requireString(config, "dossierTypeCode");
    }

    private void validateOutboundAuth(Map<String, Object> config) {
        String mode = stringOr(config.get("authMode"), STATIC_HEADER);
        if (STATIC_HEADER.equals(mode)) {
            return;
        }
        if (BASIC.equals(mode)) {
            String user = requireString(config, "basicUsername");
            if (user.indexOf(':') >= 0 || hasControlCharacter(user)) {
                throw new ConnectorValidationException(
                        "basicUsername must not contain ':' or a control character");
            }
            requireString(config, "basicPassword");
            return;
        }
        if (!OAuth2TokenProvider.MODE.equals(mode)) {
            throw new ConnectorValidationException("Unsupported authMode: " + mode);
        }
        String tokenUrl = requireString(config, "oauthTokenUrl");
        try {
            outboundUrlGuard.assertSafe(tokenUrl);
        } catch (IllegalArgumentException ex) {
            throw new ConnectorValidationException("oauthTokenUrl is not an acceptable https endpoint");
        }
        requireString(config, "oauthClientId");
        parseAllowedHosts(requireString(config, "oauthAllowedHosts"));
        String method = stringOr(config.get("oauthClientAuthMethod"), OAuth2TokenProvider.METHOD_POST);
        switch (method) {
            case OAuth2TokenProvider.METHOD_POST, OAuth2TokenProvider.METHOD_BASIC ->
                requireString(config, "oauthClientSecret");
            case OAuth2TokenProvider.METHOD_JWT -> {
                requireString(config, "oauthPrivateKey");
                String thumbprint = requireString(config, "oauthCertThumbprint").replace(":", "").trim();
                if (!thumbprint.matches("(?i)[0-9a-f]{40}|[0-9a-f]{64}")) {
                    throw new ConnectorValidationException(
                            "oauthCertThumbprint must be a hexadecimal SHA-1 (40) or SHA-256 (64) thumbprint");
                }
            }
            default -> throw new ConnectorValidationException("Unsupported oauthClientAuthMethod: " + method);
        }
    }

    @Override
    public List<WorkflowTriggerEvent> onEvent(ConnectorInstanceData instance, Object rawPayload) {
        Objects.requireNonNull(instance, "instance");
        Map<String, Object> mapping = asMap(instance.config().get("mapping"));
        String itemsPath = stringOr(mapping.get("itemsPath"), "$");

        List<Object> items;
        if (rawPayload instanceof List<?> listPayload) {
            items = new ArrayList<>(listPayload);
        } else {
            items = mapper.readItems(rawPayload == null ? Map.of() : rawPayload, itemsPath);
        }

        String defaultProcessKey = stringOr(instance.config().get("processKey"), null);
        String defaultType = stringOr(instance.config().get("dossierTypeCode"), null);
        Map<String, Object> fieldPaths = asMap(mapping.get("fields"));
        Map<String, Object> variablePaths = asMap(mapping.get("variables"));
        String existingRefPath = stringOr(mapping.get("existingDossierReferencePath"), null);
        String processKeyPath = stringOr(mapping.get("processKeyPath"), null);
        String typePath = stringOr(mapping.get("dossierTypeCodePath"), null);

        List<WorkflowTriggerEvent> events = new ArrayList<>();
        for (Object item : items) {
            Map<String, Object> fields = mapPaths(item, fieldPaths);
            Map<String, Object> variables = mapPaths(item, variablePaths);
            String processKey = processKeyPath == null
                    ? defaultProcessKey
                    : stringOr(mapper.read(item, processKeyPath), defaultProcessKey);
            String dossierType = typePath == null
                    ? defaultType
                    : stringOr(mapper.read(item, typePath), defaultType);
            String existingRef =
                    existingRefPath == null ? null : stringOr(mapper.read(item, existingRefPath), null);
            if (processKey == null || processKey.isBlank()) {
                throw new ConnectorValidationException("processKey is required for trigger event");
            }
            events.add(new WorkflowTriggerEvent(processKey, dossierType, fields, variables, existingRef));
        }
        return List.copyOf(events);
    }

    /**
     * TODO §112 (revue M4) : appelée depuis un process, une instance à {@code baseUrl} n'accepte que l'entrée construite
     * par l'attribut littéral {@code connectorRequest} ; la variable {@code connectorInput}, qu'un utilisateur peut poser à
     * une complétion de tâche, ne la pilote pas (sinon : n'importe quel chemin et {@code DELETE} avec ses identifiants).
     * Un appel direct (admin, M2M) et une instance sans {@code baseUrl} gardent le comportement d'avant.
     */
    @Override
    public Map<String, Object> execute(
            ConnectorInstanceData instance, Map<String, Object> inputParams, ConnectorCallContext context) {
        Objects.requireNonNull(instance, "instance");
        if (context != null && context.fromProcess() && !context.requestBuiltByProcess()
                && stringOr(instance.config().get("baseUrl"), null) != null) {
            throw new IllegalArgumentException("from a process, a connector with a baseUrl only accepts a request built "
                    + "by the literal flowable:connectorRequest attribute, not the connectorInput variable");
        }
        return execute(instance, inputParams);
    }

    @Override
    public Map<String, Object> execute(ConnectorInstanceData instance, Map<String, Object> inputParams) {
        Objects.requireNonNull(inputParams, "inputParams");
        // TODO §196 (D-HTTP-STATIC-AUTH-BASEURL) : instance enregistrée avant la règle — le refus vient avant toute
        // résolution DNS (donc toute connexion) et la requête n'est jamais envoyée sans son en-tête d'authentification.
        assertInstanceSecretsHaveBaseHost(instance);
        String method = parseMethod(inputParams);
        Object body = inputParams.get("body");
        if (body != null && BODYLESS_METHODS.contains(method)) {
            throw new IllegalArgumentException(method + " does not support a body");
        }
        String urlString = targetUrl(instance.config(), inputParams);

        OutboundUrlGuard.PinnedEndpoint pinned = outboundUrlGuard.resolveSafe(urlString);
        byte[] requestBody = body == null ? new byte[0] : serializeBody(body).getBytes(StandardCharsets.UTF_8);
        boolean oauth = OAuth2TokenProvider.MODE.equals(stringOr(instance.config().get("authMode"), STATIC_HEADER));
        if (oauth) {
            assertHostAllowed(instance.config(), pinned.originalHost());
        }

        HttpCallResponse response = call(instance, inputParams, urlString, pinned, method, requestBody, oauth);
        if (oauth && response.status() == 401) {
            // Jeton révoqué ou expiré côté IdP avant l'heure annoncée : un nouveau jeton, un seul nouvel essai.
            if (tokenProvider.invalidate(instance)) {
                response = call(instance, inputParams, urlString, pinned, method, requestBody, true);
            }
        }
        byte[] responseBytes = response.body().getBytes(StandardCharsets.UTF_8);
        if (responseBytes.length > connectorProperties.http().maxResponseBytes()) {
            throw new IllegalStateException("http-rest response exceeds maxResponseBytes");
        }
        return Map.of("status", response.status(), "body", response.body());
    }

    /**
     * TODO §196 (D-HTTP-STATIC-AUTH-BASEURL) — garde d'exécution pour une instance enregistrée avant la règle
     * d'enregistrement : sans {@code baseUrl}, un secret d'instance (`authHeaderValue` pour tout mode ni OAuth2 ni
     * BASIC, identifiants BASIC, en-têtes {@code customHeaders}) partirait vers l'URL libre donnée à chaque appel. L'appel échoue avant
     * toute résolution DNS plutôt que d'envoyer la requête sans son en-tête. OAuth2 n'est pas concerné : son jeton ne
     * part que vers {@code oauthAllowedHosts} (§77). Une instance sans secret d'instance garde le comportement d'avant
     * (URL absolue, `Authorization` de l'appelant transmis) et le webhook entrant n'est pas bloqué.
     */
    private void assertInstanceSecretsHaveBaseHost(ConnectorInstanceData instance) {
        Map<String, Object> config = instance.config();
        if (stringOr(config.get("baseUrl"), null) != null) {
            return;
        }
        String mode = stringOr(config.get("authMode"), STATIC_HEADER);
        boolean instanceHeaders = !parseCustomHeaders(config.get("customHeaders")).isEmpty();
        if (sendsStaticAuthHeaderValue(config) || BASIC.equals(mode) || instanceHeaders) {
            throw new IllegalStateException("http-rest: this connector instance sends an authentication header or "
                    + "static headers but has no baseUrl, so they would go to the URL given by each call; "
                    + "set baseUrl in the connector configuration (and a path instead of a url in processes)");
        }
    }

    /**
     * TODO §196 (D-HTTP-STATIC-AUTH-BASEURL) — l'instance envoie son {@code authHeaderValue} statique pour tout mode
     * qui n'est ni OAuth2 ni BASIC (nom de mode hérité ou inconnu compris, comme {@code call} le fait). Validation,
     * garde d'exécution et envoi partagent ce seul prédicat pour ne pas diverger : ce qu'il couvre à l'envoi est
     * exactement ce qui exige un {@code baseUrl}.
     */
    private static boolean sendsStaticAuthHeaderValue(Map<String, Object> config) {
        String mode = stringOr(config.get("authMode"), STATIC_HEADER);
        return !OAuth2TokenProvider.MODE.equals(mode) && !BASIC.equals(mode)
                && config.get("authHeaderValue") instanceof String authValue && !authValue.isBlank();
    }

    /**
     * TODO §112 (D-ORCH-BASEURL) — URL appelée. Sans {@code baseUrl} : {@code url} absolue (comportement d'avant), plus
     * {@code query}. Avec {@code baseUrl} : {@code url} refusée ; {@code path} relatif (gabarit {@code /a/{x}} dont chaque
     * {@code {x}} reçoit {@code pathParams.x} encodé comme <b>un seul segment</b>), puis {@code query} encodée. Le chemin ne
     * peut ni changer d'hôte ni remonter ({@code ..}) : l'en-tête d'authentification ne quitte pas l'hôte de base.
     */
    private static String targetUrl(Map<String, Object> config, Map<String, Object> input) {
        String baseUrl = stringOr(config.get("baseUrl"), null);
        Object url = input.get("url");
        Object path = input.get("path");
        Map<String, Object> pathParams = optionalMap(input.get("pathParams"), "pathParams", MAX_PATH_PARAMS);
        Map<String, Object> query = optionalMap(input.get("query"), "query", MAX_QUERY_PARAMS);
        String target;
        if (baseUrl == null) {
            if (path != null || !pathParams.isEmpty()) {
                throw new IllegalArgumentException("path requires the connector's baseUrl");
            }
            if (!(url instanceof String urlString)) {
                throw new IllegalArgumentException("url is required");
            }
            target = urlString;
        } else {
            if (url != null) {
                throw new IllegalArgumentException("url is not accepted when the connector has a baseUrl; give a path");
            }
            if (path != null && !(path instanceof String)) {
                throw new IllegalArgumentException("path must be a string");
            }
            String base = baseUrl.strip();
            while (base.endsWith("/")) {
                base = base.substring(0, base.length() - 1);
            }
            target = base + expandPath(path == null ? "" : (String) path, pathParams);
            assertSameOrigin(base, target);
        }
        target = appendQuery(target, query);
        if (target.length() > MAX_URL_CHARS) {
            throw new IllegalArgumentException("http-rest URL exceeds " + MAX_URL_CHARS + " characters");
        }
        return target;
    }

    private static String expandPath(String template, Map<String, Object> params) {
        if (template.length() > MAX_URL_CHARS) {
            throw new IllegalArgumentException("path exceeds " + MAX_URL_CHARS + " characters");
        }
        if (!template.isEmpty() && (!template.startsWith("/") || template.contains("//")
                || !PATH_TEMPLATE.matcher(template).matches())) {
            throw new IllegalArgumentException("path must be a relative path starting with a single / (letters, digits, "
                    + "-._~!$&'()*+,;=:@, %XX escapes and {name} placeholders; no //, query, fragment, space or backslash)");
        }
        assertNoDangerousEscapes(template);
        for (String segment : template.split("/", -1)) {
            if (!segment.isEmpty() && dotSegment(percentDecode(segment))) {
                throw new IllegalArgumentException("path must not contain . or .. segments");
            }
        }
        java.util.regex.Matcher matcher = PLACEHOLDER.matcher(template);
        StringBuilder out = new StringBuilder();
        java.util.Set<String> used = new java.util.HashSet<>();
        while (matcher.find()) {
            String name = matcher.group(1);
            if (!params.containsKey(name)) {
                throw new IllegalArgumentException("pathParams has no value for {" + name + "}");
            }
            String value = scalarText(params.get(name), "pathParams." + name);
            if (value.isBlank() || dotSegment(value)) {
                throw new IllegalArgumentException("pathParams." + name + " must not be empty, . or ..");
            }
            // Revue §112 (M2) : un identifiant ne contient ni barre ni contrôle ; encodé en %2F, un proxy qui décode puis
            // normalise ferait remonter l'appel au-dessus du chemin de base.
            if (value.indexOf('/') >= 0 || value.indexOf('\\') >= 0 || value.chars().anyMatch(Character::isISOControl)) {
                throw new IllegalArgumentException("pathParams." + name + " must not contain /, \\ or control characters");
            }
            used.add(name);
            matcher.appendReplacement(out, java.util.regex.Matcher.quoteReplacement(encode(value, "")));
        }
        matcher.appendTail(out);
        for (String name : params.keySet()) {
            if (!used.contains(name)) {
                throw new IllegalArgumentException("pathParams." + name + " has no {" + name + "} placeholder in path");
            }
        }
        return out.toString();
    }

    /**
     * Revue §112 (M2, seconde revue M-1 et bas 7) : un serveur ou un proxy peut traiter comme « .. » un segment suivi d'un
     * paramètre ({@code ..;x}), entouré d'espaces ({@code ..%20}) ou fait de trois points (IIS) : on retire le paramètre et
     * les espaces, puis on refuse tout segment fait seulement de points.
     */
    private static boolean dotSegment(String decoded) {
        int semicolon = decoded.indexOf(';');
        String bare = (semicolon >= 0 ? decoded.substring(0, semicolon) : decoded).strip();
        return !bare.isEmpty() && bare.chars().allMatch(c -> c == '.');
    }

    /** Décodage des {@code %XX} d'un segment (déjà validé), octet par octet en ISO-8859-1 : suffit pour repérer les points. */
    private static String percentDecode(String segment) {
        StringBuilder out = new StringBuilder(segment.length());
        int previous = -1;
        for (int i = 0; i < segment.length(); i++) {
            // Un indice qui recule (i += 2 devenu i -= 2, ou le pas de boucle inversé) ne termine plus.
            if (i <= previous) {
                throw new IllegalArgumentException("path must not contain . or .. segments");
            }
            previous = i;
            char c = segment.charAt(i);
            if (c == '%' && i + 2 < segment.length()) {
                out.append((char) Integer.parseInt(segment.substring(i + 1, i + 3), 16));
                i += 2;
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    /**
     * Revue §112 (M2) : dans un chemin écrit tel quel, une séquence {@code %XX} ne doit pas réintroduire ce que la forme
     * refuse — barre ({@code %2F}, {@code %5C}), point ({@code %2E}, qui formerait {@code ..} une fois décodé), point-virgule,
     * pourcent (double encodage) ni caractère de contrôle. Une valeur arbitraire passe par {@code pathParams}.
     */
    private static void assertNoDangerousEscapes(String template) {
        int previous = -1;
        for (int i = template.indexOf('%'); i >= 0; i = template.indexOf('%', i + 1)) {
            // indexOf à partir de i+1 ne peut pas revoir le même « % ». S'il le revoit, le curseur recule : on refuse
            // au lieu de boucler. Les chemins réels ne passent pas ici.
            if (i <= previous) {
                throw new IllegalArgumentException("path must not contain an encoded /, \\, ., ;, % or control character");
            }
            previous = i;
            int code = Integer.parseInt(template.substring(i + 1, i + 3), 16);
            // 0xC0/0xC1 : UTF-8 sur-long (%C0%AE vaut « . » pour un décodeur laxiste).
            if (code < 0x20 || code == 0x7F || code == 0xC0 || code == 0xC1 || "/\\.;%".indexOf(code) >= 0) {
                throw new IllegalArgumentException("path must not contain an encoded /, \\, ., ;, % or control character");
            }
        }
    }

    /** Défense en profondeur : le chemin validé ne peut pas changer de schéma, d'hôte ni de port. */
    private static void assertSameOrigin(String base, String target) {
        URI baseUri = URI.create(base);
        URI targetUri = URI.create(target);
        if (!Objects.equals(baseUri.getScheme(), targetUri.getScheme())
                || !Objects.equals(baseUri.getRawAuthority(), targetUri.getRawAuthority())
                || targetUri.getRawUserInfo() != null) {
            throw new IllegalArgumentException("path must stay on the connector's baseUrl");
        }
    }

    private static String appendQuery(String url, Map<String, Object> query) {
        if (query.isEmpty()) {
            return url;
        }
        int hash = url.indexOf('#');
        String fragment = hash < 0 ? "" : url.substring(hash);
        String base = hash < 0 ? url : url.substring(0, hash);
        StringBuilder out = new StringBuilder(base);
        char separator = base.contains("?") ? '&' : '?';
        for (Map.Entry<String, Object> entry : query.entrySet()) {
            if (entry.getKey() == null || entry.getKey().isBlank()) {
                throw new IllegalArgumentException("query parameter names must not be blank");
            }
            List<?> values = entry.getValue() instanceof List<?> list ? list : java.util.Collections.singletonList(entry.getValue());
            for (Object value : values) {
                out.append(separator).append(encode(entry.getKey(), QUERY_SAFE)).append('=')
                        .append(encode(scalarText(value, "query." + entry.getKey()), QUERY_SAFE));
                separator = '&';
            }
        }
        return out.append(fragment).toString();
    }

    /** Caractères laissés tels quels dans une requête (RFC 3986, hors {@code & = + # %}) : {@code $filter} reste lisible. */
    private static final String QUERY_SAFE = "$!'()*,;:@/";

    /** Encodage pour-cent strict : non réservés RFC 3986 plus {@code extraSafe} ; UTF-8 ; espace en {@code %20}. */
    private static String encode(String value, String extraSafe) {
        StringBuilder out = new StringBuilder();
        for (byte b : value.getBytes(StandardCharsets.UTF_8)) {
            char c = (char) (b & 0xFF);
            boolean unreserved = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '-' || c == '.' || c == '_' || c == '~';
            if (b >= 0 && (unreserved || extraSafe.indexOf(c) >= 0)) {
                out.append(c);
            } else {
                out.append('%').append(String.format("%02X", b & 0xFF));
            }
        }
        return out.toString();
    }

    private static String scalarText(Object value, String owner) {
        return switch (value) {
            case String text -> text;
            case Boolean bool -> bool.toString();
            // Revue §112 (B2) : un identifiant numérique de 16 chiffres ne s'écrit pas « 1.234E15 ».
            case Double d when d == Math.rint(d) && !d.isInfinite() -> java.math.BigDecimal.valueOf(d).toBigInteger().toString();
            case Float f when f == Math.rint(f) && !f.isInfinite() -> java.math.BigDecimal.valueOf(f).toBigInteger().toString();
            case java.math.BigDecimal d -> d.stripTrailingZeros().toPlainString();
            case Number n -> n.toString();
            case null -> throw new IllegalArgumentException(owner + " must not be null");
            default -> throw new IllegalArgumentException(owner + " must be a text, number or boolean");
        };
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> optionalMap(Object value, String name, int max) {
        if (value == null) {
            return Map.of();
        }
        if (!(value instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException(name + " must be a map");
        }
        if (map.size() > max) {
            throw new IllegalArgumentException(name + " has more than " + max + " entries");
        }
        return (Map<String, Object>) map;
    }

    private static final Pattern HOST_PATTERN =
            Pattern.compile("(\\*\\.)?[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)+");
    private static final Pattern NUMERIC_TLD = Pattern.compile(".*\\.[0-9]+");
    /** Domaines mutualisés dont les sous-domaines appartiennent à des tiers : jamais de joker dessus. */
    private static final Set<String> SHARED_HOSTING_SUFFIXES = Set.of(
            "azurewebsites.net", "cloudapp.azure.com", "cloudapp.net", "blob.core.windows.net", "trafficmanager.net",
            "azureedge.net", "herokuapp.com", "github.io", "vercel.app", "netlify.app", "amazonaws.com",
            "appspot.com", "onrender.com", "pages.dev", "workers.dev", "web.app", "firebaseapp.com");

    private static List<String> parseAllowedHosts(String raw) {
        List<String> hosts = new ArrayList<>();
        for (String part : raw.split(",")) {
            String host = part.trim().toLowerCase(Locale.ROOT);
            if (host.isEmpty()) {
                continue;
            }
            if (!HOST_PATTERN.matcher(host).matches() || NUMERIC_TLD.matcher(host).matches()) {
                throw new ConnectorValidationException(
                        "oauthAllowedHosts contains an invalid host name (a fully qualified name with at least two labels is required)");
            }
            if (host.startsWith("*.")) {
                String base = host.substring(2);
                if (!base.contains(".")) {
                    throw new ConnectorValidationException("oauthAllowedHosts: a wildcard needs a domain with at least two labels");
                }
                for (String shared : SHARED_HOSTING_SUFFIXES) {
                    if (base.equals(shared) || base.endsWith("." + shared)) {
                        throw new ConnectorValidationException(
                                "oauthAllowedHosts: a wildcard on the shared hosting domain " + shared + " is not allowed");
                    }
                }
            }
            hosts.add(host);
        }
        if (hosts.isEmpty()) {
            throw new ConnectorValidationException("oauthAllowedHosts must list at least one host");
        }
        return hosts;
    }

    /** Le jeton n'est jamais émis vers un hôte non déclaré : évite qu'une URL de process l'exfiltre. */
    private static void assertHostAllowed(Map<String, Object> config, String host) {
        String target = host == null ? "" : host.toLowerCase(Locale.ROOT);
        List<String> allowed;
        try {
            allowed = parseAllowedHosts(stringOr(config.get("oauthAllowedHosts"), ""));
        } catch (ConnectorValidationException ex) {
            throw new IllegalStateException("http-rest OAuth2 configuration is incomplete: oauthAllowedHosts");
        }
        for (String pattern : allowed) {
            if (pattern.startsWith("*.")) {
                // Un seul niveau : « *.crm.exemple.com » couvre « org.crm.exemple.com » mais pas « a.org.crm.exemple.com ».
                String suffix = pattern.substring(1);
                if (target.endsWith(suffix)) {
                    String label = target.substring(0, target.length() - suffix.length());
                    if (!label.isEmpty() && label.indexOf('.') < 0) {
                        return;
                    }
                }
            } else if (target.equals(pattern)) {
                return;
            }
        }
        throw new IllegalArgumentException("Host is not allowed for this connector's OAuth2 credentials");
    }

    private HttpCallResponse call(
            ConnectorInstanceData instance,
            Map<String, Object> inputParams,
            String targetUrl,
            OutboundUrlGuard.PinnedEndpoint pinned,
            String method,
            byte[] requestBody,
            boolean oauth) {
        Map<String, String> headers = new LinkedHashMap<>();
        boolean basic = BASIC.equals(stringOr(instance.config().get("authMode"), STATIC_HEADER));
        // TODO §196 : même prédicat que la validation et la garde d'exécution (sendsStaticAuthHeaderValue).
        String staticAuth = sendsStaticAuthHeaderValue(instance.config())
                ? (String) instance.config().get("authHeaderValue")
                : null;
        applyHeaders(headers, inputParams.get("headers"));
        if (oauth || basic || staticAuth != null) {
            // D-HTTP-AUTH-PRECEDENCE : l'authentification de l'instance prévaut toujours, quel que soit le mode ;
            // un Authorization de l'appelant (toute casse) est ignoré. Sans authentification d'instance, il passe.
            headers.keySet().removeIf(name -> "authorization".equalsIgnoreCase(name.trim()));
        }
        if (staticAuth != null) {
            headers.put("Authorization", staticAuth);
        }
        if (oauth) {
            headers.put("Authorization", "Bearer " + tokenProvider.accessToken(instance));
        } else if (basic) {
            String credentials = requireString(instance.config(), "basicUsername") + ":"
                    + requireString(instance.config(), "basicPassword");
            headers.put("Authorization", "Basic "
                    + Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8)));
        }
        // D-HTTP-INSTANCE-HEADERS : l'instance prime, un en-tête de même nom fourni par l'appelant est ignoré.
        Map<String, String> instanceHeaders = parseCustomHeaders(instance.config().get("customHeaders"));
        headers.keySet().removeIf(name -> instanceHeaders.keySet().stream().anyMatch(n -> n.equalsIgnoreCase(name.trim())));
        headers.putAll(instanceHeaders);
        headers.put("Host", pinned.originalHost());
        try {
            return httpSender.send(new HttpCallRequest(
                    targetUrl,
                    pinned.address(),
                    method,
                    requestBody,
                    headers,
                    connectorProperties.http().connectTimeout(),
                    connectorProperties.http().requestTimeout(),
                    pinned.originalHost(),
                    connectorProperties.http().maxResponseBytes()));
        } catch (IOException ex) {
            throw new IllegalStateException("http-rest call failed: " + ex.getMessage(), ex);
        }
    }

    private static String parseMethod(Map<String, Object> inputParams) {
        Object method = inputParams.get("method");
        if (method == null) {
            return "GET";
        }
        String normalized = String.valueOf(method).toUpperCase(Locale.ROOT);
        if (!SUPPORTED_METHODS.contains(normalized)) {
            throw new IllegalArgumentException("Unsupported method: " + method);
        }
        return normalized;
    }

    private String serializeBody(Object body) {
        if (body instanceof String text) {
            return text;
        }
        try {
            return objectMapper.writeValueAsString(body);
        } catch (JacksonException ex) {
            throw new IllegalStateException("Failed to serialize connector body: " + ex.getMessage(), ex);
        }
    }

    @SuppressWarnings("unchecked")
    private static void applyHeaders(Map<String, String> target, Object headers) {
        if (headers == null) {
            return;
        }
        if (!(headers instanceof Map<?, ?> headersMap)) {
            throw new IllegalArgumentException("headers must be a map");
        }
        for (Map.Entry<String, Object> entry : ((Map<String, Object>) headersMap).entrySet()) {
            String name = entry.getKey() == null ? "" : entry.getKey().strip();
            String value = String.valueOf(entry.getValue());
            checkHeader(name, value);
            if ("host".equalsIgnoreCase(name)) {
                continue;
            }
            target.put(name, value);
        }
    }

    /**
     * Contrôles communs d'un en-tête (appelant et instance). Revue §112 (B3) : nom conforme au token RFC 7230, valeur
     * sans caractère de contrôle (un CR seul passait). Seconde revue §112 (bas 3) : les en-têtes de cadrage et de
     * connexion appartiennent au client HTTP. {@code Host} n'est pas traité ici : chacun décide (ignoré ou refusé).
     */
    private static void checkHeader(String name, String value) {
        if (!HEADER_NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("header names must be RFC 7230 tokens");
        }
        if (hasControlCharacter(value)) {
            throw new IllegalArgumentException("header " + name + " contains a control character");
        }
        String lower = name.toLowerCase(Locale.ROOT);
        if (FRAMING_HEADERS.contains(lower) || lower.startsWith("proxy-")) {
            throw new IllegalArgumentException("header " + name + " is not allowed");
        }
    }

    /** En-têtes d'instance seulement : le client envoie « ? » pour un caractère non ASCII ; valeur bornée. */
    private static void checkInstanceValue(String name, String value) {
        if (value.chars().anyMatch(c -> c > 0x7E)) {
            throw new IllegalArgumentException("header " + name + " must be ASCII");
        }
        if (value.length() > MAX_CUSTOM_HEADER_VALUE) {
            throw new IllegalArgumentException("header " + name + " is too long (at most "
                    + MAX_CUSTOM_HEADER_VALUE + " characters)");
        }
    }

    private static boolean hasControlCharacter(String value) {
        return value.chars().anyMatch(c -> (c < 0x20 && c != '\t') || c == 0x7F);
    }

    private Map<String, Object> mapPaths(Object item, Map<String, Object> paths) {
        if (paths == null || paths.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : paths.entrySet()) {
            out.put(entry.getKey(), mapper.read(item, String.valueOf(entry.getValue())));
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        if (value instanceof Map<?, ?> map) {
            return (Map<String, Object>) map;
        }
        return Map.of();
    }

    private static String stringOr(Object value, String fallback) {
        if (value == null) {
            return fallback;
        }
        String text = String.valueOf(value);
        return text.isBlank() ? fallback : text;
    }

    private static String requireString(Map<String, Object> config, String key) {
        Object value = config.get(key);
        if (!(value instanceof String text) || text.isBlank()) {
            throw new ConnectorValidationException(key + " is required");
        }
        return text;
    }
}
