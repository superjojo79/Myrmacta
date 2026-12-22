package be.myrmacta.infrastructure.connector.builtin;

import be.myrmacta.domain.connector.model.ConfigField;
import be.myrmacta.domain.connector.model.ConfigFieldType;
import be.myrmacta.domain.connector.model.ConnectorCallContext;
import be.myrmacta.domain.connector.model.ConnectorCapability;
import be.myrmacta.domain.connector.model.ConnectorDefinition;
import be.myrmacta.domain.connector.model.ConnectorInstanceData;
import be.myrmacta.domain.connector.model.ConnectorValidationException;
import be.myrmacta.domain.connector.model.InboundAttachment;
import be.myrmacta.domain.connector.model.PollingTriggerConnector;
import be.myrmacta.domain.connector.model.ServiceConnector;
import be.myrmacta.domain.connector.model.WorkflowTriggerEvent;
import be.myrmacta.domain.connector.port.out.ConnectorInstanceRepository;
import be.myrmacta.domain.mailroom.model.EboxPartitionCheck;
import be.myrmacta.domain.document.port.out.DocumentStoragePort;
import be.myrmacta.domain.mailroom.model.EboxDossierBinding;
import be.myrmacta.domain.mailroom.model.EboxUnbound;
import be.myrmacta.domain.mailroom.model.EboxTakenMessage;
import be.myrmacta.domain.mailroom.port.out.EboxPartitionNotices;
import be.myrmacta.domain.mailroom.port.out.EboxReadJournal;
import be.myrmacta.infrastructure.config.ConnectorProperties;
import be.myrmacta.infrastructure.config.InboundConnectorProperties;
import be.myrmacta.infrastructure.connector.builtin.EboxClient.Access;
import be.myrmacta.infrastructure.connector.builtin.EboxClient.EboxResourceException;
import be.myrmacta.infrastructure.connector.builtin.EboxClient.EboxUnauthorizedException;
import be.myrmacta.infrastructure.connector.builtin.EboxClient.MessagePage;
import be.myrmacta.infrastructure.connector.mapping.SimpleJsonPathMapper;
import be.myrmacta.infrastructure.notification.OutboundUrlGuard;
import java.net.URI;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * TODO §150 — connecteur TRIGGER « eBox Enterprise » : lit, en <em>Document Consumer</em>, les partitions de l'eBox d'une
 * organisation qui sont dédiées à Myrmacta (D-EBOX-PARTITIONS) ; chaque message devient un courrier de la mail room (§113), avec
 * ses pièces passées aux contrôles (types, contenu, antivirus). Les registres de messages sont découverts par le Document
 * Provider Registry et le jeton ne part que vers des hôtes autorisés (D-EBOX-REGISTRY-HOSTS). Un message est inscrit au journal
 * dans la transaction qui crée le courrier (D-EBOX-JOURNAL) ; la lecture reprend à la veille du dernier jour lu entièrement
 * (D-EBOX-WINDOW). La lecture ne modifie rien dans l'eBox, sinon l'état « lu » que l'API pose au téléchargement de la pièce
 * principale. Avec {@code partitionApiUrl}, les partitions configurées sont vérifiées avant d'être lues (D-EBOX-PARTITION-CHECK) ;
 * une partition absente ou un 403 de l'API Partition est inscrit sur l'instance (D-EBOX-PARTITION-NOTICE).
 *
 * <p>Côté SERVICE, deux opérations, servies à un process seulement, sur un message que ce tenant a pris dans cette eBox :
 * {@code markActionExecuted} confirme l'action demandée par l'expéditeur (D-EBOX-ACTION) et {@code moveToPartition} classe le
 * message dans une partition qu'aucune instance active ne lit (D-EBOX-MOVE). Le message visé est celui lié au dossier
 * (D-EBOX-DOSSIER), pas celui qu'un champ modifiable nomme. Une remise annulée efface les pièces déjà écrites (D-EBOX-PURGE).
 * Un message qui échoue est compté et visible dans l'administration (D-EBOX-FAILURE).
 * Avec {@code partitionApiUrl}, la cible est vérifiée avant {@code changePartition} (D-EBOX-TARGET-EXISTS).
 */
@Component
public class EboxInboundConnector implements ConnectorDefinition, PollingTriggerConnector, ServiceConnector {

    static final String TYPE = "ebox-inbound";
    static final String DEFAULT_SCOPE = "scope:document:management:consult:ws-eboxrestentreprise:documentconsumer";
    static final String DEFAULT_SUFFIXES = "socialsecurity.be,fgov.be,belgium.be";
    static final int PAGE_SIZE = 100;
    static final int MAX_PAGES = 20;
    static final int MAX_PARTITIONS = 20;
    static final int MAX_ATTACHMENTS = 20;
    static final int DEFAULT_LOOKBACK_DAYS = 14;
    static final int MAX_LOOKBACK_DAYS = 90;
    static final ZoneId EBOX_ZONE = ZoneId.of("Europe/Brussels");
    static final String MARK_ACTION_EXECUTED = "markActionExecuted";
    static final String MOVE_TO_PARTITION = "moveToPartition";

    /** Variables posées par la plateforme : un mapping ne peut pas les écraser. */
    static final Set<String> PLATFORM_VARIABLES = Set.of("eboxMessageId", "eboxRegistre", "eboxPartition", "eboxEntreprise",
            "eboxExpediteur", "eboxApplication", "eboxTypeMessage", "eboxObjet", "eboxRecuLe", "eboxExpireLe", "eboxRecommande", "eboxTypeRecommande",
            "eboxActionRequise", "eboxReponseAutorisee", "eboxDateLimiteReponse", "eboxCorps", "eboxPiecesNonImportees",
            // Résultats des briques eBox (D-EBOX-ACTION, D-EBOX-MOVE) : un courrier ne naît pas « déjà classé ».
            "eboxActionExecutee", "eboxActionDejaFaite", "eboxActionId", "eboxClasse", "eboxDejaClasse");

    private static final Pattern ENTERPRISE_NUMBER = Pattern.compile("[01]\\d{9}");
    private static final Pattern PARTITION = Pattern.compile("[A-Za-z0-9._:-]{1,100}");
    private static final Pattern REGISTRY_ID = Pattern.compile("[A-Za-z0-9._-]{1,50}");
    private static final Pattern MESSAGE_ID = Pattern.compile("[^\\p{Cntrl}]{1,200}");
    private static final Pattern HOST_SUFFIX = Pattern.compile("[a-z0-9-]+(\\.[a-z0-9-]+)+");
    private static final Set<String> LANGUAGES = Set.of("fr", "nl", "de");
    private static final Set<String> REGISTERED_TYPES = Set.of("nonQualifiedRegisteredMail", "qualifiedRegisteredMailNotification");
    private static final Logger log = LoggerFactory.getLogger(EboxInboundConnector.class);

