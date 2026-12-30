package be.myrmacta.infrastructure.connector.builtin;

import static org.assertj.core.api.Assertions.assertThat;

import be.myrmacta.domain.connector.model.ConnectorInstanceData;
import be.myrmacta.domain.connector.model.InboundAttachment;
import be.myrmacta.domain.connector.model.PollingTriggerConnector.EventDelivery;
import be.myrmacta.domain.connector.model.WorkflowTriggerEvent;
import be.myrmacta.domain.connector.port.out.ConnectorInstanceRepository;
import be.myrmacta.domain.document.port.out.DocumentStoragePort;
import be.myrmacta.domain.mailroom.model.EboxDossierBinding;
import be.myrmacta.domain.mailroom.model.EboxMessageFailure;
import be.myrmacta.domain.mailroom.model.EboxPartitionCheck;
import be.myrmacta.domain.mailroom.model.EboxTakenMessage;
import be.myrmacta.domain.mailroom.port.out.EboxPartitionNotices;
import be.myrmacta.domain.mailroom.port.out.EboxReadJournal;
import be.myrmacta.infrastructure.config.ConnectorProperties;
import be.myrmacta.infrastructure.config.InboundConnectorProperties;
import be.myrmacta.infrastructure.connector.mapping.SimpleJsonPathMapper;
import be.myrmacta.infrastructure.connector.builtin.EboxClient.Access;
import be.myrmacta.infrastructure.notification.OutboundUrlGuard;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * TODO §193 (issue #141, option A) — les mappings WireMock du faux serveur eBox de la démo
 * {@code exemples/digital-mail-room/ebox/} servent le connecteur réel, sans Docker : un petit lecteur charge les
 * mappings (méthode, chemin, en-têtes, paramètres de requête, corps), les sert par le {@link HttpServer} du JDK — comme
 * {@code FakeEboxServer} — et le connecteur {@code ebox-inbound} tourne dessus avec son vrai client HTTP et son vrai
 * fournisseur de jeton (OAuth v5 {@code PRIVATE_KEY_JWT}). Un mapping qui dérive du contrat attendu par le connecteur
 * (chemin, paramètre, en-tête, forme de réponse) fait échouer ce test, donc la construction. La boucle locale en
 * {@code http} est celle que la plateforme ouvre en profil {@code local} (TODO §132) : aucune garde n'est contournée.
 */
class EboxDemoWiremockMappingsTest {

    private static final Path EXAMPLE = Path.of("exemples", "digital-mail-room");
    private static final Path MAPPINGS = EXAMPLE.resolve("ebox/wiremock/mappings");
    private static final Path FILES = EXAMPLE.resolve("ebox/wiremock/__files");
    private static final String DEMO_BASE = "http://localhost:18091";

    /** Comme WireMock : le lecteur refuse une propriété inconnue, une faute de frappe dans un mapping fait échouer. */
    private static final ObjectMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();
    private static String privateKeyPem;

    private final List<Mapping> mappings = new ArrayList<>();
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final List<String> unmatched = new CopyOnWriteArrayList<>();
    private final List<String> tokenBodies = new CopyOnWriteArrayList<>();
    private final Map<String, String> authorizations = new LinkedHashMap<>();
    private final MemoryJournal journal = new MemoryJournal();
    private HttpServer server;
    private String base;
    private EboxInboundConnector connector;
    private HttpEboxClient client;

    @BeforeAll
    static void key() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        privateKeyPem = "-----BEGIN PRIVATE KEY-----\n"
                + Base64.getMimeEncoder().encodeToString(generator.generateKeyPair().getPrivate().getEncoded())
                + "\n-----END PRIVATE KEY-----\n";
    }

    @BeforeEach
    void start() throws IOException {
        assertThat(MAPPINGS).as("mappings WireMock du faux serveur eBox de la démo").isDirectory();
        try (var files = Files.list(MAPPINGS)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".json")).sorted().toList()) {
                mappings.add(JSON.readValue(file.toFile(), Mapping.class));
            }
        }
        assertThat(mappings).as("mappings du faux serveur eBox").isNotEmpty();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
        base = "http://localhost:" + server.getAddress().getPort();
        // Comme la démo (profil local, TODO §132) : la boucle locale en http est permise, rien d'autre n'est relâché.
        OutboundUrlGuard guard = new OutboundUrlGuard(true);
        ConnectorProperties properties = new ConnectorProperties(null, null, null, null, null, null);
        client = new HttpEboxClient(guard, JSON, Duration.ofSeconds(5), Duration.ofSeconds(5), Duration.ofSeconds(20));
        OAuth2TokenProvider tokens = new OAuth2TokenProvider(guard, JSON, properties, PinnedHttpClient.sender(),
                Clock.systemUTC());
        connector = new EboxInboundConnector(client, journal, new MemoryNotices(), new MemoryInstances(),
                new SimpleJsonPathMapper(), JSON, guard, InboundConnectorProperties.defaults(), tokens,
                org.springframework.transaction.support.TransactionOperations.withoutTransaction(), storage(),
                Clock.systemUTC());
    }

    @AfterEach
    void stop() {
        server.stop(0);
        // Comme WireMock : une requête qu'aucun mapping ne sert n'est pas tolérée — le connecteur verrait un 404.
        assertThat(unmatched).as("requêtes sans mapping correspondant").isEmpty();
    }

    /** Le lecteur des mappings : le sous-ensemble de WireMock utilisé par le faux serveur de la démo. */
    record Mapping(String name, Request request, Response response) {}

    record Request(String method, String urlPath, Map<String, Matcher> headers, Map<String, Matcher> queryParameters,
            List<BodyPattern> bodyPatterns) {}

    record Matcher(String equalTo) {}

    record BodyPattern(String contains) {}

    record Response(int status, Map<String, String> headers, JsonNode jsonBody, String body, String bodyFileName,
            List<String> transformers) {}

    private void handle(HttpExchange exchange) throws IOException {
        String method = exchange.getRequestMethod();
        String path = exchange.getRequestURI().getRawPath();
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        requests.add(method + " " + path);
        if (path.endsWith("/oauth/v5/token")) {
            tokenBodies.add(body);
        }
        exchange.getRequestHeaders().forEach((name, values) -> authorizations.put(name.toLowerCase(), values.getFirst()));
        Map<String, String> query = params(exchange.getRequestURI().getRawQuery());
        Mapping matched = null;
        for (Mapping mapping : mappings) {
            if (matches(mapping.request(), method, path, query, exchange, body)) {
                matched = mapping;
                break;
            }
        }
        if (matched == null) {
            unmatched.add(method + " " + path + (exchange.getRequestURI().getRawQuery() == null ? "" : "?" + exchange.getRequestURI().getRawQuery()));
            send(exchange, 404, "application/problem+json", "{}".getBytes(StandardCharsets.UTF_8));
            return;
        }
        byte[] out = body(matched.response());
        String type = matched.response().headers() == null ? "application/json"
                : matched.response().headers().getOrDefault("Content-Type", "application/json");
        send(exchange, matched.response().status(), type, out);
    }

    private byte[] body(Response response) throws IOException {
        byte[] out;
        if (response.bodyFileName() != null) {
            return Files.readAllBytes(FILES.resolve(response.bodyFileName()));
        }
        out = response.jsonBody() != null ? JSON.writeValueAsBytes(response.jsonBody())
                : response.body() == null ? new byte[0] : response.body().getBytes(StandardCharsets.UTF_8);
        if (response.transformers() != null && response.transformers().contains("response-template")) {
            // Le seul gabarit employé : l'URL du registre de messages rendue vers celui qui appelle.
            String rendered = new String(out, StandardCharsets.UTF_8)
                    .replace("{{request.host}}", "localhost")
                    .replace("{{request.port}}", String.valueOf(server.getAddress().getPort()));
            out = rendered.getBytes(StandardCharsets.UTF_8);
        }
        return out;
    }

    private boolean matches(Request request, String method, String path, Map<String, String> query, HttpExchange exchange,
            String body) {
        if (request == null || !method.equalsIgnoreCase(request.method()) || !path.equals(request.urlPath())) {
            return false;
        }
        if (request.headers() != null) {
            for (Map.Entry<String, Matcher> header : request.headers().entrySet()) {
                String value = exchange.getRequestHeaders().getFirst(header.getKey());
                if (value == null || !value.equals(header.getValue().equalTo())) {
                    return false;
                }
            }
        }
        if (request.queryParameters() != null) {
            for (Map.Entry<String, Matcher> expected : request.queryParameters().entrySet()) {
                if (!expected.getValue().equalTo().equals(query.get(expected.getKey()))) {
                    return false;
                }
            }
        }
        if (request.bodyPatterns() != null) {
            for (BodyPattern pattern : request.bodyPatterns()) {
                if (!body.contains(pattern.contains())) {
                    return false;
                }
            }
        }
        return true;
    }

    private static Map<String, String> params(String query) {
        Map<String, String> params = new LinkedHashMap<>();
        if (query != null) {
            for (String pair : query.split("&")) {
                int eq = pair.indexOf('=');
                if (eq > 0) {
                    params.put(pair.substring(0, eq), URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
                }
            }
        }
        return params;
    }

    private static void send(HttpExchange exchange, int status, String type, byte[] body) throws IOException {
        exchange.getResponseHeaders().add("Content-Type", type);
        exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }

    /** La configuration de démo, lue comme l'administrateur la saisit : seuls l'adresse et les secrets changent. */
    private Map<String, Object> demoConfig() throws IOException {
        JsonNode example = JSON.readTree(EXAMPLE.resolve("config/connecteur-ebox-demo.exemple.json").toFile());
        Map<String, Object> config = JSON.convertValue(example.get("config"), new TypeReference<Map<String, Object>>() {});
        for (String key : List.of("registryUrl", "oauthTokenUrl", "partitionApiUrl")) {
            config.put(key, String.valueOf(config.get(key)).replace(DEMO_BASE, base));
        }
        config.put("oauthClientId", "commune-demo");
        config.put("oauthPrivateKey", privateKeyPem);
        config.put("oauthCertThumbprint", "ab".repeat(32));
        return config;
    }

    private List<WorkflowTriggerEvent> poll(Map<String, Object> config) {
        List<WorkflowTriggerEvent> events = new ArrayList<>();
        ConnectorInstanceData instance = new ConnectorInstanceData(
                UUID.fromString("00000000-0000-0000-0000-0000000000eb"), "t1", "eBox démo", "ebox-inbound", true, config);
        connector.poll(instance, events::add);
        return events;
    }

    // --- lecture ----------------------------------------------------------------------------------------------------

    @Test
    void theDemoMappingsServeTheRealConnectorPoll() throws IOException {
        List<WorkflowTriggerEvent> events = poll(demoConfig());

        assertThat(events).as("un message de démonstration devient un courrier").hasSize(1);
        WorkflowTriggerEvent event = events.getFirst();
        assertThat(event.processKey()).isEqualTo("triCourrier");
        assertThat(event.dossierTypeCode()).isEqualTo("COURRIER");
        assertThat(event.dossierFields()).containsEntry("canal", "EBOX")
                .containsEntry("expediteur", "0123456789")
                .containsEntry("objet", "Avis de cotisation — 4e trimestre 2026")
                .containsEntry("texte", "Veuillez trouver l'avis de cotisation du 4e trimestre 2026 en pièce jointe.");
        assertThat(event.variables())
                .containsEntry("eboxMessageId", "demo-avis-cotisation")
                .containsEntry("eboxRegistre", "socsec_v3")
                .containsEntry("eboxPartition", "myrmacta")
                .containsEntry("eboxCorps", "Veuillez trouver l'avis de cotisation du 4e trimestre 2026 en pièce jointe.");
        assertThat(event.attachments()).hasSize(1);
        InboundAttachment attachment = event.attachments().getFirst();
        assertThat(attachment.filename()).isEqualTo("avis-cotisation-demo.pdf");
        assertThat(attachment.contentType()).isEqualTo("application/pdf");
        assertThat(attachment.content()).isEqualTo(Files.readAllBytes(FILES.resolve("avis-cotisation-demo.pdf")));

        // Le jeton OAuth v5 part bien avec une assertion signée (PRIVATE_KEY_JWT) et revient servir les registres.
        assertThat(tokenBodies).hasSize(1);
        assertThat(tokenBodies.getFirst()).contains("grant_type=client_credentials")
                .contains("client_assertion_type=urn%3Aietf%3Aparams%3Aoauth%3Aclient-assertion-type%3Ajwt-bearer")
                .contains("client_assertion=");
        assertThat(authorizations).containsEntry("authorization", "Bearer demo-ebox-token");
        assertThat(requests).contains(
                "GET /REST/ebox/enterprise/federation/documentProviderRegistry/v1/messageRegistries",
                "GET /REST/ebox/enterprise/messageRegistry/v3/ebox/messages",
                "GET /REST/ebox/enterprise/messageRegistry/v3/ebox/messages/demo-avis-cotisation/body",
                "GET /REST/ebox/enterprise/messageRegistry/v3/ebox/messages/demo-avis-cotisation/attachments/a-1/content",
                "GET /REST/ebox/enterprise/partition/v1/ebox/0212345678/partitions");

        // Lectures directes du client : l'API Partition et la relecture du message (rejeu du classement).
        Access access = new Access("demo-ebox-token", null);
        assertThat(client.partitions(base + "/REST/ebox/enterprise/partition/v1", access, "0212345678"))
                .containsExactly("myrmacta", "myrmacta-classement");
        Optional<JsonNode> reread = client.message(base + "/REST/ebox/enterprise/messageRegistry/v3", access,
                "demo-avis-cotisation");
        assertThat(reread).isPresent();
        assertThat(reread.orElseThrow().path("messageId").asString()).isEqualTo("demo-avis-cotisation");
        assertThat(reread.orElseThrow().path("subject").path("fr").asString())
                .isEqualTo("Avis de cotisation — 4e trimestre 2026");
        assertThat(reread.orElseThrow().path("sender").path("enterpriseNumber").asString()).isEqualTo("0123456789");
        assertThat(reread.orElseThrow().path("attachments").get(0).path("fileName").asString())
                .isEqualTo("avis-cotisation-demo.pdf");

        // Second passage : le journal empêche la reprise du même message.
        assertThat(poll(demoConfig())).isEmpty();
        assertThat(journal.taken).extracting(EboxTakenMessage::messageId).containsExactly("demo-avis-cotisation");
    }

    // --- actions et classement -------------------------------------------------------------------------------------

    @Test
    void theDemoMappingsServeTheActionAndMoveOperations() {
        String endpoint = base + "/REST/ebox/enterprise/messageRegistry/v3";
        Access access = new Access("demo-ebox-token", null);

        List<JsonNode> statuses = client.actionStatuses(endpoint, access, "demo-avis-cotisation");
        assertThat(statuses).hasSize(1);
        assertThat(statuses.getFirst().path("messageActionId").asString()).isEqualTo("act-1");
        assertThat(statuses.getFirst().path("isExecuted").asBoolean()).isFalse();

        client.markActionExecuted(endpoint, access, "demo-avis-cotisation", "act-1");
        client.moveToPartition(endpoint, access, "demo-avis-cotisation", "myrmacta-classement");
        assertThat(requests).contains(
                "PATCH /REST/ebox/enterprise/messageRegistry/v3/ebox/messages/demo-avis-cotisation/messageActions/act-1",
                "POST /REST/ebox/enterprise/messageRegistry/v3/ebox/messages/changePartition");
    }

    // --- doublures en mémoire, comme EboxInboundConnectorTest -------------------------------------------------------

    private static DocumentStoragePort storage() {
        return new DocumentStoragePort() {
            @Override
            public String store(String tenantId, String contentType, byte[] content) {
                return "ref";
            }

            @Override
            public byte[] retrieve(String tenantId, String storageRef) {
                throw new UnsupportedOperationException();
            }

            @Override
            public boolean exists(String tenantId, String storageRef) {
                return false;
            }

            @Override
            public void delete(String tenantId, String storageRef) {}
        };
    }

    private static final class MemoryNotices implements EboxPartitionNotices {
        private final Map<UUID, EboxPartitionCheck> stored = new HashMap<>();

        @Override
        public void save(UUID connectorInstanceId, EboxPartitionCheck check) {
            stored.put(connectorInstanceId, check);
        }

        @Override
        public void clear(UUID connectorInstanceId) {
            stored.remove(connectorInstanceId);
        }

        @Override
        public Optional<EboxPartitionCheck> find(UUID connectorInstanceId) {
            return Optional.ofNullable(stored.get(connectorInstanceId));
        }

        @Override
        public Map<UUID, EboxPartitionCheck> findByInstanceIds(Collection<UUID> connectorInstanceIds) {
            return Map.of();
        }
    }

    private static final class MemoryInstances implements ConnectorInstanceRepository {
        @Override
        public ConnectorInstanceData save(ConnectorInstanceData data) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<ConnectorInstanceData> findByIdAndTenantId(UUID id, String tenantId) {
            return Optional.empty();
        }

        @Override
        public Optional<ConnectorInstanceData> findByIdAndTenantIdIncludingDeleted(UUID id, String tenantId) {
            return Optional.empty();
        }

        @Override
        public List<ConnectorInstanceData> listByTenantId(String tenantId) {
            return List.of();
        }

        @Override
        public void softDelete(UUID id, String tenantId) {
            throw new UnsupportedOperationException();
        }
    }

    private static final class MemoryJournal implements EboxReadJournal {
        final List<EboxTakenMessage> taken = new ArrayList<>();
        final Map<String, LocalDate> cursors = new HashMap<>();

        @Override
        public Set<String> alreadyTaken(String tenantId, String enterpriseNumber, String registryId,
                Collection<String> messageIds) {
            Set<String> found = new HashSet<>();
            for (EboxTakenMessage message : taken) {
                if (message.enterpriseNumber().equals(enterpriseNumber) && message.registryId().equals(registryId)
                        && messageIds.contains(message.messageId())) {
                    found.add(message.messageId());
                }
            }
            return found;
        }

        @Override
        public Optional<EboxTakenMessage> taken(String tenantId, String enterpriseNumber, String registryId,
                String messageId) {
            return taken.stream().filter(message -> message.messageId().equals(messageId)).findFirst();
        }

        @Override
        public boolean recordTaken(EboxTakenMessage message) {
            taken.add(message);
            return true;
        }

        @Override
        public Optional<EboxDossierBinding> bindingOf(String tenantId, UUID dossierId) {
            return Optional.empty();
        }

        @Override
        public void copyBinding(String tenantId, UUID sourceDossierId, UUID targetDossierId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void recordFailure(String tenantId, UUID connectorInstanceId, String enterpriseNumber,
                String registryId, String messageId, String reason, Instant at) {}

        @Override
        public void clearFailure(String tenantId, UUID connectorInstanceId, String registryId, String messageId) {}

        @Override
        public List<EboxMessageFailure> failures(String tenantId, UUID connectorInstanceId, int limit) {
            return List.of();
        }

        @Override
        public Optional<LocalDate> readUntil(UUID connectorInstanceId, String registryId, String partition) {
            return Optional.ofNullable(cursors.get(connectorInstanceId + "/" + registryId + "/" + partition));
        }

        @Override
        public void advance(UUID connectorInstanceId, String registryId, String partition, LocalDate readUntil) {
            cursors.merge(connectorInstanceId + "/" + registryId + "/" + partition, readUntil,
                    (a, b) -> a.isAfter(b) ? a : b);
        }
    }
}
