package be.myrmacta.infrastructure.connector.kafka;

import be.myrmacta.domain.connector.model.ConnectorInstanceData;
import be.myrmacta.domain.connector.port.in.ConnectorTriggerRuntime;
import be.myrmacta.domain.connector.port.out.ConnectorInstanceRepository;
import be.myrmacta.infrastructure.config.TenantProperties;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/**
 * Decides which {@code kafka}-type connector instances should have a running consumer — same
 * poll-based pattern as {@code ConnectorTriggerJob}/{@code ConnectorTriggerJob}
 * (D-KAFKA-LIFECYCLE, design), not event-driven: {@code ManageConnectorInstanceUseCaseImpl} has no
 * lifecycle hook today, and adding one would touch a class shared by every connector type. Each
 * reconcile diffs desired (enabled {@code kafka} instances) against running consumers: starts
 * missing ones, stops removed/disabled ones, restarts ones whose config changed.
 *
 * <p>TODO §184 — a message is processed in one transaction. A transient failure (database unreachable,
 * lock, timeout) propagates to the container, which keeps the offset uncommitted and redelivers; any
 * other failure is permanent: the message is logged and skipped so it never blocks its partition.
 */
@Component
class KafkaConsumerReconciler {

    private static final Logger log = LoggerFactory.getLogger(KafkaConsumerReconciler.class);
    private static final String KAFKA_TYPE = "kafka";
    private static final int MAX_CAUSE_DEPTH = 10;

    private final ConnectorInstanceRepository connectorInstanceRepository;
    private final ConnectorTriggerRuntime connectorTriggerRuntime;
    private final TenantProperties tenantProperties;
    private final KafkaConsumerFactory consumerFactory;
    private final ObjectMapper objectMapper;
    private final TransactionOperations transactions;
    private final Map<UUID, Running> running = new ConcurrentHashMap<>();

    @Autowired
    KafkaConsumerReconciler(
            ConnectorInstanceRepository connectorInstanceRepository,
            ConnectorTriggerRuntime connectorTriggerRuntime,
            TenantProperties tenantProperties,
            KafkaConsumerFactory consumerFactory,
            ObjectMapper objectMapper,
            PlatformTransactionManager transactionManager) {
        this(connectorInstanceRepository, connectorTriggerRuntime, tenantProperties, consumerFactory, objectMapper,
                new TransactionTemplate(transactionManager));
    }

    /** Without a transaction: unit tests of the reconciler alone. */
    KafkaConsumerReconciler(
            ConnectorInstanceRepository connectorInstanceRepository,
            ConnectorTriggerRuntime connectorTriggerRuntime,
            TenantProperties tenantProperties,
            KafkaConsumerFactory consumerFactory,
            ObjectMapper objectMapper) {
        this(connectorInstanceRepository, connectorTriggerRuntime, tenantProperties, consumerFactory, objectMapper,
                TransactionOperations.withoutTransaction());
    }

    KafkaConsumerReconciler(
            ConnectorInstanceRepository connectorInstanceRepository,
            ConnectorTriggerRuntime connectorTriggerRuntime,
            TenantProperties tenantProperties,
            KafkaConsumerFactory consumerFactory,
            ObjectMapper objectMapper,
            TransactionOperations transactions) {
        this.connectorInstanceRepository =
                Objects.requireNonNull(connectorInstanceRepository, "connectorInstanceRepository");
        this.connectorTriggerRuntime = Objects.requireNonNull(connectorTriggerRuntime, "connectorTriggerRuntime");
        this.tenantProperties = Objects.requireNonNull(tenantProperties, "tenantProperties");
        this.consumerFactory = Objects.requireNonNull(consumerFactory, "consumerFactory");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
        this.transactions = Objects.requireNonNull(transactions, "transactions");
    }

    @Scheduled(fixedDelayString = "${app.connector.kafka.reconcile-interval:30s}")
    void reconcile() {
        Map<UUID, ConnectorInstanceData> desired = new LinkedHashMap<>();
        for (ConnectorInstanceData instance : connectorInstanceRepository.listByTenantId(tenantProperties.id())) {
            if (KAFKA_TYPE.equals(instance.connectorType()) && instance.enabled()) {
                desired.put(instance.id(), instance);
            }
        }

        for (UUID instanceId : new ArrayList<>(running.keySet())) {
            if (!desired.containsKey(instanceId)) {
                stop(instanceId);
            }
        }

        for (ConnectorInstanceData instance : desired.values()) {
            Running existing = running.get(instance.id());
            if (existing == null) {
                start(instance);
            } else if (!existing.config().equals(instance.config())) {
                stop(instance.id());
                start(instance);
            }
        }
    }

    private void start(ConnectorInstanceData instance) {
        try {
            KafkaConsumerHandle handle = consumerFactory.start(instance, rawValue -> handleMessage(instance, rawValue));
            running.put(instance.id(), new Running(instance.config(), handle));
        } catch (RuntimeException failure) {
            log.warn(
                    "kafka: failed to start consumer for instance {}, will retry next reconcile: {}",
                    instance.id(), failure.getMessage(), failure);
        }
    }

    private void stop(UUID instanceId) {
        Running removed = running.remove(instanceId);
        if (removed == null) {
            return;
        }
        try {
            removed.handle().stop();
        } catch (RuntimeException failure) {
            log.warn("kafka: failed to stop consumer for instance {}: {}", instanceId, failure.getMessage(), failure);
        }
    }

    private void handleMessage(ConnectorInstanceData instance, String rawValue) {
        try {
            Object payload = objectMapper.readValue(rawValue, Object.class);
            transactions.executeWithoutResult(status -> connectorTriggerRuntime.onIncomingEvent(instance, payload));
        } catch (RuntimeException failure) {
            if (isTransient(failure)) {
                log.warn("kafka: message on topic {} for instance {} not processed, will be redelivered: {}",
                        instance.config().get("topic"), instance.id(), failure.getClass().getSimpleName());
                throw failure;
            }
            log.warn(
                    "kafka: message on topic {} for instance {} failed, skipped: {}",
                    instance.config().get("topic"), instance.id(), failure.getMessage(), failure);
        }
    }

    /** Connection, resource, lock and shutdown SQLSTATE classes: PostgreSQL's 08, 40, 53 and 57P. */
    private static boolean isTransient(Throwable failure) {
        Throwable cause = failure;
        for (int depth = 0; cause != null && depth < MAX_CAUSE_DEPTH; depth++, cause = cause.getCause()) {
            if (cause instanceof TransientDataAccessException
                    || cause instanceof RecoverableDataAccessException
                    || cause instanceof DataAccessResourceFailureException
                    || cause instanceof CannotCreateTransactionException) {
                return true;
            }
            if (cause instanceof SQLException sql && sql.getSQLState() != null) {
                String state = sql.getSQLState();
                if (state.startsWith("08") || state.startsWith("40") || state.startsWith("53") || state.startsWith("57P")) {
                    return true;
                }
            }
        }
        return false;
    }

    private record Running(Map<String, Object> config, KafkaConsumerHandle handle) {}
}