    private final EboxClient client;
    private final EboxReadJournal journal;
    private final EboxPartitionNotices notices;
    private final ConnectorInstanceRepository instances;
    private final SimpleJsonPathMapper mapper;
    private final ObjectMapper objectMapper;
    private final OutboundUrlGuard guard;
    private final InboundConnectorProperties inbound;
    private final OAuth2TokenProvider tokenProvider;
    private final TransactionOperations transactions;
    private final DocumentStoragePort storage;
    private final Clock clock;
    /** Instances dont la liste non vérifiable est déjà signalée : un incident rejoué ne répète pas le warn. */
    private final Set<UUID> unverifiableWarned = ConcurrentHashMap.newKeySet();

    @Autowired
    public EboxInboundConnector(EboxClient client, EboxReadJournal journal, EboxPartitionNotices notices,
            @Lazy ConnectorInstanceRepository instances, SimpleJsonPathMapper mapper, ObjectMapper objectMapper, OutboundUrlGuard guard,
            ConnectorProperties connectorProperties, InboundConnectorProperties inbound, PlatformTransactionManager transactionManager,
            DocumentStoragePort storage) {
        // @Lazy : le dépôt d'instances chiffre par le catalogue des connecteurs, qui contient celui-ci.
        this(client, journal, notices, instances, mapper, objectMapper, guard, inbound,
                new OAuth2TokenProvider(guard, objectMapper, connectorProperties, PinnedHttpClient.sender(), Clock.systemUTC()),
                new TransactionTemplate(transactionManager), storage, Clock.systemUTC());
    }

