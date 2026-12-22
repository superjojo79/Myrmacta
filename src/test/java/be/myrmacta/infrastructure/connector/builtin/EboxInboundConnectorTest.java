package be.myrmacta.infrastructure.connector.builtin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.domain.connector.model.ConnectorCallContext;
import be.myrmacta.domain.connector.model.ConnectorCapability;
import be.myrmacta.domain.connector.model.ConnectorInstanceData;
import be.myrmacta.domain.connector.model.ConnectorValidationException;
import be.myrmacta.domain.connector.model.PollingTriggerConnector.EventDelivery;
import be.myrmacta.domain.connector.model.PollingTriggerConnector.EventDelivery.Outcome;
import be.myrmacta.domain.connector.model.WorkflowTriggerEvent;
import be.myrmacta.domain.connector.port.out.ConnectorInstanceRepository;
import be.myrmacta.domain.mailroom.model.EboxPartitionCheck;
import be.myrmacta.domain.document.port.out.DocumentStoragePort;
import be.myrmacta.domain.mailroom.model.EboxDossierBinding;
import be.myrmacta.domain.mailroom.model.EboxMessageFailure;
import be.myrmacta.domain.mailroom.model.EboxTakenMessage;
import be.myrmacta.domain.mailroom.port.out.EboxPartitionNotices;
import be.myrmacta.domain.mailroom.port.out.EboxReadJournal;
import be.myrmacta.infrastructure.config.ConnectorProperties;
import be.myrmacta.infrastructure.config.InboundConnectorProperties;
import be.myrmacta.infrastructure.connector.mapping.SimpleJsonPathMapper;
import be.myrmacta.infrastructure.notification.OutboundUrlGuard;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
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
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.UnexpectedRollbackException;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionOperations;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** TODO §150 — lecture de l'eBox Enterprise : validation, partitions dédiées, journal, curseur, registres, jeton. */
class EboxInboundConnectorTest {

    private static final String REGISTRY = "https://services.socialsecurity.be/REST/ebox/enterprise/federation/documentProviderRegistry/v1";
    private static final String ENDPOINT = "https://services.socialsecurity.be/REST/ebox/enterprise/messageRegistry/v3";
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 20);
    private static String privateKeyPem;

    private final ObjectMapper json = JsonMapper.builder().build();
    private final FakeEbox ebox = new FakeEbox();
    private final MemoryJournal journal = new MemoryJournal();
    private final MemoryNotices notices = new MemoryNotices();
    private ListAppender<ILoggingEvent> logs;
    private Level previousLogLevel;
    private final List<ConnectorInstanceData> instances = new ArrayList<>();
    private static final UUID DOSSIER = UUID.fromString("00000000-0000-0000-0000-0000000000d1");

    private final List<String> tokenRequests = new ArrayList<>();
    private final List<String> purged = new ArrayList<>();
    private final MutableClock clock = new MutableClock(Instant.parse("2026-11-20T09:00:00Z"));
    private EboxInboundConnector connector;

    @BeforeAll
    static void key() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        privateKeyPem = "-----BEGIN PRIVATE KEY-----\n"
                + Base64.getMimeEncoder().encodeToString(generator.generateKeyPair().getPrivate().getEncoded())
                + "\n-----END PRIVATE KEY-----\n";
    }

    @BeforeEach
    void setUp() {
        connector = connector(InboundConnectorProperties.defaults());
        ebox.registries.add(registry("socsec_v3", ENDPOINT, "3.8", false, null, null));
        Logger logger = (Logger) LoggerFactory.getLogger(EboxInboundConnector.class);
        previousLogLevel = logger.getLevel();
        logger.setLevel(Level.WARN);
        logs = new ListAppender<>();
        logs.start();
        logger.addAppender(logs);
    }

    @AfterEach
    void detachLogs() {
        Logger logger = (Logger) LoggerFactory.getLogger(EboxInboundConnector.class);
        logger.detachAppender(logs);
        logger.setLevel(previousLogLevel);
    }

    private EboxInboundConnector connector(InboundConnectorProperties inbound) {
        return connector(inbound, TransactionOperations.withoutTransaction());
    }

    /** Un rollback demandé par la prise en charge annule la transaction, au lieu d'être ignoré. */
    private EboxInboundConnector connector(InboundConnectorProperties inbound, TransactionOperations transactions) {
        OutboundUrlGuard guard = new OutboundUrlGuard(false, host -> new InetAddress[] {InetAddress.getByName("193.191.208.10")});
        HttpRestConnector.HttpSender tokenSender = request -> {
            tokenRequests.add(new String(request.body(), StandardCharsets.UTF_8));
            return new HttpRestConnector.HttpCallResponse(200,
                    "{\"access_token\":\"token-" + tokenRequests.size() + "\",\"token_type\":\"Bearer\",\"expires_in\":3600}");
        };
        OAuth2TokenProvider tokens = new OAuth2TokenProvider(guard, json, new ConnectorProperties(null, null, null, null, null, null),
                tokenSender, clock);
        return new EboxInboundConnector(ebox, journal, notices, new MemoryInstances(), new SimpleJsonPathMapper(), json, guard, inbound,
                tokens, transactions, storage(), clock);
    }

    private static TransactionOperations rejectingRollback() {
        return new TransactionOperations() {
            @Override
            public <T> T execute(TransactionCallback<T> action) {
                SimpleTransactionStatus status = new SimpleTransactionStatus();
                T result = action.doInTransaction(status);
                if (status.isRollbackOnly()) {
                    throw new UnexpectedRollbackException("rolled back");
                }
                return result;
            }
        };
    }

    private static Map<String, Object> config() {
        Map<String, Object> c = new HashMap<>();
        c.put("enterpriseNumber", "0212345678");
        c.put("partitions", "myrmacta, myrmacta-rh");
        c.put("registryUrl", REGISTRY);
        c.put("oauthTokenUrl", "https://services.socialsecurity.be/REST/oauth/v5/token");
        c.put("oauthClientId", "myrmacta-commune");
        c.put("oauthPrivateKey", privateKeyPem);
        c.put("oauthCertThumbprint", "a".repeat(40));
        c.put("processKey", "tri-courrier");
        c.put("dossierTypeCode", "COURRIER");
        c.put("defaultFields", Map.of("canal", "EBOX"));
        c.put("mapping", Map.of("fields", Map.of("objet", "$.message.subject.fr")));
        return c;
    }

    private static ConnectorInstanceData instance(Map<String, Object> config) {
        return new ConnectorInstanceData(UUID.fromString("00000000-0000-0000-0000-0000000000eb"), "t1", "eBox commune", "ebox-inbound", true,
                config);
    }

    private List<WorkflowTriggerEvent> poll(Map<String, Object> config) {
        List<WorkflowTriggerEvent> events = new ArrayList<>();
        connector.poll(instance(config), events::add);
        return events;
    }

    // --- validation -------------------------------------------------------------------------------------------------

    @Test
    void validConfigurationIsAccepted() {
        assertThatCode(() -> connector.validate(config())).doesNotThrowAnyException();
        assertThat(connector.getType()).isEqualTo("ebox-inbound");
        assertThat(connector.getConfigSchema()).extracting("name").contains("partitions", "enterpriseNumber", "registryUrl");
    }

    @Test
    void partitionsAreRequired() {
        Map<String, Object> config = config();
        config.put("partitions", " , ");
        assertThatThrownBy(() -> connector.validate(config)).isInstanceOf(ConnectorValidationException.class)
                .hasMessageContaining("partitions is required");
        config.remove("partitions");
        assertThatThrownBy(() -> connector.validate(config)).isInstanceOf(ConnectorValidationException.class);
    }

    @Test
    void invalidPartitionOrTooManyPartitionsAreRefused() {
        Map<String, Object> config = config();
        config.put("partitions", "ok, pas valide");
        assertThatThrownBy(() -> connector.validate(config)).hasMessageContaining("invalid partition");
        config.put("partitions", IntStream.range(0, 21).mapToObj(i -> "p" + i).collect(Collectors.joining(",")));
        assertThatThrownBy(() -> connector.validate(config)).hasMessageContaining("at most 20");
    }

    @Test
    void enterpriseNumberMustBeACbeNumber() {
        Map<String, Object> config = config();
        config.put("enterpriseNumber", "0212.345.678");
        assertThatCode(() -> connector.validate(config)).doesNotThrowAnyException();
        config.put("enterpriseNumber", "2212345678");
        assertThatThrownBy(() -> connector.validate(config)).hasMessageContaining("enterpriseNumber");
    }

    @Test
    void registryAndTokenUrlsMustBeOnAnAllowedDomain() {
        Map<String, Object> config = config();
        config.put("registryUrl", "https://ebox.example.org/registry");
        assertThatThrownBy(() -> connector.validate(config)).hasMessageContaining("registryUrl");
        config.put("registryUrl", "http://services.socialsecurity.be/registry");
        assertThatThrownBy(() -> connector.validate(config)).hasMessageContaining("registryUrl");
        config.put("registryUrl", REGISTRY);
        config.put("oauthTokenUrl", "https://evil-socialsecurity.be/token");
        assertThatThrownBy(() -> connector.validate(config)).hasMessageContaining("oauthTokenUrl");
    }

    @Test
    void onlyPrivateKeyJwtIsAccepted() {
        Map<String, Object> config = config();
        config.put("oauthClientAuthMethod", "CLIENT_SECRET_POST");
        assertThatThrownBy(() -> connector.validate(config)).hasMessageContaining("PRIVATE_KEY_JWT");
        config.remove("oauthClientAuthMethod");
        config.remove("oauthPrivateKey");
        assertThatThrownBy(() -> connector.validate(config)).hasMessageContaining("oauthPrivateKey");
    }

    @Test
    void lookbackAndLanguageAreBounded() {
        Map<String, Object> config = config();
        config.put("initialLookbackDays", 91);
        assertThatThrownBy(() -> connector.validate(config)).hasMessageContaining("initialLookbackDays");
        config.put("initialLookbackDays", 30);
        config.put("language", "en");
        assertThatThrownBy(() -> connector.validate(config)).hasMessageContaining("language");
    }

    // --- lecture ----------------------------------------------------------------------------------------------------

    @Test
    void aMessageBecomesOneMailWithItsAttachmentsAndPlatformVariables() {
        ebox.add("myrmacta", message("m-1", "myrmacta", "2026-11-19T08:00:00+01:00"));

        List<WorkflowTriggerEvent> events = poll(config());

        assertThat(events).hasSize(1);
        WorkflowTriggerEvent event = events.getFirst();
        assertThat(event.processKey()).isEqualTo("tri-courrier");
        assertThat(event.dossierTypeCode()).isEqualTo("COURRIER");
        assertThat(event.createWhenReferenceUnknown()).isTrue();
        assertThat(event.dossierFields()).containsEntry("canal", "EBOX").containsEntry("objet", "Avis de cotisation m-1");
        assertThat(event.variables())
                .containsEntry("eboxMessageId", "m-1")
                .containsEntry("eboxRegistre", "socsec_v3")
                .containsEntry("eboxPartition", "myrmacta")
                .containsEntry("eboxEntreprise", "0212345678")
                .containsEntry("eboxExpediteur", "0206731645")
                .containsEntry("eboxApplication", "onss-cotisations")
                .containsEntry("eboxTypeMessage", "avis")
                .containsEntry("eboxObjet", "Avis de cotisation m-1")
                .containsEntry("eboxRecuLe", "2026-11-19T08:00:00+01:00")
                .containsEntry("eboxRecommande", false)
                .containsEntry("eboxActionRequise", true)
                .containsEntry("eboxReponseAutorisee", false)
                .containsEntry("eboxCorps", "Veuillez trouver ci-joint votre avis.");
        assertThat(event.attachments()).singleElement().satisfies(attachment -> {
            assertThat(attachment.filename()).isEqualTo("avis-m-1.pdf");
            assertThat(attachment.contentType()).isEqualTo("application/pdf");
            assertThat(new String(attachment.content(), StandardCharsets.US_ASCII)).isEqualTo("%PDF-m-1/a-1");
        });
        assertThat(journal.taken).extracting(EboxTakenMessage::messageId).containsExactly("m-1");
        assertThat(journal.taken.getFirst().enterpriseNumber()).isEqualTo("0212345678");
    }

    @Test
    void everyListingIsFilteredOnAConfiguredPartitionAndNothingElseIsRead() {
        poll(config());

        assertThat(ebox.listedPartitions).containsExactlyInAnyOrder("myrmacta", "myrmacta-rh");
        assertThat(ebox.downloads).isEmpty();
    }

    @Test
    void aMessageOfAnotherPartitionReturnedByTheServerIsNeverOpened() {
        ebox.add("myrmacta", message("m-other", "comptabilite", "2026-11-19T08:00:00+01:00"));

        assertThat(poll(config())).isEmpty();
        assertThat(ebox.downloads).isEmpty();
        assertThat(ebox.bodies).isEmpty();
    }

    @Test
    void aConfiguredPartitionUnknownToTheEboxIsNotRead() {
        Map<String, Object> config = config();
        config.put("partitionApiUrl", "https://services.socialsecurity.be/REST/ebox/enterprise/partition/v1");
        ebox.knownPartitions = List.of("myrmacta");

        poll(config);

        assertThat(ebox.listedPartitions).containsOnly("myrmacta");
    }

    @Test
    void anUnavailablePartitionListRemovesNothing() {
        Map<String, Object> config = config();
        config.put("partitionApiUrl", "https://services.socialsecurity.be/REST/ebox/enterprise/partition/v1");
        ebox.partitionsUnavailable = true;

        poll(config);

        assertThat(ebox.listedPartitions).containsExactlyInAnyOrder("myrmacta", "myrmacta-rh");
    }

    @Test
    void anEmptyPartitionListRemovesNothing() {
        Map<String, Object> config = config();
        config.put("partitionApiUrl", "https://services.socialsecurity.be/REST/ebox/enterprise/partition/v1");
        ebox.knownPartitions = List.of();

        poll(config);

        assertThat(ebox.listedPartitions).containsExactlyInAnyOrder("myrmacta", "myrmacta-rh");
    }

    @Test
    void aRefusedTokenIsRenewedOnceForThePartitionCheck() {
        Map<String, Object> config = config();
        config.put("partitionApiUrl", "https://services.socialsecurity.be/REST/ebox/enterprise/partition/v1");
        ebox.knownPartitions = List.of("myrmacta");
        poll(config);
        // Un jeton n'est renouvelé de force qu'après quelques minutes (OAuth2TokenProvider).
        clock.set(clock.instant().plus(Duration.ofMinutes(5)));
        ebox.listedPartitions.clear();
        ebox.tokensSeen.clear();
        ebox.unauthorizedOnce = true;

        poll(config);

        assertThat(tokenRequests).hasSize(2);
        assertThat(ebox.tokensSeen.subList(0, 2)).containsExactly("token-1", "token-2");
        assertThat(ebox.listedPartitions).containsExactly("myrmacta");
    }

    @Test
    void thePartitionApiMustBeOnAnAllowedDomain() {
        Map<String, Object> config = config();
        config.put("partitionApiUrl", "https://evil.example.com/partition/v1");

        assertThatThrownBy(() -> connector.validate(config)).isInstanceOf(ConnectorValidationException.class)
                .hasMessageContaining("partitionApiUrl");
    }

    @Test
    void theRegisteredMailTypeIsExposed_notApplicableIsNotRegistered() {
        ObjectMapperNode qualified = message("m-q", "myrmacta", "2026-11-19T08:00:00+01:00");
        qualified.values.put("registeredMailType", "qualifiedRegisteredMailNotification");
        ObjectMapperNode plain = message("m-p", "myrmacta", "2026-11-19T09:00:00+01:00");
        plain.values.put("registeredMailType", "notApplicable");
        ebox.add("myrmacta", qualified);
        ebox.add("myrmacta", plain);

        List<WorkflowTriggerEvent> events = poll(config());

        assertThat(events.get(0).variables()).containsEntry("eboxRecommande", true)
                .containsEntry("eboxTypeRecommande", "qualifiedRegisteredMailNotification");
        assertThat(events.get(1).variables()).containsEntry("eboxRecommande", false).doesNotContainKey("eboxTypeRecommande");
    }

    @Test
    void aMessageWithoutPartitionIsTreatedAsForeign() {
        ObjectMapperNode message = message("m-main", "myrmacta", "2026-11-19T08:00:00+01:00");
        message.values.put("recipient", Map.of("eboxType", "enterprise", "enterpriseNumber", "0212345678"));
        ebox.add("myrmacta", message);

        assertThat(poll(config())).isEmpty();
        assertThat(ebox.downloads).isEmpty();
    }

    @Test
    void attachmentsBeyondTheMessageCapAreNamedNotKept() {
        connector = connector(new InboundConnectorProperties(20, 20_000L, 20_000, 10_485_760L, 30, 1_048_576L));
        ObjectMapperNode message = message("m-heavy", "myrmacta", "2026-11-19T08:00:00+01:00");
        message.attachment("a-2", "annexe.pdf", "application/pdf", 19.6);
        ebox.add("myrmacta", message);

        WorkflowTriggerEvent event = poll(config()).getFirst();

        assertThat(event.attachments()).extracting("filename").containsExactly("avis-m-heavy.pdf");
        assertThat(event.variables()).containsEntry("eboxPiecesNonImportees", List.of("annexe.pdf"));
    }

    @Test
    void aStuckCursorNeverWidensTheWindowBeyondTheMaximumLookback() {
        journal.cursors.put(cursorKey("myrmacta"), TODAY.minusDays(400));

        poll(config());

        assertThat(ebox.receivedAfter.getFirst()).isEqualTo(TODAY.minusDays(90));
    }

    @Test
    void aMessageAlreadyTakenIsNotDeliveredAgainEvenByAnotherInstance() {
        ebox.add("myrmacta", message("m-1", "myrmacta", "2026-11-19T08:00:00+01:00"));
        assertThat(poll(config())).hasSize(1);

        assertThat(poll(config())).isEmpty();

        List<WorkflowTriggerEvent> other = new ArrayList<>();
        connector.poll(new ConnectorInstanceData(UUID.randomUUID(), "t1", "eBox bis", "ebox-inbound", true, config()), other::add);
        assertThat(other).isEmpty();
        assertThat(journal.taken).hasSize(1);
    }

    @Test
    void aFailedDeliveryIsNotJournaledAndTheCursorStays() {
        ebox.add("myrmacta", message("m-1", "myrmacta", "2026-11-19T08:00:00+01:00"));
        EventDelivery failing = event -> {
            throw new IllegalStateException("database down");
        };

        connector.poll(instance(config()), failing);

        assertThat(journal.taken).isEmpty();
        assertThat(journal.failureRows).singleElement().extracting(EboxMessageFailure::reason).isEqualTo("IllegalStateException");
        assertThat(journal.cursors).doesNotContainKey(cursorKey("myrmacta"));
        assertThat(journal.cursors).containsEntry(cursorKey("myrmacta-rh"), TODAY);
        assertThat(poll(config())).hasSize(1);
    }

    @Test
    void theFirstPollReadsTheInitialWindowThenFromTheDayBeforeTheCursor() {
        poll(config());
        assertThat(ebox.receivedAfter).containsOnly(TODAY.minusDays(14));
        assertThat(journal.cursors).containsEntry(cursorKey("myrmacta"), TODAY);

        ebox.receivedAfter.clear();
        clock.set(Instant.parse("2026-11-23T09:00:00Z"));
        poll(config());
        assertThat(ebox.receivedAfter).containsOnly(TODAY.minusDays(1));
        assertThat(journal.cursors).containsEntry(cursorKey("myrmacta"), LocalDate.of(2026, 11, 23));
    }

    @Test
    void anEmptyRegistryDeliversNothing() {
        assertThat(poll(config())).isEmpty();
        assertThat(journal.taken).isEmpty();
    }

    @Test
    void aNewMessageIsCommittedSoTheCursorAdvances() {
        ebox.add("myrmacta", message("m-1", "myrmacta", "2026-11-19T08:00:00+01:00"));
        connector = connector(InboundConnectorProperties.defaults(), rejectingRollback());

        assertThat(poll(config())).extracting(event -> event.variables().get("eboxMessageId")).containsExactly("m-1");
        assertThat(journal.cursors).containsEntry(cursorKey("myrmacta"), TODAY);
    }

    @Test
    void aSingleMessageIsTakenExactlyOnce() {
        ebox.add("myrmacta", message("m-1", "myrmacta", "2026-11-19T08:00:00+01:00"));

        assertThat(poll(config())).extracting(event -> event.variables().get("eboxMessageId")).containsExactly("m-1");
        assertThat(journal.taken).extracting(EboxTakenMessage::messageId).containsExactly("m-1");
    }

    @Test
    void theCapPerPollLeavesTheRestForTheNextPollWithoutMovingTheCursor() {
        connector = connector(new InboundConnectorProperties(1, 26_214_400L, 20_000, 10_485_760L, 30, 1_048_576L));
        ebox.add("myrmacta", message("m-2", "myrmacta", "2026-11-19T09:00:00+01:00"));
        ebox.add("myrmacta", message("m-1", "myrmacta", "2026-11-19T08:00:00+01:00"));

        assertThat(poll(config())).extracting(event -> event.variables().get("eboxMessageId")).containsExactly("m-1");
        assertThat(journal.cursors).doesNotContainKey(cursorKey("myrmacta"));

        assertThat(poll(config())).extracting(event -> event.variables().get("eboxMessageId")).containsExactly("m-2");
    }

    @Test
    void aMessageLostToTheOtherInstanceRollsTheDeliveryBackAndIsNotJournaled() {
        ebox.add("myrmacta", message("m-1", "myrmacta", "2026-11-19T08:00:00+01:00"));
        journal.loseNext = true;
        boolean[] rolledBack = {false};
        connector = connector(InboundConnectorProperties.defaults(), new TransactionOperations() {
            @Override
            public <T> T execute(TransactionCallback<T> action) {
                SimpleTransactionStatus status = new SimpleTransactionStatus();
                T result = action.doInTransaction(status);
                if (status.isRollbackOnly()) {
                    rolledBack[0] = true;
                    throw new UnexpectedRollbackException("rolled back");
                }
                return result;
            }
        });

        poll(config());

        assertThat(rolledBack[0]).isTrue();
        assertThat(journal.taken).isEmpty();
        assertThat(journal.cursors).doesNotContainKey(cursorKey("myrmacta"));
        assertThat(journal.failureRows).isEmpty();
    }

    @Test
    void aRolledBackDeliveryPurgesTheStoredFiles() {
        ebox.add("myrmacta", message("m-1", "myrmacta", "2026-11-19T08:00:00+01:00"));
        journal.loseNext = true;
        connector = connector(InboundConnectorProperties.defaults(), rejectingRollback());

        connector.poll(instance(config()), new EventDelivery() {
            @Override
            public void deliver(WorkflowTriggerEvent event) {}

            @Override
            public Outcome deliverAndReport(WorkflowTriggerEvent event) {
                return new Outcome(0, UUID.randomUUID(), List.of("t1/orphan.pdf"));
            }
        });

        assertThat(purged).containsExactly("t1:t1/orphan.pdf");
        assertThat(journal.taken).isEmpty();
        assertThat(journal.failureRows).isEmpty();
    }

    @Test
    void aRepeatedFailureIsCountedThenClearedWhenTheMessageIsTaken() {
        ebox.add("myrmacta", message("m-1", "myrmacta", "2026-11-19T08:00:00+01:00"));
        ebox.forbidden.add("m-1/a-1");

        poll(config());
        poll(config());

        assertThat(journal.failureRows).singleElement().satisfies(failure -> {
            assertThat(failure.messageId()).isEqualTo("m-1");
            assertThat(failure.registryId()).isEqualTo("socsec_v3");
            assertThat(failure.failureCount()).isEqualTo(2);
            assertThat(failure.reason()).isEqualTo("HTTP_403");
        });

        ebox.forbidden.clear();
        assertThat(poll(config())).hasSize(1);
        assertThat(journal.failureRows).isEmpty();
    }

    @Test
    void aForbiddenAttachmentLeavesTheMessageForTheNextPoll() {
        ebox.add("myrmacta", message("m-1", "myrmacta", "2026-11-19T08:00:00+01:00"));
        ebox.forbidden.add("m-1/a-1");

        assertThat(poll(config())).isEmpty();
        assertThat(journal.taken).isEmpty();
        assertThat(journal.cursors).doesNotContainKey(cursorKey("myrmacta"));
        assertThat(ebox.downloads).containsExactly("m-1/a-1");

        ebox.forbidden.clear();
        assertThat(poll(config())).extracting(event -> event.variables().get("eboxMessageId")).containsExactly("m-1");
        assertThat(journal.taken).extracting(EboxTakenMessage::messageId).containsExactly("m-1");
    }

    @Test
    void aSecondUnauthorizedCallInTheSamePassIsNotRenewed() {
        // Le jeton vient d'être émis : un 401 immédiat n'est pas renouvelé (âge minimal). On le laisse vieillir.
        poll(config());
        clock.set(clock.instant().plus(Duration.ofMinutes(5)));
        journal.cursors.clear();
        tokenRequests.clear();
        ebox.calls = 0;
        ebox.add("myrmacta", message("m-1", "myrmacta", "2026-11-19T08:00:00+01:00"));
        // 1 : registre, renouvelé. 2 : nouvel essai du registre. 3 et 4 : listes des deux partitions, plus renouvelées.
        ebox.unauthorizedCalls.addAll(List.of(1, 3, 4));

        assertThat(poll(config())).isEmpty();

        assertThat(tokenRequests).hasSize(1);
        assertThat(journal.taken).isEmpty();
        assertThat(journal.cursors).doesNotContainKey(cursorKey("myrmacta"));
        assertThat(journal.cursors).doesNotContainKey(cursorKey("myrmacta-rh"));
    }

    @Test
    void listingStopsAtMaxPagesAndDoesNotAdvanceTheCursor() {
        for (int i = 0; i < EboxInboundConnector.MAX_PAGES * EboxInboundConnector.PAGE_SIZE + 1; i++) {
            String id = "m-" + i;
            ebox.add("myrmacta", message(id, "myrmacta", "2026-11-19T08:00:00+01:00"));
            journal.taken.add(new EboxTakenMessage("t1", "0212345678", "socsec_v3", id, "myrmacta",
                    instance(config()).id(), Instant.parse("2026-11-20T08:00:00Z"), null));
        }

        assertThat(poll(config())).isEmpty();

        assertThat(ebox.pagesRequested).doesNotContain(EboxInboundConnector.MAX_PAGES + 1);
        assertThat(ebox.pagesRequested.stream().filter(page -> page == EboxInboundConnector.MAX_PAGES).count()).isEqualTo(1);
        assertThat(ebox.downloads).isEmpty();
        assertThat(journal.cursors).doesNotContainKey(cursorKey("myrmacta"));
    }

    @Test
    void allPagesAreRead() {
        for (int i = 0; i < 101; i++) {
            ebox.add("myrmacta", message("m-" + i, "myrmacta", "2026-11-19T08:00:00+01:00"));
        }
        connector = connector(new InboundConnectorProperties(200, 26_214_400L, 20_000, 10_485_760L, 30, 1_048_576L));

        assertThat(poll(config())).hasSize(101);
        assertThat(ebox.pagesRequested).contains(1, 2);
    }

    @Test
    void anAttachmentTooLargeIsNotDownloadedAndIsNamedOnTheMail() {
        ObjectMapperNode message = message("m-big", "myrmacta", "2026-11-19T08:00:00+01:00");
        message.attachment("a-2", "annexe.zip", "application/zip", 20_000.0);
        ebox.add("myrmacta", message);

        WorkflowTriggerEvent event = poll(config()).getFirst();

        assertThat(event.attachments()).extracting("filename").containsExactly("avis-m-big.pdf");
        assertThat(event.variables()).containsEntry("eboxPiecesNonImportees", List.of("annexe.zip"));
        assertThat(ebox.downloads).containsExactly("m-big/a-1");
    }

    @Test
    void aRefusedTokenIsRenewedOnceThenTheCallIsRetried() {
        ebox.add("myrmacta", message("m-1", "myrmacta", "2026-11-19T08:00:00+01:00"));
        poll(config());
        clock.set(clock.instant().plus(Duration.ofMinutes(5)));
        ebox.add("myrmacta", message("m-2", "myrmacta", "2026-11-19T09:00:00+01:00"));
        ebox.unauthorizedOnce = true;

        assertThat(poll(config())).hasSize(1);
        assertThat(tokenRequests).hasSize(2);
        assertThat(ebox.tokensSeen).contains("token-2");
        assertThat(tokenRequests.getFirst()).contains("client_assertion=").contains("scope=scope%3Adocument%3Amanagement%3Aconsult");
    }

    @Test
    void inactiveOrForeignRegistriesAreIgnored() {
        ebox.registries.clear();
        ebox.registries.add(registry("old", "https://services.socialsecurity.be/v2", "2.0", false, null, null));
        ebox.registries.add(registry("off", "https://services.socialsecurity.be/off", "3.8", true, null, null));
        ebox.registries.add(registry("later", "https://services.socialsecurity.be/later", "3.8", false, "2027-01-01", null));
        ebox.registries.add(registry("ended", "https://services.socialsecurity.be/ended", "3.8", false, null, "2026-11-20"));
        ebox.registries.add(registry("foreign", "https://ebox.example.org/v3", "3.8", false, null, null));
        ebox.registries.add(registry("fin", "https://ebox.minfin.fgov.be/v3", "3.6", false, "2020-01-01", "2030-01-01"));

        poll(config());

        assertThat(ebox.endpointsListed).containsOnly("https://ebox.minfin.fgov.be/v3");
    }

    @Test
    void theMandateHeaderIsSentOnlyForATechnicalIntermediary() {
        poll(config());
        assertThat(ebox.onBehalfOf).containsOnlyNulls();

        Map<String, Object> config = config();
        config.put("onBehalfOf", "true");
        ebox.onBehalfOf.clear();
        poll(config);
        assertThat(ebox.onBehalfOf).containsOnly("0212345678");
    }

    @Test
    void aMappingCannotOverwritePlatformVariables() {
        ebox.add("myrmacta", message("m-1", "myrmacta", "2026-11-19T08:00:00+01:00"));
        Map<String, Object> config = config();
        config.put("mapping", Map.of("variables", Map.of("eboxMessageId", "$.registre", "application", "$.message.senderApplicationId")));

        WorkflowTriggerEvent event = poll(config).getFirst();

        assertThat(event.variables()).containsEntry("eboxMessageId", "m-1").containsEntry("application", "onss-cotisations");
    }

    // --- outillage ----------------------------------------------------------------------------------------------------

    // --- action faite (SERVICE) --------------------------------------------------------------------------------------

    private Map<String, Object> markAction(String messageId, String actionId) {
        Map<String, Object> input = new HashMap<>();
        input.put("operation", "markActionExecuted");
        input.put("registry", "socsec_v3");
        input.put("messageId", messageId);
        if (actionId != null) {
            input.put("actionId", actionId);
        }
        return service(input);
    }

    /** Exécute une opération de service pour le dossier de test, lié au message demandé. */
    private Map<String, Object> service(Map<String, Object> input) {
        journal.bind(DOSSIER, "0212345678", "socsec_v3", String.valueOf(input.get("messageId")));
        return connector.execute(instance(config()), input, ConnectorCallContext.process(DOSSIER));
    }

    private JsonNode actionStatus(String id, boolean executed) {
        return json.valueToTree(Map.of("messageActionId", id, "isExecuted", executed));
    }

    @Test
    void theConnectorIsAlsoAServiceForTheActionDoneStep() {
        assertThat(connector.getCapability()).isEqualTo(ConnectorCapability.BOTH);
    }

    @Test
    void theNamedActionOfATakenMessageIsConfirmedOnItsRegistry() {
        ebox.add("myrmacta", message("m-1", "myrmacta", "2026-11-19T08:00:00+01:00"));
        poll(config());

        assertThat(markAction("m-1", "act-1")).containsEntry("eboxActionExecutee", true).containsEntry("eboxActionId", "act-1");
        assertThat(ebox.confirmed).containsExactly(ENDPOINT + " m-1/act-1");
    }

    @Test
    void withoutActionIdTheOnlyOpenActionIsConfirmed() {
        ebox.add("myrmacta", message("m-1", "myrmacta", "2026-11-19T08:00:00+01:00"));
        poll(config());
        ebox.actionStatuses.add(actionStatus("done-before", true));
        ebox.actionStatuses.add(actionStatus("act-2", false));

        markAction("m-1", null);

        assertThat(ebox.confirmed).containsExactly(ENDPOINT + " m-1/act-2");
    }

    @Test
    void withoutActionIdSeveralOpenActionsAreAmbiguousAndAllDoneIsANoOp() {
        ebox.add("myrmacta", message("m-1", "myrmacta", "2026-11-19T08:00:00+01:00"));
        poll(config());
        ebox.actionStatuses.add(actionStatus("a", false));
        ebox.actionStatuses.add(actionStatus("b", false));
        assertThatThrownBy(() -> markAction("m-1", null)).isInstanceOf(IllegalStateException.class).hasMessageContaining("2 open actions");

        ebox.actionStatuses.clear();
        ebox.actionStatuses.add(actionStatus("a", true));
        assertThat(markAction("m-1", null)).containsEntry("eboxActionDejaFaite", true);
        assertThat(ebox.confirmed).isEmpty();
    }

    @Test
    void aProcessCannotConfirmAMessageThatIsNotTheOneOfItsDossier() {
        ebox.add("myrmacta", message("m-1", "myrmacta", "2026-11-19T08:00:00+01:00"));
        ebox.add("myrmacta", message("m-2", "myrmacta", "2026-11-19T09:00:00+01:00"));
        poll(config());
        UUID dossier = UUID.randomUUID();
        journal.bind(dossier, "0212345678", "socsec_v3", "m-1");
        Map<String, Object> input = Map.of("operation", "markActionExecuted", "registry", "socsec_v3", "messageId", "m-2",
                "actionId", "act-1");

        assertThatThrownBy(() -> connector.execute(instance(config()), input, ConnectorCallContext.process(dossier)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("bound");
        assertThatThrownBy(() -> connector.execute(instance(config()), input, ConnectorCallContext.process(UUID.randomUUID())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("EBOX_UNBOUND");
        UUID otherEnterprise = UUID.randomUUID();
        journal.bind(otherEnterprise, "0999999999", "socsec_v3", "m-1");
        assertThatThrownBy(() -> connector.execute(instance(config()), Map.of("operation", "markActionExecuted", "registry",
                "socsec_v3", "messageId", "m-1", "actionId", "act-1"), ConnectorCallContext.process(otherEnterprise)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("bound");
        assertThat(ebox.confirmed).isEmpty();
    }

    @Test
    void aLostRaceWithoutATransactionManagerStillPurgesTheFiles() {
        ebox.add("myrmacta", message("m-1", "myrmacta", "2026-11-19T08:00:00+01:00"));
        journal.loseNext = true;

        connector.poll(instance(config()), new EventDelivery() {
            @Override
            public void deliver(WorkflowTriggerEvent event) {}

            @Override
            public Outcome deliverAndReport(WorkflowTriggerEvent event) {
                return new Outcome(0, UUID.randomUUID(), List.of("t1/orphan-2.pdf"));
            }
        });

        assertThat(purged).containsExactly("t1:t1/orphan-2.pdf");
        assertThat(journal.failureRows).isEmpty();
        assertThat(journal.taken).isEmpty();
    }

    @Test
    void aMessageJournaledBeforeTheDossierLinkCannotBeConfirmedOrMoved() {
        journal.taken.add(new EboxTakenMessage("t1", "0212345678", "socsec_v3", "m-old", "myrmacta", instance(config()).id(),
                Instant.parse("2026-11-01T08:00:00Z"), null));
        Map<String, Object> confirm = Map.of("operation", "markActionExecuted", "registry", "socsec_v3", "messageId", "m-old",
                "actionId", "act-1");
        Map<String, Object> move = Map.of("operation", "moveToPartition", "registry", "socsec_v3", "messageId", "m-old",
                "targetPartition", "myrmacta-traite");

        assertThatThrownBy(() -> connector.execute(instance(config()), confirm, ConnectorCallContext.process(DOSSIER)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("EBOX_UNBOUND")
                .hasMessageContaining("ne peut plus être confirmé ni classé");
        assertThatThrownBy(() -> connector.execute(instance(config()), move, ConnectorCallContext.process(DOSSIER)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("EBOX_UNBOUND");
        assertThat(ebox.confirmed).isEmpty();
        assertThat(ebox.moved).isEmpty();
        assertThat(journal.bindings).isEmpty();
    }

    @Test
    void aMessageThisTenantDidNotTakeIsNeverTouched() {
        assertThatThrownBy(() -> markAction("m-404", "act-1")).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not taken");
        assertThat(ebox.confirmed).isEmpty();
        assertThat(ebox.tokensSeen).isEmpty();
    }

    @Test
    void onlyAProcessStepMayConfirmAnAction() {
        ebox.add("myrmacta", message("m-1", "myrmacta", "2026-11-19T08:00:00+01:00"));
        poll(config());
        Map<String, Object> input = Map.of("operation", "markActionExecuted", "registry", "socsec_v3", "messageId", "m-1",
                "actionId", "act-1");

        assertThatThrownBy(() -> connector.execute(instance(config()), input, ConnectorCallContext.direct()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> connector.execute(instance(config()), input, ConnectorCallContext.process(null)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> connector.execute(instance(config()), input)).isInstanceOf(IllegalArgumentException.class);
        journal.bind(DOSSIER, "0212345678", "socsec_v3", "m-1");
        connector.execute(instance(config()), input, ConnectorCallContext.process(DOSSIER));
        assertThat(ebox.confirmed).hasSize(1);
    }

    @Test
    void anOpenActionWithAnInvalidIdMakesTheChoiceAmbiguous() {
        ebox.add("myrmacta", message("m-1", "myrmacta", "2026-11-19T08:00:00+01:00"));
        poll(config());
        ebox.actionStatuses.add(actionStatus("\u0000bad", false));
        ebox.actionStatuses.add(actionStatus("act-2", false));

        assertThatThrownBy(() -> markAction("m-1", null)).isInstanceOf(IllegalStateException.class);
        assertThat(ebox.confirmed).isEmpty();
    }

    @Test
    void aConfiguredPartitionApiRefusesATargetTheEboxDoesNotKnow_beforeChangePartition() {
        ebox.add("myrmacta", message("m-1", "myrmacta", "2026-11-19T08:00:00+01:00"));
        Map<String, Object> config = config();
        config.put("partitionApiUrl", "https://services.socialsecurity.be/REST/ebox/enterprise/partition/v1");
        poll(config);
        ebox.knownPartitions = List.of("myrmacta", "myrmacta-rh");
        int checksAfterPoll = ebox.partitionChecks;

        assertThatThrownBy(() -> move(config, "m-1", "myrmacta-traite")).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("does not exist")
                .hasMessageContaining("myrmacta-traite")
                .hasMessageContaining("create it on the portal");
        assertThat(ebox.moved).isEmpty();
        assertThat(ebox.partitionChecks).isGreaterThan(checksAfterPoll);
    }

    @Test
    void aConfiguredPartitionApiMovesWhenTheTargetExists() {
        ebox.add("myrmacta", message("m-1", "myrmacta", "2026-11-19T08:00:00+01:00"));
        Map<String, Object> config = config();
        config.put("partitionApiUrl", "https://services.socialsecurity.be/REST/ebox/enterprise/partition/v1");
        poll(config);
        ebox.knownPartitions = List.of("myrmacta", "myrmacta-rh", "myrmacta-traite");
        int checksAfterPoll = ebox.partitionChecks;

        assertThat(move(config, "m-1", "myrmacta-traite")).containsEntry("eboxClasse", true).containsEntry("eboxDejaClasse", false);
        assertThat(ebox.moved).containsExactly("m-1->myrmacta-traite");
        assertThat(ebox.partitionChecks).isGreaterThan(checksAfterPoll);
    }

    @Test
    void aReplayFindsTheMessageAlreadyMovedEvenWhenThePartitionCheckIsRefused() {
        ebox.add("myrmacta", message("m-1", "myrmacta", "2026-11-19T08:00:00+01:00"));
        Map<String, Object> config = config();
        config.put("partitionApiUrl", "https://services.socialsecurity.be/REST/ebox/enterprise/partition/v1");
        poll(config);
        ebox.partitionsStatus = 403;
        ebox.currentPartition.put("m-1", "myrmacta-traite");

        assertThat(move(config, "m-1", "myrmacta-traite")).containsEntry("eboxClasse", true).containsEntry("eboxDejaClasse", true);
        assertThat(ebox.moved).isEmpty();
    }

    @Test
    void aReplayFindsTheMessageAlreadyMovedEvenWhenTheTargetIsNoLongerListed() {
        ebox.add("myrmacta", message("m-1", "myrmacta", "2026-11-19T08:00:00+01:00"));
        Map<String, Object> config = config();
        config.put("partitionApiUrl", "https://services.socialsecurity.be/REST/ebox/enterprise/partition/v1");
        poll(config);
        ebox.knownPartitions = List.of("myrmacta", "myrmacta-rh");
        ebox.currentPartition.put("m-1", "myrmacta-traite");

        assertThat(move(config, "m-1", "myrmacta-traite")).containsEntry("eboxClasse", true).containsEntry("eboxDejaClasse", true);
        assertThat(ebox.moved).isEmpty();
    }

    @Test
    void aPartitionApi403FailsTheMoveBeforeChangePartition_andIsShownOnce() {
        ebox.add("myrmacta", message("m-1", "myrmacta", "2026-11-19T08:00:00+01:00"));
        Map<String, Object> config = config();
        config.put("partitionApiUrl", "https://services.socialsecurity.be/REST/ebox/enterprise/partition/v1");
        poll(config);
        ebox.partitionsStatus = 403;

        assertThatThrownBy(() -> move(config, "m-1", "myrmacta-traite")).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("HTTP 403")
                .hasMessageContaining("myrmacta-traite");
        assertThat(ebox.moved).isEmpty();
        assertThat(notices.find(instance(config).id())).contains(new EboxPartitionCheck(EboxPartitionCheck.FORBIDDEN, ""));
        int saves = notices.saves;
        assertThatThrownBy(() -> move(config, "m-1", "myrmacta-traite")).isInstanceOf(IllegalStateException.class);
        assertThat(notices.saves).isEqualTo(saves);
        assertThat(warns("HTTP 403")).isEqualTo(1);
    }

    @Test
    void anUnverifiablePartitionListStillMoves() {
        ebox.add("myrmacta", message("m-1", "myrmacta", "2026-11-19T08:00:00+01:00"));
        Map<String, Object> config = config();
        config.put("partitionApiUrl", "https://services.socialsecurity.be/REST/ebox/enterprise/partition/v1");
        poll(config);
        ebox.partitionsUnavailable = true;

        assertThat(move(config, "m-1", "myrmacta-traite")).containsEntry("eboxClasse", true);
        assertThat(ebox.moved).containsExactly("m-1->myrmacta-traite");
        assertThat(notices.find(instance(config).id())).isEmpty();
    }

    @Test
    void aMoveWithoutAPartitionApiDoesNotAskThePartitionList() {
        ebox.add("myrmacta", message("m-1", "myrmacta", "2026-11-19T08:00:00+01:00"));
        poll(config());

        assertThat(move("m-1", "myrmacta-traite")).containsEntry("eboxClasse", true);
        assertThat(ebox.partitionChecks).isZero();
        assertThat(notices.saves).isZero();
        assertThat(notices.clears).isZero();
    }

    @Test
    void aMissingConfiguredPartitionIsShownOnce_andIsNotRead() {
        Map<String, Object> config = config();
        config.put("partitionApiUrl", "https://services.socialsecurity.be/REST/ebox/enterprise/partition/v1");
        ebox.knownPartitions = List.of("myrmacta");

        poll(config);
        poll(config);

        assertThat(ebox.listedPartitions).containsOnly("myrmacta", "myrmacta");
        assertThat(notices.find(instance(config).id()))
                .contains(new EboxPartitionCheck(EboxPartitionCheck.MISSING, "myrmacta-rh"));
        assertThat(notices.saves).isEqualTo(1);
        assertThat(warns("myrmacta-rh")).isEqualTo(1);
    }

    @Test
    void aDifferentMissingSetUpdatesTheNotice() {
        Map<String, Object> config = config();
        config.put("partitionApiUrl", "https://services.socialsecurity.be/REST/ebox/enterprise/partition/v1");
        ebox.knownPartitions = List.of("myrmacta");
        poll(config);
        ebox.knownPartitions = List.of("myrmacta-rh");

        poll(config);

        assertThat(notices.find(instance(config).id()))
                .contains(new EboxPartitionCheck(EboxPartitionCheck.MISSING, "myrmacta"));
        assertThat(notices.saves).isEqualTo(2);
        ebox.knownPartitions = List.of("aucune");
        ebox.listedPartitions.clear();

        poll(config);

        assertThat(notices.find(instance(config).id()))
                .contains(new EboxPartitionCheck(EboxPartitionCheck.MISSING, "myrmacta, myrmacta-rh"));
        assertThat(ebox.listedPartitions).isEmpty();
    }

    @Test
    void aPermanent403OnThePartitionApiIsShownOnce_andRemovesNothing() {
        Map<String, Object> config = config();
        config.put("partitionApiUrl", "https://services.socialsecurity.be/REST/ebox/enterprise/partition/v1");
        ebox.partitionsStatus = 403;

        poll(config);
        poll(config);

        assertThat(ebox.listedPartitions).containsExactlyInAnyOrder("myrmacta", "myrmacta-rh", "myrmacta", "myrmacta-rh");
        assertThat(notices.find(instance(config).id()))
                .contains(new EboxPartitionCheck(EboxPartitionCheck.FORBIDDEN, ""));
        assertThat(notices.saves).isEqualTo(1);
        assertThat(warns("HTTP 403")).isEqualTo(1);
    }

    @Test
    void aRefusedPartitionListOtherThan403RemovesNothingAndIsNotAForbiddenNotice() {
        Map<String, Object> config = config();
        config.put("partitionApiUrl", "https://services.socialsecurity.be/REST/ebox/enterprise/partition/v1");
        ebox.partitionsStatus = 404;

        poll(config);

        assertThat(ebox.listedPartitions).containsExactlyInAnyOrder("myrmacta", "myrmacta-rh");
        assertThat(notices.find(instance(config).id())).isEmpty();
        assertThat(notices.saves).isZero();
    }

    @Test
    void anEmptyOrUnavailableListDoesNotEraseAPreviousNotice() {
        Map<String, Object> config = config();
        config.put("partitionApiUrl", "https://services.socialsecurity.be/REST/ebox/enterprise/partition/v1");
        ebox.knownPartitions = List.of("myrmacta");
        poll(config);
        ebox.knownPartitions = List.of();

        poll(config);
        ebox.partitionsUnavailable = true;
        poll(config);

        assertThat(notices.find(instance(config).id()))
                .contains(new EboxPartitionCheck(EboxPartitionCheck.MISSING, "myrmacta-rh"));
        assertThat(notices.saves).isEqualTo(1);
        assertThat(ebox.listedPartitions).contains("myrmacta-rh");
    }

    @Test
    void aSuccessfulCheckClearsTheNotice() {
        Map<String, Object> config = config();
        config.put("partitionApiUrl", "https://services.socialsecurity.be/REST/ebox/enterprise/partition/v1");
        ebox.partitionsStatus = 403;
        poll(config);
        ebox.partitionsStatus = 0;
        ebox.knownPartitions = List.of("myrmacta", "myrmacta-rh");

        poll(config);
        poll(config);

        assertThat(notices.find(instance(config).id())).isEmpty();
        assertThat(notices.clears).isEqualTo(1);
    }

    @Test
    void removingThePartitionApiClearsTheNotice() {
        Map<String, Object> config = config();
        config.put("partitionApiUrl", "https://services.socialsecurity.be/REST/ebox/enterprise/partition/v1");
        ebox.knownPartitions = List.of("myrmacta");
        poll(config);

        poll(config());

        assertThat(notices.find(instance(config).id())).isEmpty();
        assertThat(notices.clears).isEqualTo(1);
    }

    @Test
    void aMoveThatChecksThePartitionsClearsAPreviousRefusal() {
        ebox.add("myrmacta", message("m-1", "myrmacta", "2026-11-19T08:00:00+01:00"));
        Map<String, Object> config = config();
        config.put("partitionApiUrl", "https://services.socialsecurity.be/REST/ebox/enterprise/partition/v1");
        ebox.partitionsStatus = 403;
        poll(config);
        ebox.partitionsStatus = 0;
        ebox.knownPartitions = List.of("myrmacta", "myrmacta-rh", "myrmacta-traite");

        move(config, "m-1", "myrmacta-traite");

        assertThat(notices.find(instance(config).id())).isEmpty();
    }

    @Test
    void anEmptyPartitionListStillMoves_keepsTheNotice_andWarnsOnce() {
        ebox.add("myrmacta", message("m-1", "myrmacta", "2026-11-19T08:00:00+01:00"));
        ebox.add("myrmacta", message("m-2", "myrmacta", "2026-11-19T09:00:00+01:00"));
        Map<String, Object> config = config();
        config.put("partitionApiUrl", "https://services.socialsecurity.be/REST/ebox/enterprise/partition/v1");
        ebox.knownPartitions = List.of("myrmacta");
        poll(config);
        ebox.knownPartitions = List.of();

        assertThat(move(config, "m-1", "myrmacta-traite")).containsEntry("eboxClasse", true);
        assertThat(move(config, "m-1", "myrmacta-traite")).containsEntry("eboxClasse", true);

        assertThat(ebox.moved).contains("m-1->myrmacta-traite");
        assertThat(notices.find(instance(config).id()))
                .contains(new EboxPartitionCheck(EboxPartitionCheck.MISSING, "myrmacta-rh"));
        assertThat(warns("empty partition list")).isEqualTo(1);
    }

    @Test
    void anAttachmentThatCouldNotBeErasedRollsTheDeliveryBack() {
        ebox.add("myrmacta", message("m-1", "myrmacta", "2026-11-19T08:00:00+01:00"));
        connector = connector(InboundConnectorProperties.defaults(), rejectingRollback());

        connector.poll(instance(config()), new EventDelivery() {
            @Override
            public void deliver(WorkflowTriggerEvent event) {}

            @Override
            public Outcome deliverAndReport(WorkflowTriggerEvent event) {
                return new Outcome(1, UUID.randomUUID(), List.of("t1/kept.pdf"), List.of("t1/orphan.pdf"));
            }
        });

        assertThat(journal.taken).isEmpty();
        assertThat(purged).containsExactly("t1:t1/kept.pdf", "t1:t1/orphan.pdf");
        assertThat(journal.failureRows).singleElement()
                .satisfies(failure -> assertThat(failure.reason()).isEqualTo("IllegalStateException"));
    }

    private long warns(String fragment) {
        return logs.list.stream()
                .filter(event -> event.getLevel() == Level.WARN && event.getFormattedMessage().contains(fragment))
                .count();
    }

    @Test
    void aTakenMessageIsMovedToAPartitionThatIsNotRead() {
        ebox.add("myrmacta", message("m-1", "myrmacta", "2026-11-19T08:00:00+01:00"));
        poll(config());

        Map<String, Object> result = service(Map.of("operation", "moveToPartition", "registry", "socsec_v3", "messageId", "m-1",
                "targetPartition", "myrmacta-traite"));

        assertThat(result).containsEntry("eboxClasse", true);
        assertThat(ebox.moved).containsExactly("m-1->myrmacta-traite");
    }

    @Test
    void aMoveToAReadPartitionOrOfAnUntakenMessageIsRefused() {
        ebox.add("myrmacta", message("m-1", "myrmacta", "2026-11-19T08:00:00+01:00"));
        poll(config());

        assertThatThrownBy(() -> service(Map.of("operation", "moveToPartition", "registry", "socsec_v3", "messageId", "m-1",
                "targetPartition", "myrmacta-rh"))).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must not be one of the partitions read");
        assertThatThrownBy(() -> service(Map.of("operation", "moveToPartition", "registry", "socsec_v3", "messageId", "m-404",
                "targetPartition", "myrmacta-traite"))).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("not taken");
        assertThatThrownBy(() -> service(Map.of("operation", "moveToPartition", "registry", "socsec_v3", "messageId", "m-1",
                "targetPartition", "bad partition"))).isInstanceOf(IllegalArgumentException.class);
        assertThat(ebox.moved).isEmpty();
    }

    private Map<String, Object> move(String messageId, String target) {
        return move(config(), messageId, target);
    }

    private Map<String, Object> move(Map<String, Object> config, String messageId, String target) {
        journal.bind(DOSSIER, "0212345678", "socsec_v3", messageId);
        return connector.execute(instance(config), Map.of("operation", "moveToPartition", "registry", "socsec_v3", "messageId",
                messageId, "targetPartition", target), ConnectorCallContext.process(DOSSIER));
    }

    @Test
    void aReplayedMoveOfAMessageAlreadyInTheTargetSucceeds() {
        ebox.add("myrmacta", message("m-1", "myrmacta", "2026-11-19T08:00:00+01:00"));
        poll(config());
        for (int status : List.of(400, 404, 409)) {
            ebox.moveRefusal = status;
            ebox.currentPartition.put("m-1", "myrmacta-traite");

            assertThat(move("m-1", "myrmacta-traite")).as("HTTP " + status).containsEntry("eboxClasse", true)
                    .containsEntry("eboxDejaClasse", true);
        }
        assertThat(ebox.reread).containsExactly("m-1", "m-1", "m-1");
    }

    @Test
    void aRefusedMoveOfAMessageOutsideTheTargetFailsWithAnExplicitMessage() {
        ebox.add("myrmacta", message("m-1", "myrmacta", "2026-11-19T08:00:00+01:00"));
        poll(config());
        ebox.currentPartition.put("m-1", "myrmacta");

        ebox.moveRefusal = 409;
        assertThatThrownBy(() -> move("m-1", "myrmacta-traite")).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("HTTP 409").hasMessageContaining("myrmacta-traite");
        ebox.moveRefusal = 400;
        assertThatThrownBy(() -> move("m-1", "myrmacta-traite")).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("HTTP 400");
        ebox.moveRefusal = 404;
        assertThatThrownBy(() -> move("m-1", "myrmacta-traite")).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("HTTP 404").hasMessageContaining("does not exist");
        ebox.currentPartition.remove("m-1");
        assertThatThrownBy(() -> move("m-1", "myrmacta-traite")).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("HTTP 404").hasMessageContaining("no longer");
        ebox.moveRefusal = 410;
        assertThatThrownBy(() -> move("m-1", "myrmacta-traite")).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("HTTP 410").hasMessageContaining("no longer");
        assertThat(ebox.moved).isEmpty();
    }

    @Test
    void aServerErrorOnAMoveFailsWithoutRereading() {
        ebox.add("myrmacta", message("m-1", "myrmacta", "2026-11-19T08:00:00+01:00"));
        poll(config());
        ebox.moveTransportFailure = true;

        assertThatThrownBy(() -> move("m-1", "myrmacta-traite")).isInstanceOf(EboxClient.EboxTransportException.class);
        assertThat(ebox.reread).isEmpty();
    }

    @Test
    void theNormalMoveIsNotMarkedAsAlreadyDone() {
        ebox.add("myrmacta", message("m-1", "myrmacta", "2026-11-19T08:00:00+01:00"));
        poll(config());

        assertThat(move("m-1", "myrmacta-traite")).containsEntry("eboxClasse", true).containsEntry("eboxDejaClasse", false);
        assertThat(ebox.reread).isEmpty();
    }

    @Test
    void aMoveToAPartitionReadByAnotherActiveInstanceOfTheSameEboxIsRefused() {
        ebox.add("myrmacta", message("m-1", "myrmacta", "2026-11-19T08:00:00+01:00"));
        poll(config());
        Map<String, Object> archives = config();
        archives.put("partitions", "archives");
        instances.add(new ConnectorInstanceData(UUID.randomUUID(), "t1", "eBox archives", "ebox-inbound", true, archives));

        assertThatThrownBy(() -> move("m-1", "archives")).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("read by an active ebox-inbound instance");
        assertThat(ebox.moved).isEmpty();
    }

    @Test
    void aPartitionReadByADisabledInstanceAnotherEboxOrAnotherTypeIsAValidTarget() {
        ebox.add("myrmacta", message("m-1", "myrmacta", "2026-11-19T08:00:00+01:00"));
        poll(config());
        Map<String, Object> archives = config();
        archives.put("partitions", "archives");
        instances.add(new ConnectorInstanceData(UUID.randomUUID(), "t1", "eBox éteinte", "ebox-inbound", false, archives));
        Map<String, Object> otherEbox = new HashMap<>(archives);
        otherEbox.put("enterpriseNumber", "0999999999");
        instances.add(new ConnectorInstanceData(UUID.randomUUID(), "t1", "autre eBox", "ebox-inbound", true, otherEbox));
        instances.add(new ConnectorInstanceData(UUID.randomUUID(), "t1", "REST", "http-rest", true, Map.of("partitions", "archives")));
        instances.add(new ConnectorInstanceData(UUID.randomUUID(), "t1", "invalide", "ebox-inbound", true, Map.of()));

        assertThat(move("m-1", "archives")).containsEntry("eboxClasse", true);
        assertThat(ebox.moved).containsExactly("m-1->archives");
    }

    @Test
    void aMessageTakenFromAPartitionThisInstanceDoesNotReadIsNotMoved() {
        journal.taken.add(new EboxTakenMessage("t1", "0212345678", "socsec_v3", "m-9", "archives", UUID.randomUUID(),
                Instant.parse("2026-11-20T08:00:00Z"), null));

        assertThatThrownBy(() -> move("m-9", "myrmacta-traite")).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not read from a partition of this instance");
        assertThat(ebox.moved).isEmpty();
    }

    @Test
    void aMappingCannotSetTheResultVariablesOfTheEboxSteps() {
        ebox.add("myrmacta", message("m-1", "myrmacta", "2026-11-19T08:00:00+01:00"));
        Map<String, Object> config = config();
        config.put("mapping", Map.of("variables", Map.of("eboxClasse", "$.registre", "eboxDejaClasse", "$.registre",
                "eboxActionExecutee", "$.registre", "eboxActionDejaFaite", "$.registre")));

        WorkflowTriggerEvent event = poll(config).getFirst();

        assertThat(event.variables()).doesNotContainKeys("eboxClasse", "eboxDejaClasse", "eboxActionExecutee", "eboxActionDejaFaite");
    }

    @Test
    void anUnknownOperationOrAMissingMessageIsRefused() {
        journal.bind(DOSSIER, "0212345678", "socsec_v3", "m-1");
        assertThatThrownBy(() -> connector.execute(instance(config()), Map.of("operation", "delete", "registry", "socsec_v3",
                "messageId", "m-1"), ConnectorCallContext.process(DOSSIER))).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("supports only");
        assertThatThrownBy(() -> connector.execute(instance(config()), Map.of("operation", "markActionExecuted"),
                ConnectorCallContext.process(DOSSIER))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theActionOfARegistryWithoutActiveEndpointFails() {
        ebox.add("myrmacta", message("m-1", "myrmacta", "2026-11-19T08:00:00+01:00"));
        poll(config());
        ebox.registries.clear();

        assertThatThrownBy(() -> markAction("m-1", "act-1")).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no active endpoint");
    }

    private String cursorKey(String partition) {
        return instance(config()).id() + "/socsec_v3/" + partition;
    }

    private JsonNode registry(String id, String url, String version, boolean off, String activation, String deactivation) {
        Map<String, Object> endpoint = new LinkedHashMap<>();
        endpoint.put("endpointId", "1");
        endpoint.put("url", url);
        endpoint.put("apiVersion", version);
        endpoint.put("isTemporarilyDeactivated", off);
        if (activation != null) {
            endpoint.put("activationDate", activation);
        }
        if (deactivation != null) {
            endpoint.put("deactivationDate", deactivation);
        }
        return json.valueToTree(Map.of("id", id, "name", Map.of("fr", id), "description", Map.of("fr", id), "endpoints", List.of(endpoint)));
    }

    private ObjectMapperNode message(String id, String partition, String receipt) {
        ObjectMapperNode message = new ObjectMapperNode();
        message.values.put("messageId", id);
        message.values.put("subject", Map.of("fr", "Avis de cotisation " + id, "nl", "Bijdragebericht " + id));
        message.values.put("sender", Map.of("eboxType", "enterprise", "enterpriseNumber", "0206731645"));
        message.values.put("recipient", Map.of("eboxType", "enterprise", "enterpriseNumber", "0212345678", "partition", partition));
        message.values.put("senderApplicationId", "onss-cotisations");
        message.values.put("messageTypeId", "avis");
        message.values.put("receiptDate", receipt);
        message.values.put("expirationDate", "2027-11-19T08:00:00+01:00");
        message.values.put("isRead", false);
        message.values.put("hasMessageActions", true);
        message.values.put("hasBody", true);
        message.attachment("a-1", "avis-" + id + ".pdf", "application/pdf", 12.5);
        return message;
    }

    /** Message eBox sous forme de carte, converti en JSON à la lecture. */
    private static final class ObjectMapperNode {
        final Map<String, Object> values = new LinkedHashMap<>();
        final List<Map<String, Object>> attachments = new ArrayList<>();

        ObjectMapperNode() {
            values.put("attachments", attachments);
        }

        void attachment(String id, String name, String type, double sizeKb) {
            attachments.add(Map.of("attachmentId", id, "fileName", name, "isMainContent", attachments.isEmpty(), "mediaType", type,
                    "size", sizeKb));
        }
    }

    private final class FakeEbox implements EboxClient {
        final List<JsonNode> registries = new ArrayList<>();
        final Map<String, List<ObjectMapperNode>> byPartition = new LinkedHashMap<>();
        final List<String> listedPartitions = new ArrayList<>();
        final List<String> endpointsListed = new ArrayList<>();
        final List<LocalDate> receivedAfter = new ArrayList<>();
        final List<Integer> pagesRequested = new ArrayList<>();
        final List<String> downloads = new ArrayList<>();
        final List<String> bodies = new ArrayList<>();
        final List<String> tokensSeen = new ArrayList<>();
        final List<String> onBehalfOf = new ArrayList<>();
        final List<JsonNode> actionStatuses = new ArrayList<>();
        final List<String> confirmed = new ArrayList<>();
        final List<String> moved = new ArrayList<>();
        final List<String> reread = new ArrayList<>();
        final Map<String, String> currentPartition = new HashMap<>();
        int moveRefusal;
        boolean moveTransportFailure;
        List<String> knownPartitions = List.of("myrmacta", "myrmacta-rh");
        boolean partitionsUnavailable;
        int partitionsStatus;
        int partitionChecks;
        boolean unauthorizedOnce;
        /** Numéros d'appel (à partir de 1) qui répondent 401. Le compteur repart à zéro avec le faux client. */
        final Set<Integer> unauthorizedCalls = new HashSet<>();
        int calls;
        /** Pièces qui répondent 403 : « messageId/attachmentId ». */
        final Set<String> forbidden = new HashSet<>();

        void add(String partition, ObjectMapperNode message) {
            byPartition.computeIfAbsent(partition, key -> new ArrayList<>()).add(message);
        }

        private void seen(Access access) {
            tokensSeen.add(access.token());
            onBehalfOf.add(access.onBehalfOf());
            calls++;
            if (unauthorizedOnce) {
                unauthorizedOnce = false;
                throw new EboxUnauthorizedException();
            }
            if (unauthorizedCalls.contains(calls)) {
                throw new EboxUnauthorizedException();
            }
        }

        @Override
        public List<JsonNode> registries(String registryUrl, Access access) {
            seen(access);
            assertThat(registryUrl).isEqualTo(REGISTRY);
            return registries;
        }

        @Override
        public MessagePage messages(String endpointUrl, Access access, String partition, LocalDate after, int page, int pageSize) {
            seen(access);
            endpointsListed.add(endpointUrl);
            listedPartitions.add(partition);
            receivedAfter.add(after);
            pagesRequested.add(page);
            List<ObjectMapperNode> all = byPartition.getOrDefault(partition, List.of());
            List<JsonNode> items = all.stream().skip((long) (page - 1) * pageSize).limit(pageSize)
                    .map(node -> (JsonNode) json.valueToTree(node.values)).toList();
            return new MessagePage(items, all.size());
        }

        @Override
        public byte[] attachment(String endpointUrl, Access access, String messageId, String attachmentId, long maxBytes) {
            seen(access);
            downloads.add(messageId + "/" + attachmentId);
            if (forbidden.contains(messageId + "/" + attachmentId)) {
                throw new EboxResourceException(403);
            }
            return ("%PDF-" + messageId + "/" + attachmentId).getBytes(StandardCharsets.US_ASCII);
        }

        @Override
        public Optional<JsonNode> body(String endpointUrl, Access access, String messageId) {
            seen(access);
            bodies.add(messageId);
            return Optional.of(json.valueToTree(Map.of("fr", "Veuillez trouver ci-joint votre avis.", "nl", "Zie bijlage.")));
        }

        @Override
        public List<String> partitions(String partitionApiUrl, Access access, String enterpriseNumber) {
            seen(access);
            partitionChecks++;
            assertThat(enterpriseNumber).isEqualTo("0212345678");
            if (partitionsStatus != 0) {
                throw new EboxClient.EboxResourceException(partitionsStatus);
            }
            if (partitionsUnavailable) {
                throw new EboxClient.EboxTransportException("ebox answered HTTP 503");
            }
            return knownPartitions;
        }

        @Override
        public void moveToPartition(String endpointUrl, Access access, String messageId, String targetPartition) {
            seen(access);
            if (moveTransportFailure) {
                throw new EboxClient.EboxTransportException("ebox answered HTTP 503");
            }
            if (moveRefusal != 0) {
                throw new EboxClient.EboxResourceException(moveRefusal);
            }
            moved.add(messageId + "->" + targetPartition);
        }

        @Override
        public Optional<JsonNode> message(String endpointUrl, Access access, String messageId) {
            seen(access);
            reread.add(messageId);
            String partition = currentPartition.get(messageId);
            return partition == null ? Optional.empty()
                    : Optional.of(json.valueToTree(Map.of("messageId", messageId, "recipient", Map.of("partition", partition))));
        }

        @Override
        public List<JsonNode> actionStatuses(String endpointUrl, Access access, String messageId) {
            seen(access);
            return actionStatuses;
        }

        @Override
        public void markActionExecuted(String endpointUrl, Access access, String messageId, String actionId) {
            seen(access);
            confirmed.add(endpointUrl + " " + messageId + "/" + actionId);
        }
    }

    /** Instances du tenant : celle du test, puis celles que le test ajoute. */
    private final class MemoryInstances implements ConnectorInstanceRepository {
        @Override
        public ConnectorInstanceData save(ConnectorInstanceData data) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<ConnectorInstanceData> findByIdAndTenantId(UUID id, String tenantId) {
            return listByTenantId(tenantId).stream().filter(candidate -> candidate.id().equals(id)).findFirst();
        }

        @Override
        public Optional<ConnectorInstanceData> findByIdAndTenantIdIncludingDeleted(UUID id, String tenantId) {
            return findByIdAndTenantId(id, tenantId);
        }

        @Override
        public List<ConnectorInstanceData> listByTenantId(String tenantId) {
            List<ConnectorInstanceData> all = new ArrayList<>();
            all.add(instance(config()));
            all.addAll(instances);
            return all.stream().filter(candidate -> candidate.tenantId().equals(tenantId)).toList();
        }

        @Override
        public void softDelete(UUID id, String tenantId) {
            throw new UnsupportedOperationException();
        }
    }

    private static final class MemoryNotices implements EboxPartitionNotices {
        private final Map<UUID, EboxPartitionCheck> stored = new HashMap<>();
        int saves;
        int clears;

        @Override
        public void save(UUID connectorInstanceId, EboxPartitionCheck check) {
            saves++;
            stored.put(connectorInstanceId, check);
        }

        @Override
        public void clear(UUID connectorInstanceId) {
            clears++;
            stored.remove(connectorInstanceId);
        }

        @Override
        public Optional<EboxPartitionCheck> find(UUID connectorInstanceId) {
            return Optional.ofNullable(stored.get(connectorInstanceId));
        }

        @Override
        public Map<UUID, EboxPartitionCheck> findByInstanceIds(Collection<UUID> connectorInstanceIds) {
            Map<UUID, EboxPartitionCheck> found = new LinkedHashMap<>();
            if (connectorInstanceIds == null) {
                return found;
            }
            for (UUID id : connectorInstanceIds) {
                EboxPartitionCheck check = stored.get(id);
                if (check != null) {
                    found.put(id, check);
                }
            }
            return found;
        }
    }

    private DocumentStoragePort storage() {
        return new DocumentStoragePort() {
            @Override
            public String store(String tenantId, String contentType, byte[] content) {
                throw new UnsupportedOperationException();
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
            public void delete(String tenantId, String storageRef) {
                purged.add(tenantId + ":" + storageRef);
            }
        };
    }

    private static final class MemoryJournal implements EboxReadJournal {
        final List<EboxTakenMessage> taken = new ArrayList<>();
        final Map<String, LocalDate> cursors = new HashMap<>();
        final Map<UUID, EboxDossierBinding> bindings = new HashMap<>();
        final List<EboxMessageFailure> failureRows = new ArrayList<>();

        @Override
        public Set<String> alreadyTaken(String tenantId, String enterpriseNumber, String registryId, Collection<String> messageIds) {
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
        public Optional<EboxTakenMessage> taken(String tenantId, String enterpriseNumber, String registryId, String messageId) {
            return taken.stream().filter(message -> message.tenantId().equals(tenantId) && message.enterpriseNumber().equals(enterpriseNumber)
                    && message.registryId().equals(registryId) && message.messageId().equals(messageId)).findFirst();
        }

        /** Le prochain {@code recordTaken} perd la course : une autre instance a inscrit le message entre-temps. */
        boolean loseNext;

        @Override
        public boolean recordTaken(EboxTakenMessage message) {
            if (loseNext) {
                loseNext = false;
                return false;
            }
            if (alreadyTaken(message.tenantId(), message.enterpriseNumber(), message.registryId(), List.of(message.messageId())).isEmpty()) {
                taken.add(message);
                if (message.dossierId() != null) {
                    bind(message.dossierId(), message.enterpriseNumber(), message.registryId(), message.messageId());
                }
                return true;
            }
            return false;
        }

        void bind(UUID dossierId, String enterprise, String registry, String messageId) {
            bindings.put(dossierId, new EboxDossierBinding("t1", dossierId, enterprise, registry, messageId));
        }

        @Override
        public Optional<EboxDossierBinding> bindingOf(String tenantId, UUID dossierId) {
            EboxDossierBinding binding = bindings.get(dossierId);
            return binding != null && binding.tenantId().equals(tenantId) ? Optional.of(binding) : Optional.empty();
        }

        @Override
        public void copyBinding(String tenantId, UUID sourceDossierId, UUID targetDossierId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void recordFailure(String tenantId, UUID connectorInstanceId, String enterpriseNumber, String registryId, String messageId,
                String reason, Instant at) {
            for (int i = 0; i < failureRows.size(); i++) {
                EboxMessageFailure current = failureRows.get(i);
                if (current.registryId().equals(registryId) && current.messageId().equals(messageId)) {
                    failureRows.set(i, new EboxMessageFailure(registryId, messageId, current.failureCount() + 1, at, reason));
                    return;
                }
            }
            failureRows.add(new EboxMessageFailure(registryId, messageId, 1, at, reason));
        }

        @Override
        public void clearFailure(String tenantId, UUID connectorInstanceId, String registryId, String messageId) {
            failureRows.removeIf(failure -> failure.registryId().equals(registryId) && failure.messageId().equals(messageId));
        }

        @Override
        public List<EboxMessageFailure> failures(String tenantId, UUID connectorInstanceId, int limit) {
            return List.copyOf(failureRows);
        }

        @Override
        public Optional<LocalDate> readUntil(UUID connectorInstanceId, String registryId, String partition) {
            return Optional.ofNullable(cursors.get(connectorInstanceId + "/" + registryId + "/" + partition));
        }

        @Override
        public void advance(UUID connectorInstanceId, String registryId, String partition, LocalDate readUntil) {
            cursors.merge(connectorInstanceId + "/" + registryId + "/" + partition, readUntil, (a, b) -> a.isAfter(b) ? a : b);
        }
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void set(Instant instant) {
            now = instant;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            MutableClock self = this;
            return new Clock() {
                @Override
                public ZoneId getZone() {
                    return zone;
                }

                @Override
                public Clock withZone(ZoneId other) {
                    return self.withZone(other);
                }

                @Override
                public Instant instant() {
                    return self.now;
                }
            };
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