    EboxInboundConnector(EboxClient client, EboxReadJournal journal, EboxPartitionNotices notices, ConnectorInstanceRepository instances,
            SimpleJsonPathMapper mapper, ObjectMapper objectMapper, OutboundUrlGuard guard, InboundConnectorProperties inbound,
            OAuth2TokenProvider tokenProvider, TransactionOperations transactions, DocumentStoragePort storage, Clock clock) {
        this.client = Objects.requireNonNull(client, "client");
        this.journal = Objects.requireNonNull(journal, "journal");
        this.notices = Objects.requireNonNull(notices, "notices");
        this.instances = Objects.requireNonNull(instances, "instances");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
        this.guard = Objects.requireNonNull(guard, "guard");
        this.inbound = Objects.requireNonNull(inbound, "inbound");
        this.tokenProvider = Objects.requireNonNull(tokenProvider, "tokenProvider");
        this.transactions = Objects.requireNonNull(transactions, "transactions");
        this.storage = Objects.requireNonNull(storage, "storage");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public String getType() {
        return TYPE;
    }

    @Override
    public String getLabel() {
        return "eBox Enterprise (lecture, interrogation, action faite)";
    }

    @Override
    public ConnectorCapability getCapability() {
        return ConnectorCapability.BOTH;
    }

    @Override
    public List<ConfigField> getConfigSchema() {
        return List.of(
                new ConfigField("enterpriseNumber", "Numéro BCE de l'eBox lue", ConfigFieldType.STRING, true, null, List.of(),
                        "Dix chiffres, sans point ni espace, ex. 0212345678"),
                new ConfigField("onBehalfOf", "Lecture par un prestataire technique", ConfigFieldType.BOOLEAN, false, "false", List.of(),
                        "Vrai : chaque appel porte l'en-tête On-Behalf-Of-Enterprise-Number (mandat enregistré dans Mahis)"),
                new ConfigField("partitions", "Partitions dédiées à Myrmacta", ConfigFieldType.STRING, true, null, List.of(),
                        "Identifiants des partitions lues, séparés par des virgules. Seules ces partitions sont lues ; le reste de "
                                + "l'eBox n'est jamais consulté (télécharger la pièce principale marque le message comme lu)"),
                new ConfigField("registryUrl", "Document Provider Registry", ConfigFieldType.URL, true, null, List.of(),
                        "https, ex. https://services.socialsecurity.be/REST/ebox/enterprise/federation/documentProviderRegistry/v1"),
                new ConfigField("partitionApiUrl", "API Partition (vérification)", ConfigFieldType.URL, false, null, List.of(),
                        "Facultatif, https, ex. https://services.socialsecurity.be/REST/ebox/enterprise/partition/v1. Une partition "
                                + "configurée absente de l'eBox, ou un refus 403 de cette API, est affiché sur le connecteur ; "
                                + "la partition absente n'est pas lue. « Classer le message eBox » vérifie alors que la cible existe"),
                new ConfigField("allowedHostSuffixes", "Domaines autorisés", ConfigFieldType.STRING, false, DEFAULT_SUFFIXES, List.of(),
                        "Le jeton n'est envoyé qu'aux hôtes qui finissent par l'un de ces domaines (registre, registres de messages, "
                                + "jeton)"),
                new ConfigField("initialLookbackDays", "Premier passage : jours relus", ConfigFieldType.INTEGER, false,
                        String.valueOf(DEFAULT_LOOKBACK_DAYS), List.of(), "De 1 à " + MAX_LOOKBACK_DAYS),
                new ConfigField("language", "Langue préférée", ConfigFieldType.SELECT, false, "fr", List.of("fr", "nl", "de"),
                        "Langue de l'objet et du corps, quand le message en a plusieurs"),
                new ConfigField("pollSeconds", "Intervalle (secondes)", ConfigFieldType.INTEGER, false, "900", List.of(), null),
                new ConfigField("processKey", "Process key", ConfigFieldType.STRING, true, null, List.of(), null),
                new ConfigField("dossierTypeCode", "Dossier type", ConfigFieldType.STRING, true, null, List.of(), null),
                new ConfigField("mapping", "Mapping", ConfigFieldType.STRING, false, null, List.of(),
                        "Objet JSON {fields, variables} de chemins sur {\"message\": {…}, \"objet\": texte, \"expediteur\": BCE, "
                                + "\"corps\": texte, \"registre\": id, \"partition\": id}, ex. \"$.objet\""),
                new ConfigField("defaultFields", "Valeurs par défaut", ConfigFieldType.STRING, false, null, List.of(),
                        "Objet JSON de valeurs constantes, prises quand le mapping ne donne rien, ex. {\"canal\": \"EBOX\"}"),
                new ConfigField("oauthTokenUrl", "OAuth v5 token URL", ConfigFieldType.URL, true, null, List.of(),
                        "ex. https://services.socialsecurity.be/REST/oauth/v5/token"),
                new ConfigField("oauthClientId", "OAuth v5 client id", ConfigFieldType.STRING, true, null, List.of(), null),
                new ConfigField("oauthPrivateKey", "Clé privée du certificat", ConfigFieldType.SECRET_TEXTAREA, true, null, List.of(),
                        "PEM PKCS#8 RSA. Chiffrée au repos"),
                new ConfigField("oauthCertThumbprint", "Empreinte du certificat", ConfigFieldType.STRING, true, null, List.of(),
                        "SHA-1 (40) ou SHA-256 (64) en hexadécimal"),
                new ConfigField("oauthScope", "OAuth v5 scope", ConfigFieldType.STRING, false, DEFAULT_SCOPE, List.of(), null));
    }

    @Override
    public void validate(Map<String, Object> config) {
        if (config == null) {
            throw new ConnectorValidationException("config is required");
        }
        enterpriseNumber(config);
        partitions(config);
        List<String> suffixes = suffixes(config);
        requireAllowedHost(text(config, "registryUrl"), suffixes, "registryUrl");
        requireAllowedHost(text(config, "oauthTokenUrl"), suffixes, "oauthTokenUrl");
        String partitionApi = param(config, "partitionApiUrl");
        if (!partitionApi.isEmpty()) {
            requireAllowedHost(partitionApi, suffixes, "partitionApiUrl");
        }
        Object method = config.get("oauthClientAuthMethod");
        if (method != null && !OAuth2TokenProvider.METHOD_JWT.equals(String.valueOf(method))) {
            throw new ConnectorValidationException("eBox only supports oauthClientAuthMethod " + OAuth2TokenProvider.METHOD_JWT);
        }
        OAuth2ConfigSupport.validate(oauthConfig(config), guard);
        lookbackDays(config);
        language(config);
        int poll = InboundMailRouting.intOr(config.get("pollSeconds"), 900);
        if (poll < inbound.minPollSeconds()) {
            throw new ConnectorValidationException("pollSeconds must be at least " + inbound.minPollSeconds());
        }
        for (String key : List.of("mapping", "defaultFields")) {
            if (config.get(key) != null && !(config.get(key) instanceof Map<?, ?>)) {
                throw new ConnectorValidationException(key + " must be a JSON object");
            }
        }
        text(config, "processKey");
        text(config, "dossierTypeCode");
    }

    @Override
    public void poll(ConnectorInstanceData instance, EventDelivery delivery) {
        Objects.requireNonNull(instance, "instance");
        Objects.requireNonNull(delivery, "delivery");
        Run run;
        try {
            validate(instance.config());
            run = new Run(instance, delivery);
        } catch (ConnectorValidationException invalid) {
            throw new IllegalStateException(invalid.getMessage());
        }
        List<String> partitions = existingPartitions(run);
        for (Endpoint endpoint : endpoints(run)) {
            for (String partition : partitions) {
                if (run.taken >= inbound.maxMessagesPerPoll()) {
                    return;
                }
                readPartition(run, endpoint, partition);
            }
        }
    }

    /**
     * TODO §151 et §166 (D-EBOX-PARTITION-CHECK, D-EBOX-PARTITION-NOTICE) — les partitions configurées que l'eBox connaît
     * (API Partition 1.3, lecture seule). Une partition inconnue est inscrite sur l'instance (une fois, pas à chaque passage) et
     * n'est pas lue. Un 403 est inscrit de la même façon et ne retire rien. Une liste illisible, de forme inattendue, incomplète
     * ou vide n'est pas vérifiable : rien n'est retiré, le contrôle précédent est laissé tel quel, la lecture n'est jamais bloquée.
     */
    private List<String> existingPartitions(Run run) {
        PartitionView view = partitionView(run);
        if (view.accessRefused() || view.ids() == null) {
            return run.partitions;
        }
        return run.partitions.stream().filter(view.ids()::contains).toList();
    }

    /**
     * TODO §166 (D-EBOX-TARGET-EXISTS, D-EBOX-PARTITION-NOTICE) — lecture de l'API Partition. {@code known} nul : pas d'URL, ou
     * liste non vérifiable. {@code forbidden} : HTTP 403, inscrit sur l'instance. Une liste vérifiable met le constat de
     * l'instance à jour, à la lecture comme au classement (TODO §175).
     */
    private PartitionView partitionView(Run run) {
        String api = param(run.config, "partitionApiUrl");
        if (api.isEmpty()) {
            forgetNotice(run);
            return PartitionView.unchecked();
        }
        try {
            Set<String> known = new LinkedHashSet<>(run.authorized(() -> client.partitions(api, run.access, run.enterpriseNumber)));
            if (known.isEmpty()) {
                // Une eBox qui a des partitions dédiées n'en rend pas zéro : la réponse ne permet pas de vérifier.
                if (unverifiableWarned.add(run.instance.id())) {
                    log.warn("{}: instance {} received an empty partition list, all configured partitions are read", TYPE,
                            run.instance.id());
                }
                return PartitionView.unchecked();
            }
            unverifiableWarned.remove(run.instance.id());
            List<String> missing = run.partitions.stream().filter(partition -> !known.contains(partition)).toList();
            if (missing.isEmpty()) {
                forgetNotice(run);
            } else {
                remember(run, EboxPartitionCheck.MISSING, String.join(", ", missing));
            }
            return PartitionView.of(known);
        } catch (EboxResourceException refused) {
            if (refused.status == 403) {
                remember(run, EboxPartitionCheck.FORBIDDEN, "");
                return PartitionView.refused();
            }
            warnUnverifiable(run, refused);
            return PartitionView.unchecked();
        } catch (RuntimeException unavailable) {
            warnUnverifiable(run, unavailable);
            return PartitionView.unchecked();
        }
    }

    private void warnUnverifiable(Run run, RuntimeException unavailable) {
        if (unverifiableWarned.add(run.instance.id())) {
            log.warn("{}: instance {} could not check its partitions ({}), all configured partitions are read", TYPE,
                    run.instance.id(), unavailable.getClass().getSimpleName());
        }
    }

    /** N'écrit et ne journalise que lorsque le constat change : un passage suivant identique ne répète pas le warn. */
    private void remember(Run run, String code, String detail) {
        EboxPartitionCheck next = new EboxPartitionCheck(code, detail);
        if (notices.find(run.instance.id()).filter(next::equals).isPresent()) {
            return;
        }
        notices.save(run.instance.id(), next);
        if (EboxPartitionCheck.FORBIDDEN.equals(code)) {
            log.warn("{}: instance {} Partition API refused the check (HTTP 403); the tenant admin sees it on the connector",
                    TYPE, run.instance.id());
        } else {
            log.warn("{}: instance {} skips partition(s) absent from the eBox: {}", TYPE, run.instance.id(), detail);
        }
    }

    private void forgetNotice(Run run) {
        if (notices.find(run.instance.id()).isEmpty()) {
            return;
        }
        notices.clear(run.instance.id());
    }

    /** {@code ids} nul quand la liste n'est pas vérifiable ou que l'API n'est pas configurée. */
    private record PartitionView(boolean accessRefused, Set<String> ids) {
        static PartitionView unchecked() {
            return new PartitionView(false, null);
        }

        static PartitionView refused() {
            return new PartitionView(true, null);
        }

        static PartitionView of(Set<String> ids) {
            return new PartitionView(false, Set.copyOf(ids));
        }
    }

    /**
     * TODO §150 et §151 (D-EBOX-ACTION, D-EBOX-MOVE) — opérations de service sur un message pris en charge par ce tenant dans cette
     * eBox, servies à un process seulement. {@code markActionExecuted} confirme une action ({@code PATCH .../messageActions/{actionId}},
     * {@code isExecuted: true}) ; sans {@code actionId}, l'action est la seule encore ouverte du message. {@code moveToPartition}
     * classe le message ({@code POST /ebox/messages/changePartition}) ; un refus sur un message déjà dans la cible vaut succès
     * ({@code eboxDejaClasse}). Toute autre erreur remonte : l'étape BPMN échoue et son incident se rejoue.
     */
    @Override
    public Map<String, Object> execute(ConnectorInstanceData instance, Map<String, Object> input, ConnectorCallContext context) {
        // Revue de clôture : ni l'API d'administration ni l'API M2M ne confirment une action eBox, seul un process le fait.
        // D-EBOX-DOSSIER : le dossier du process est obligatoire, c'est lui qui porte le lien vers le message.
        if (context == null || !context.fromProcess() || context.dossierId() == null) {
            throw new IllegalArgumentException(TYPE + ": service operations are only available from a process step bound to a dossier");
        }
        return perform(instance, input, context.dossierId());
    }

    @Override
    public Map<String, Object> execute(ConnectorInstanceData instance, Map<String, Object> input) {
        throw new IllegalArgumentException(TYPE + ": service operations are only available from a process step bound to a dossier");
    }

    private Map<String, Object> perform(ConnectorInstanceData instance, Map<String, Object> input, UUID dossierId) {
        Objects.requireNonNull(instance, "instance");
        Map<String, Object> params = input == null ? Map.of() : input;
        String operation = param(params, "operation");
        if (!MARK_ACTION_EXECUTED.equals(operation) && !MOVE_TO_PARTITION.equals(operation)) {
            throw new IllegalArgumentException(TYPE + " supports only the operations " + MARK_ACTION_EXECUTED + " and "
                    + MOVE_TO_PARTITION);
        }
        String registryId = param(params, "registry");
        String messageId = param(params, "messageId");
        String actionId = param(params, "actionId");
        if (!REGISTRY_ID.matcher(registryId).matches() || !MESSAGE_ID.matcher(messageId).matches()
                || (!actionId.isEmpty() && !MESSAGE_ID.matcher(actionId).matches())) {
            throw new IllegalArgumentException(TYPE + ": registry and messageId are required (eboxRegistre, eboxMessageId)");
        }
        String target = param(params, "targetPartition");
        if (MOVE_TO_PARTITION.equals(operation)) {
            if (!PARTITION.matcher(target).matches()) {
                throw new IllegalArgumentException(TYPE + ": targetPartition is required and must be a partition id");
            }
            if (partitions(instance.config()).contains(target)) {
                // Classer dans une partition lue la ferait relire et retirerait le message de la vue des agents du portail.
                throw new IllegalArgumentException(TYPE + ": targetPartition must not be one of the partitions read by this instance");
            }
        }
        Run run;
        try {
            validate(instance.config());
            run = new Run(instance, null);
        } catch (ConnectorValidationException invalid) {
            throw new IllegalStateException(invalid.getMessage());
        }
        EboxDossierBinding binding = journal.bindingOf(instance.tenantId(), dossierId)
                .orElseThrow(() -> new IllegalArgumentException(EboxUnbound.MESSAGE));
        if (!binding.enterpriseNumber().equals(run.enterpriseNumber) || !binding.registryId().equals(registryId)
                || !binding.messageId().equals(messageId)) {
            throw new IllegalArgumentException(TYPE + ": the message is not bound to this dossier");
        }
        if (journal.alreadyTaken(instance.tenantId(), run.enterpriseNumber, registryId, List.of(messageId)).isEmpty()) {
            throw new IllegalArgumentException(TYPE + ": the message was not taken from this eBox by this tenant");
        }
        if (MOVE_TO_PARTITION.equals(operation)) {
            requireMovable(instance, run, registryId, messageId, target);
        }
        Endpoint endpoint = endpoints(run).stream()
                .filter(candidate -> candidate.registryId().equals(registryId))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException(TYPE + ": message registry " + registryId + " has no active endpoint"));
        if (MOVE_TO_PARTITION.equals(operation)) {
            return move(run, endpoint, messageId, target);
        }
        if (actionId.isEmpty()) {
            List<JsonNode> statuses = run.authorized(() -> client.actionStatuses(endpoint.url(), run.access, messageId));
            List<String> open = statuses.stream()
                    .filter(status -> !status.path("isExecuted").asBoolean(false))
                    .map(status -> status.path("messageActionId").asString(""))
                    .toList();
            if (open.stream().anyMatch(id -> !MESSAGE_ID.matcher(id).matches())) {
                throw new IllegalStateException(TYPE + ": an open action of the message has an invalid id");
            }
            if (open.isEmpty() && !statuses.isEmpty()) {
                return Map.of("eboxActionExecutee", true, "eboxActionDejaFaite", true);
            }
            if (open.size() != 1) {
                throw new IllegalStateException(TYPE + ": the message has " + open.size()
                        + " open actions; name the one to confirm with actionId");
            }
            actionId = open.getFirst();
        }
        String confirmed = actionId;
        run.authorized(() -> {
            client.markActionExecuted(endpoint.url(), run.access, messageId, confirmed);
            return null;
        });
        log.info("{}: instance {} confirmed an action of a message of registry {}", TYPE, instance.id(), registryId);
        return Map.of("eboxActionExecutee", true, "eboxActionId", confirmed);
    }

    /**
     * TODO §151 (D-EBOX-MOVE) — la cible n'est lue par aucune instance {@code ebox-inbound} active de ce tenant sur cette eBox (le
     * message serait relu par elle), et le message a été lu dans une partition de l'instance appelée.
     */
    private void requireMovable(ConnectorInstanceData instance, Run run, String registryId, String messageId, String target) {
        for (ConnectorInstanceData other : instances.listByTenantId(instance.tenantId())) {
            if (!other.enabled() || !TYPE.equals(other.connectorType()) || !sameEbox(other, run.enterpriseNumber)) {
                continue;
            }
            if (readPartitions(other).contains(target)) {
                throw new IllegalArgumentException(TYPE + ": targetPartition " + target
                        + " is read by an active ebox-inbound instance of this eBox (" + other.name() + ")");
            }
        }
        String readFrom = journal.taken(instance.tenantId(), run.enterpriseNumber, registryId, messageId)
                .map(EboxTakenMessage::partition)
                .orElse("");
        if (!run.partitions.contains(readFrom)) {
            throw new IllegalArgumentException(TYPE + ": the message was not read from a partition of this instance");
        }
    }

    private static boolean sameEbox(ConnectorInstanceData other, String enterpriseNumber) {
        try {
            return enterpriseNumber(other.config()).equals(enterpriseNumber);
        } catch (ConnectorValidationException invalid) {
            return false;
        }
    }

    private static List<String> readPartitions(ConnectorInstanceData other) {
        try {
            return partitions(other.config());
        } catch (ConnectorValidationException invalid) {
            // Une instance mal configurée ne lit rien (poll refuse sa configuration).
            return List.of();
        }
    }

    /**
     * {@code changePartition}, idempotent au rejeu : sur un refus 400, 404 ou 409, ou quand le contrôle de la cible échoue
     * (403, cible absente d'une liste vérifiable), le message est relu ; s'il est déjà dans la cible (incident rejoué après un
     * premier déplacement réussi), l'étape passe avec {@code eboxDejaClasse} sans nouvel appel.
     */
    private Map<String, Object> move(Run run, Endpoint endpoint, String messageId, String target) {
        PartitionView view = partitionView(run);
        if (blocksMove(view, target) && currentPartition(run, endpoint, messageId).filter(target::equals).isPresent()) {
            log.info("{}: instance {} found a message of registry {} already in partition {}", TYPE, run.instance.id(),
                    endpoint.registryId(), target);
            return Map.of("eboxClasse", true, "eboxDejaClasse", true, "eboxPartitionCible", target);
        }
        if (view.accessRefused()) {
            throw new IllegalStateException(TYPE + ": the Partition API refused the check (HTTP 403); target partition " + target
                    + " was not verified. Grant this access the partition scope");
        }
        if (view.ids() != null && !view.ids().contains(target)) {
            throw new IllegalStateException(TYPE + ": target partition " + target
                    + " does not exist in this eBox; create it on the portal");
        }
        try {
            run.authorized(() -> {
                client.moveToPartition(endpoint.url(), run.access, messageId, target);
                return null;
            });
        } catch (EboxResourceException refused) {
            Optional<String> current = Optional.empty();
            if (refused.status == 400 || refused.status == 404 || refused.status == 409) {
                current = currentPartition(run, endpoint, messageId);
                if (current.filter(target::equals).isPresent()) {
                    log.info("{}: instance {} found a message of registry {} already in partition {}", TYPE, run.instance.id(),
                            endpoint.registryId(), target);
                    return Map.of("eboxClasse", true, "eboxDejaClasse", true, "eboxPartitionCible", target);
                }
            }
            throw new IllegalStateException(moveRefusal(refused.status, target, current.isPresent()), refused);
        }
        log.info("{}: instance {} moved a message of registry {} to partition {}", TYPE, run.instance.id(), endpoint.registryId(), target);
        return Map.of("eboxClasse", true, "eboxDejaClasse", false, "eboxPartitionCible", target);
    }

    /**
     * TODO §166 (D-EBOX-TARGET-EXISTS) — le contrôle empêche un premier classement vers une cible absente ou non vérifiable
     * (403). Il ne bloque pas un rejeu qui trouve le message déjà dans la cible.
     */
    private static boolean blocksMove(PartitionView view, String target) {
        return view.accessRefused() || (view.ids() != null && !view.ids().contains(target));
    }

    private Optional<String> currentPartition(Run run, Endpoint endpoint, String messageId) {
        try {
            return run.authorized(() -> client.message(endpoint.url(), run.access, messageId))
                    .map(message -> message.path("recipient").path("partition"))
                    .filter(JsonNode::isString)
                    .map(JsonNode::asString);
        } catch (RuntimeException unreadable) {
            log.warn("{}: instance {} could not read back a message it failed to move ({})", TYPE, run.instance.id(),
                    unreadable.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    private static String moveRefusal(int status, String target, boolean messageStillThere) {
        String prefix = TYPE + ": the eBox refused to move the message to partition " + target + " (HTTP " + status + "): ";
        return switch (status) {
            case 404 -> prefix + (messageStillThere ? "the target partition does not exist in this eBox; create it on the portal"
                    : "the message is no longer in this eBox (deleted or expired)");
            case 410 -> prefix + "the message is no longer in this eBox (expired or deleted)";
            case 403 -> prefix + "this access may not move the message";
            default -> prefix + "the message is not in the target partition; check the partition and the message";
        };
    }

    /** Un point d'accès en version 3.x d'un registre de messages, actif aujourd'hui. */
    record Endpoint(String registryId, String url) {}

    private List<Endpoint> endpoints(Run run) {
        List<JsonNode> registries = run.authorized(() -> client.registries(run.registryUrl, run.access));
        List<Endpoint> endpoints = new ArrayList<>();
        LocalDate today = LocalDate.now(clock.withZone(EBOX_ZONE));
        for (JsonNode registry : registries) {
            String id = registry.path("id").asString("");
            if (!REGISTRY_ID.matcher(id).matches()) {
                log.warn("{}: instance {} ignores a message registry with an invalid id", TYPE, run.instance.id());
                continue;
            }
            Optional<String> url = activeEndpoint(registry.path("endpoints"), today);
            if (url.isEmpty()) {
                log.info("{}: instance {} finds no active 3.x endpoint for message registry {}", TYPE, run.instance.id(), id);
                continue;
            }
            if (!allowedHost(url.get(), run.suffixes)) {
                log.warn("{}: instance {} ignores message registry {}: its host is not allowed", TYPE, run.instance.id(), id);
                continue;
            }
            endpoints.add(new Endpoint(id, url.get()));
        }
        return endpoints;
    }

    private static Optional<String> activeEndpoint(JsonNode endpoints, LocalDate today) {
        for (JsonNode endpoint : endpoints) {
            if (endpoint.path("isTemporarilyDeactivated").asBoolean(false)) {
                continue;
            }
            if (!endpoint.path("apiVersion").asString("").startsWith("3.")) {
                continue;
            }
            Optional<LocalDate> activation = date(endpoint.path("activationDate"));
            Optional<LocalDate> deactivation = date(endpoint.path("deactivationDate"));
            if (activation.isPresent() && activation.get().isAfter(today)) {
                continue;
            }
            if (deactivation.isPresent() && !deactivation.get().isAfter(today)) {
                continue;
            }
            String url = endpoint.path("url").asString("");
            if (!url.isBlank()) {
                return Optional.of(url.strip());
            }
        }
        return Optional.empty();
    }

    private void readPartition(Run run, Endpoint endpoint, String partition) {
        LocalDate today = LocalDate.now(clock.withZone(EBOX_ZONE));
        // Un message qui échoue toujours retient le curseur : la fenêtre ne remonte jamais au-delà de MAX_LOOKBACK_DAYS.
        LocalDate floor = today.minusDays(MAX_LOOKBACK_DAYS);
        LocalDate cursorDay = journal.readUntil(run.instance.id(), endpoint.registryId(), partition)
                .map(day -> day.minusDays(1))
                .orElse(today.minusDays(run.lookbackDays));
        LocalDate from = cursorDay.isBefore(floor) ? floor : cursorDay;
        List<JsonNode> listed = new ArrayList<>();
        boolean complete = false;
        try {
            for (int page = 1; page <= MAX_PAGES; page++) {
                int current = page;
                MessagePage result = run.authorized(() -> client.messages(endpoint.url(), run.access, partition, from, current, PAGE_SIZE));
                listed.addAll(result.items());
                if (result.items().size() < PAGE_SIZE || listed.size() >= result.totalItems()) {
                    complete = true;
                    break;
                }
            }
        } catch (RuntimeException failure) {
            log.warn("{}: instance {} could not list partition {} of message registry {} ({}), next attempt at the next poll", TYPE,
                    run.instance.id(), partition, endpoint.registryId(), failure.getClass().getSimpleName());
            return;
        }
        Map<String, JsonNode> byId = new LinkedHashMap<>();
        for (JsonNode message : listed) {
            String id = message.path("messageId").asString("");
            if (!MESSAGE_ID.matcher(id).matches()) {
                continue;
            }
            if (!inPartition(message, partition)) {
                // Le serveur a rendu un message d'une autre partition : il n'est jamais ouvert (D-EBOX-PARTITIONS).
                log.warn("{}: instance {} skips a message outside partition {}", TYPE, run.instance.id(), partition);
                continue;
            }
            byId.putIfAbsent(id, message);
        }
        Set<String> taken = byId.isEmpty() ? Set.of()
                : journal.alreadyTaken(run.instance.tenantId(), run.enterpriseNumber, endpoint.registryId(), byId.keySet());
        List<JsonNode> candidates = byId.values().stream()
                .filter(message -> !taken.contains(message.path("messageId").asString("")))
                .sorted(Comparator.comparing(message -> message.path("receiptDate").asString("")))
                .toList();
        boolean allTaken = complete;
        for (JsonNode message : candidates) {
            if (run.taken >= inbound.maxMessagesPerPoll()) {
                allTaken = false;
                break;
            }
            try {
                if (!take(run, endpoint, partition, message)) {
                    allTaken = false;
                }
            } catch (EboxClient.EboxTransportException | EboxUnauthorizedException unavailable) {
                log.warn("{}: instance {} stops reading partition {} of message registry {} ({})", TYPE, run.instance.id(), partition,
                        endpoint.registryId(), unavailable.getMessage());
                allTaken = false;
                break;
            }
        }
        if (allTaken) {
            journal.advance(run.instance.id(), endpoint.registryId(), partition, today);
        }
    }

    private static boolean inPartition(JsonNode message, String partition) {
        JsonNode recipientPartition = message.path("recipient").path("partition");
        // Partition absente : étrangère. Un registre qui ignore le filtre rendrait sinon toute la boîte principale.
        return recipientPartition.isString() && partition.equals(recipientPartition.asString());
    }

    /** Remet un message ; faux s'il doit être relu au passage suivant. */
    private boolean take(Run run, Endpoint endpoint, String partition, JsonNode message) {
        String messageId = message.path("messageId").asString();
        List<InboundAttachment> attachments = new ArrayList<>();
        List<String> notImported = new ArrayList<>();
        long kept = 0;
        int index = 0;
        for (JsonNode attachment : message.path("attachments")) {
            String name = fileName(attachment, ++index);
            if (index > MAX_ATTACHMENTS) {
                notImported.add(name);
                continue;
            }
            double sizeKb = attachment.path("size").asDouble(0);
            if (sizeKb * 1024 > inbound.maxAttachmentBytes() || kept + sizeKb * 1024 > inbound.maxMessageBytes()) {
                notImported.add(name);
                continue;
            }
            String attachmentId = attachment.path("attachmentId").asString("");
            if (!MESSAGE_ID.matcher(attachmentId).matches()) {
                notImported.add(name);
                continue;
            }
            try {
                byte[] content = run.authorized(() -> client.attachment(endpoint.url(), run.access, messageId, attachmentId,
                        inbound.maxAttachmentBytes()));
                if (kept + content.length > inbound.maxMessageBytes()) {
                    // Plafond par message (app.inbound.max-message-bytes), comme pour l'e-mail : la pièce est nommée, pas gardée.
                    notImported.add(name);
                    continue;
                }
                kept += content.length;
                attachments.add(new InboundAttachment(name, mediaType(attachment), content));
            } catch (EboxResourceException refused) {
                if (refused.status == 403) {
                    log.warn("{}: instance {} may not read an attachment of message {} (HTTP 403), retried at the next poll", TYPE,
                            run.instance.id(), messageId);
                    rememberFailure(run, endpoint, messageId, "HTTP_403");
                    return false;
                }
                notImported.add(name);
            }
        }
        String body = null;
        if (message.path("hasBody").asBoolean(false)) {
            try {
                body = run.authorized(() -> client.body(endpoint.url(), run.access, messageId))
                        .map(text -> localized(text, run.language))
                        .map(text -> text.length() > inbound.maxBodyChars() ? text.substring(0, inbound.maxBodyChars()) : text)
                        .orElse(null);
            } catch (EboxResourceException refused) {
                body = null;
            }
        }
        WorkflowTriggerEvent event = event(run, endpoint, partition, message, body, attachments, notImported);
        List<String> storedRefs = new ArrayList<>();
        boolean[] lostRace = {false};
        try {
            transactions.executeWithoutResult(status -> {
                PollingTriggerConnector.EventDelivery.Outcome outcome = run.delivery.deliverAndReport(event);
                storedRefs.addAll(outcome.storedRefs());
                if (!outcome.orphanedRefs().isEmpty()) {
                    // TODO §175 (D-EBOX-PURGE) : la remise échoue pour que l'effacement soit repris et le message relu.
                    storedRefs.addAll(outcome.orphanedRefs());
                    throw new IllegalStateException("an attachment could not be erased");
                }
                EboxTakenMessage entry = new EboxTakenMessage(run.instance.tenantId(), run.enterpriseNumber, endpoint.registryId(),
                        messageId, partition, run.instance.id(), clock.instant(), outcome.dossierId());
                if (!journal.recordTaken(entry)) {
                    // Pris entre-temps par une autre instance qui lit la même eBox : ce courrier-ci est annulé.
                    lostRace[0] = true;
                    status.setRollbackOnly();
                    return;
                }
                journal.clearFailure(run.instance.tenantId(), run.instance.id(), endpoint.registryId(), messageId);
                if (outcome.rejectedAttachments() > 0) {
                    log.warn("{}: instance {} message {}: {} attachment(s) refused by the checks, the mail keeps the others", TYPE,
                            run.instance.id(), messageId, outcome.rejectedAttachments());
                }
            });
        } catch (RuntimeException failure) {
            purge(run.instance.tenantId(), storedRefs);
            if (!lostRace[0]) {
                rememberFailure(run, endpoint, messageId, failure.getClass().getSimpleName());
            }
            log.warn("{}: instance {} message {} could not be taken in ({}), retried at the next poll", TYPE, run.instance.id(), messageId,
                    failure.getClass().getSimpleName());
            return false;
        }
        if (lostRace[0]) {
            // Transaction sans gestionnaire Spring : setRollbackOnly ne lève pas, les fichiers restent à effacer.
            purge(run.instance.tenantId(), storedRefs);
            return false;
        }
        run.taken++;
        return true;
    }

    /** Efface les pièces dont la remise a été annulée. Un second essai est sans effet (suppression idempotente). */
    private void purge(String tenantId, List<String> storedRefs) {
        for (String storageRef : storedRefs) {
            try {
                storage.delete(tenantId, storageRef);
            } catch (RuntimeException failure) {
                log.warn("{}: a stored attachment could not be deleted after rollback ({})", TYPE, failure.getClass().getSimpleName());
            }
        }
    }

    private void rememberFailure(Run run, Endpoint endpoint, String messageId, String reason) {
        journal.recordFailure(run.instance.tenantId(), run.instance.id(), run.enterpriseNumber, endpoint.registryId(), messageId,
                reason, clock.instant());
    }

    private WorkflowTriggerEvent event(Run run, Endpoint endpoint, String partition, JsonNode message, String body,
            List<InboundAttachment> attachments, List<String> notImported) {
        @SuppressWarnings("unchecked")
        Map<String, Object> messageMap = objectMapper.convertValue(message, Map.class);
        Map<String, Object> payload = new HashMap<>();
        payload.put("message", messageMap);
        payload.put("registre", endpoint.registryId());
        payload.put("partition", partition);
        payload.put("corps", body == null ? "" : body);
        // Raccourcis prêts à mapper : l'objet dans la langue préférée, l'expéditeur par son numéro BCE.
        payload.put("objet", localized(message.path("subject"), run.language));
        payload.put("expediteur", message.path("sender").path("enterpriseNumber").asString(""));
        Map<String, Object> fields = new LinkedHashMap<>(run.defaults);
        for (Map.Entry<String, Object> path : run.fieldPaths.entrySet()) {
            Object value = mapper.read(payload, String.valueOf(path.getValue()));
            if (value != null && !(value instanceof String text && text.isBlank())) {
                fields.put(path.getKey(), value);
            }
        }
        Map<String, Object> variables = new LinkedHashMap<>();
        for (Map.Entry<String, Object> path : run.variablePaths.entrySet()) {
            Object value = mapper.read(payload, String.valueOf(path.getValue()));
            if (value != null) {
                variables.put(path.getKey(), value);
            }
        }
        variables.keySet().removeAll(PLATFORM_VARIABLES);
        variables.keySet().removeAll(InboundMailRouting.PLATFORM_VARIABLES);
        variables.put("eboxMessageId", message.path("messageId").asString());
        variables.put("eboxRegistre", endpoint.registryId());
        variables.put("eboxPartition", partition);
        variables.put("eboxEntreprise", run.enterpriseNumber);
        putText(variables, "eboxExpediteur", message.path("sender").path("enterpriseNumber"));
        putText(variables, "eboxApplication", message.path("senderApplicationId"));
        putText(variables, "eboxTypeMessage", message.path("messageTypeId"));
        String subject = localized(message.path("subject"), run.language);
        if (!subject.isBlank()) {
            variables.put("eboxObjet", subject.length() > 500 ? subject.substring(0, 500) : subject);
        }
        putText(variables, "eboxRecuLe", message.path("receiptDate"));
        putText(variables, "eboxExpireLe", message.path("expirationDate"));
        putText(variables, "eboxDateLimiteReponse", message.path("replyDueDate"));
        // TODO §151 (D-EBOX-REGISTERED) — « notApplicable » n'est pas un recommandé.
        String registeredType = message.path("registeredMailType").asString("");
        boolean registered = !registeredType.isBlank() && !"notApplicable".equals(registeredType);
        variables.put("eboxRecommande", message.path("isRegisteredMail").asBoolean(false) || registered);
        if (registered && REGISTERED_TYPES.contains(registeredType)) {
            variables.put("eboxTypeRecommande", registeredType);
        }
        variables.put("eboxActionRequise", message.path("hasMessageActions").asBoolean(false));
        variables.put("eboxReponseAutorisee", message.path("isReplyAuthorized").asBoolean(false));
        if (body != null && !body.isBlank()) {
            variables.put("eboxCorps", body);
        }
        if (!notImported.isEmpty()) {
            variables.put("eboxPiecesNonImportees", List.copyOf(notImported));
        }
        return new WorkflowTriggerEvent(text(run.config, "processKey"), text(run.config, "dossierTypeCode"), fields, variables, null,
                attachments, true);
    }

    /** Une interrogation d'une instance : configuration lue une fois, jeton renouvelé au plus une fois. */
    private final class Run {

        private final ConnectorInstanceData instance;
        private final ConnectorInstanceData oauthInstance;
        private final EventDelivery delivery;
        private final Map<String, Object> config;
        private final String enterpriseNumber;
        private final List<String> partitions;
        private final List<String> suffixes;
        private final String registryUrl;
        private final int lookbackDays;
        private final String language;
        private final Map<String, Object> fieldPaths;
        private final Map<String, Object> variablePaths;
        private final Map<String, Object> defaults;
        private Access access;
        private boolean renewed;
        private int taken;

        private Run(ConnectorInstanceData instance, EventDelivery delivery) {
            this.instance = instance;
            this.delivery = delivery;
            this.config = instance.config();
            this.oauthInstance = new ConnectorInstanceData(instance.id(), instance.tenantId(), instance.name(), instance.connectorType(),
                    instance.enabled(), oauthConfig(config));
            this.enterpriseNumber = enterpriseNumber(config);
            this.partitions = partitions(config);
            this.suffixes = suffixes(config);
            this.registryUrl = text(config, "registryUrl");
            this.lookbackDays = lookbackDays(config);
            this.language = language(config);
            Map<String, Object> mapping = InboundMailRouting.asMap(config.get("mapping"));
            this.fieldPaths = InboundMailRouting.asMap(mapping.get("fields"));
            this.variablePaths = InboundMailRouting.asMap(mapping.get("variables"));
            this.defaults = InboundMailRouting.asMap(config.get("defaultFields"));
            this.access = new Access(tokenProvider.accessToken(oauthInstance), onBehalfOf(config) ? enterpriseNumber : null);
        }

        /** Appel à l'eBox ; un 401 renouvelle le jeton une seule fois par passage, puis l'erreur remonte. */
        private <T> T authorized(Supplier<T> call) {
            try {
                return call.get();
            } catch (EboxUnauthorizedException refused) {
                if (renewed || !tokenProvider.invalidate(oauthInstance)) {
                    throw refused;
                }
                renewed = true;
                access = new Access(tokenProvider.accessToken(oauthInstance), access.onBehalfOf());
                return call.get();
            }
        }
    }

    private boolean allowedHost(String url, List<String> suffixes) {
        URI uri;
        try {
            uri = URI.create(url);
            guard.assertSafe(url);
        } catch (IllegalArgumentException refused) {
            return false;
        }
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        if (uri.getUserInfo() != null || uri.getRawFragment() != null || host.isEmpty()) {
            return false;
        }
        if (guard.isLocalLoopback(host)) {
            return true;
        }
        if (!"https".equalsIgnoreCase(uri.getScheme())) {
            return false;
        }
        return suffixes.stream().anyMatch(suffix -> host.equals(suffix) || host.endsWith("." + suffix));
    }

    private void requireAllowedHost(String url, List<String> suffixes, String key) {
        if (!allowedHost(url, suffixes)) {
            throw new ConnectorValidationException(key + " must be an https URL on an allowed domain (allowedHostSuffixes)");
        }
    }

    private static Map<String, Object> oauthConfig(Map<String, Object> config) {
        Map<String, Object> copy = new HashMap<>(config);
        copy.put("oauthClientAuthMethod", OAuth2TokenProvider.METHOD_JWT);
        Object scope = copy.get("oauthScope");
        if (scope == null || String.valueOf(scope).isBlank()) {
            copy.put("oauthScope", DEFAULT_SCOPE);
        }
        return copy;
    }

    static String enterpriseNumber(Map<String, Object> config) {
        String value = text(config, "enterpriseNumber").replace(".", "").replace(" ", "");
        if (!ENTERPRISE_NUMBER.matcher(value).matches()) {
            throw new ConnectorValidationException("enterpriseNumber must be a ten-digit CBE number starting with 0 or 1");
        }
        return value;
    }

    static List<String> partitions(Map<String, Object> config) {
        Object raw = config.get("partitions");
        List<String> values = new ArrayList<>();
        if (raw instanceof List<?> list) {
            list.forEach(item -> values.add(String.valueOf(item)));
        } else if (raw != null) {
            values.addAll(List.of(String.valueOf(raw).split("[,;\\n]")));
        }
        Set<String> partitions = new LinkedHashSet<>();
        for (String value : values) {
            String partition = value.strip();
            if (partition.isEmpty()) {
                continue;
            }
            if (!PARTITION.matcher(partition).matches()) {
                throw new ConnectorValidationException("partitions contains an invalid partition id");
            }
            partitions.add(partition);
        }
        if (partitions.isEmpty()) {
            throw new ConnectorValidationException("partitions is required: Myrmacta only reads partitions dedicated to it");
        }
        if (partitions.size() > MAX_PARTITIONS) {
            throw new ConnectorValidationException("partitions accepts at most " + MAX_PARTITIONS + " partitions");
        }
        return List.copyOf(partitions);
    }

    private static List<String> suffixes(Map<String, Object> config) {
        String raw = InboundMailRouting.stringOr(config.get("allowedHostSuffixes"), DEFAULT_SUFFIXES);
        List<String> suffixes = new ArrayList<>();
        for (String value : raw.split(",")) {
            String suffix = value.strip().toLowerCase(Locale.ROOT);
            if (suffix.startsWith(".")) {
                suffix = suffix.substring(1);
            }
            if (suffix.isEmpty()) {
                continue;
            }
            if (!HOST_SUFFIX.matcher(suffix).matches()) {
                throw new ConnectorValidationException("allowedHostSuffixes must list domain names such as socialsecurity.be");
            }
            suffixes.add(suffix);
        }
        if (suffixes.isEmpty()) {
            throw new ConnectorValidationException("allowedHostSuffixes must list at least one domain");
        }
        return List.copyOf(suffixes);
    }

    private static int lookbackDays(Map<String, Object> config) {
        int days = InboundMailRouting.intOr(config.get("initialLookbackDays"), DEFAULT_LOOKBACK_DAYS);
        if (days < 1 || days > MAX_LOOKBACK_DAYS) {
            throw new ConnectorValidationException("initialLookbackDays must be between 1 and " + MAX_LOOKBACK_DAYS);
        }
        return days;
    }

    private static String language(Map<String, Object> config) {
        String language = InboundMailRouting.stringOr(config.get("language"), "fr").strip().toLowerCase(Locale.ROOT);
        if (!LANGUAGES.contains(language)) {
            throw new ConnectorValidationException("language must be fr, nl or de");
        }
        return language;
    }

    private static boolean onBehalfOf(Map<String, Object> config) {
        Object value = config.get("onBehalfOf");
        return Boolean.TRUE.equals(value) || (value instanceof String text && "true".equalsIgnoreCase(text.strip()));
    }

    /** Texte dans la langue préférée, sinon dans la première langue présente (fr, nl, de). */
    static String localized(JsonNode text, String language) {
        if (text == null || !text.isObject()) {
            return text != null && text.isString() ? text.asString() : "";
        }
        String preferred = text.path(language).asString("");
        if (!preferred.isBlank()) {
            return preferred;
        }
        for (String other : List.of("fr", "nl", "de")) {
            String value = text.path(other).asString("");
            if (!value.isBlank()) {
                return value;
            }
        }
        return "";
    }

    private static String fileName(JsonNode attachment, int index) {
        String name = attachment.path("fileName").asString("").replaceAll("[\\p{Cntrl}/\\\\]", "_").strip();
        if (name.isEmpty()) {
            name = "piece-" + index;
        }
        return name.length() > 200 ? name.substring(name.length() - 200) : name;
    }

    private static String mediaType(JsonNode attachment) {
        String type = attachment.path("mediaType").asString("").strip().toLowerCase(Locale.ROOT);
        return type.matches("[a-z0-9.+-]+/[a-z0-9.+-]+") ? type : "application/octet-stream";
    }

    private static Optional<LocalDate> date(JsonNode node) {
        String value = node.asString("");
        if (value.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(LocalDate.parse(value.length() > 10 ? value.substring(0, 10) : value));
        } catch (DateTimeParseException unreadable) {
            return Optional.empty();
        }
    }

    private static void putText(Map<String, Object> variables, String key, JsonNode node) {
        String value = node.asString("");
        if (!value.isBlank() && value.length() <= 200) {
            variables.put(key, value);
        }
    }

    private static String param(Map<String, Object> params, String key) {
        Object value = params.get(key);
        return value == null ? "" : String.valueOf(value).strip();
    }

    private static String text(Map<String, Object> config, String key) {
        Object value = config.get(key);
        if (value == null || String.valueOf(value).isBlank()) {
            throw new ConnectorValidationException(key + " is required");
        }
        return String.valueOf(value).strip();
    }
}
