package be.myrmacta.infrastructure.connector;

import be.myrmacta.domain.connector.model.ConnectorInstanceData;
import be.myrmacta.domain.connector.port.in.ConnectorTriggerRuntime;
import be.myrmacta.domain.connector.port.out.ConnectorInstanceRepository;
import be.myrmacta.domain.connector.port.out.ConnectorScheduleStateRepository;
import be.myrmacta.infrastructure.config.InboundConnectorProperties;
import be.myrmacta.infrastructure.config.TenantProperties;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Component;

/**
 * TODO §184 (D-TRIGGER-JOB) — decides when a connector instance is triggered. One mechanism for every
 * polled or cron-based type: the slot is claimed with a compare-and-set before the trigger, so two
 * executors never fire the same due date (TODO §79), and each instance is isolated from the others.
 *
 * <ul>
 *   <li>{@code scheduler} and {@code batch-import} follow {@code cronExpression}; a failed trigger
 *       releases the slot and is retried on the next tick.</li>
 *   <li>Inbound polling types follow {@code pollSeconds}; a failed poll keeps the slot, so a broken
 *       mailbox (expired password, unreachable host) is retried at its own interval only: no hammering,
 *       no account lock-out.</li>
 * </ul>
 */
@Component
class ConnectorTriggerJob {

    private static final Logger log = LoggerFactory.getLogger(ConnectorTriggerJob.class);
    private static final Set<String> SCHEDULER_TYPES = Set.of("scheduler");
    private static final Set<String> BATCH_IMPORT_TYPES = Set.of("batch-import");
    static final Set<String> INBOUND_TYPES =
            Set.of("imap-inbound", "graph-mail-inbound", "azure-service-bus", "sftp-pdf-inbound", "ebox-inbound");
    private static final int DEFAULT_POLL_SECONDS = 60;

    private final ConnectorInstanceRepository connectorInstanceRepository;
    private final ConnectorScheduleStateRepository scheduleStateRepository;
    private final ConnectorTriggerRuntime connectorTriggerRuntime;
    private final TenantProperties tenantProperties;
    private final InboundConnectorProperties inbound;

    ConnectorTriggerJob(
            ConnectorInstanceRepository connectorInstanceRepository,
            ConnectorScheduleStateRepository scheduleStateRepository,
            ConnectorTriggerRuntime connectorTriggerRuntime,
            TenantProperties tenantProperties,
            InboundConnectorProperties inbound) {
        this.connectorInstanceRepository = Objects.requireNonNull(connectorInstanceRepository, "connectorInstanceRepository");
        this.scheduleStateRepository = Objects.requireNonNull(scheduleStateRepository, "scheduleStateRepository");
        this.connectorTriggerRuntime = Objects.requireNonNull(connectorTriggerRuntime, "connectorTriggerRuntime");
        this.tenantProperties = Objects.requireNonNull(tenantProperties, "tenantProperties");
        this.inbound = Objects.requireNonNull(inbound, "inbound");
    }

    @Scheduled(fixedDelayString = "${app.connector.scheduler.poll-delay:1m}")
    void pollScheduler() {
        processScheduler(Instant.now());
    }

    @Scheduled(fixedDelayString = "${app.connector.batch-import.poll-delay:1m}")
    void pollBatchImport() {
        processBatchImport(Instant.now());
    }

    @Scheduled(fixedDelayString = "${app.inbound.poll-delay:15s}", initialDelayString = "${app.inbound.initial-delay:30s}")
    void pollInbound() {
        processInbound(Instant.now());
    }

    void processScheduler(Instant tickTime) {
        process(SCHEDULER_TYPES, Cadence.CRON, tickTime);
    }

    void processBatchImport(Instant tickTime) {
        process(BATCH_IMPORT_TYPES, Cadence.CRON, tickTime);
    }

    void processInbound(Instant tickTime) {
        process(INBOUND_TYPES, Cadence.INTERVAL, tickTime);
    }

    private void process(Set<String> types, Cadence cadence, Instant tickTime) {
        // Les colonnes sont à la microseconde (PostgreSQL) : un créneau pris à la nanoseconde ne se retrouverait pas par
        // égalité au moment de le rendre (revue D5).
        Instant now = tickTime.truncatedTo(ChronoUnit.MICROS);
        for (ConnectorInstanceData instance : connectorInstanceRepository.listByTenantId(tenantProperties.id())) {
            if (types.contains(instance.connectorType()) && instance.enabled()) {
                trigger(instance, cadence, now);
            }
        }
    }

    private void trigger(ConnectorInstanceData instance, Cadence cadence, Instant now) {
        Instant previous = null;
        boolean claimed = false;
        try {
            Optional<Instant> last = scheduleStateRepository.findLastTriggeredAt(instance.id());
            previous = last.orElse(null);
            if (!isDue(instance, cadence, last, now)
                    || !scheduleStateRepository.claimTrigger(instance.id(), previous, now)) {
                return;
            }
            claimed = true;
            connectorTriggerRuntime.onIncomingEvent(instance, Map.of());
        } catch (RuntimeException | StackOverflowError failure) {
            if (claimed && cadence == Cadence.CRON) {
                scheduleStateRepository.releaseTrigger(instance.id(), previous, now);
            }
            // Message neutre : le détail peut citer l'hôte, jamais un secret.
            log.warn("{}: instance {} failed this trigger, {}: {}", instance.connectorType(), instance.id(),
                    cadence == Cadence.CRON ? "will retry next cycle"
                            : "next attempt in " + Math.max(pollSeconds(instance.config()), inbound.minPollSeconds()) + " s",
                    failure.getMessage());
            log.debug("{}: instance {} trigger failure", instance.connectorType(), instance.id(), failure);
        }
    }

    private boolean isDue(ConnectorInstanceData instance, Cadence cadence, Optional<Instant> last, Instant now) {
        if (last.isEmpty()) {
            return true;
        }
        if (cadence == Cadence.INTERVAL) {
            int seconds = Math.max(pollSeconds(instance.config()), inbound.minPollSeconds());
            return !last.get().plus(Duration.ofSeconds(seconds)).isAfter(now);
        }
        if (!(instance.config().get("cronExpression") instanceof String expression)) {
            return false;
        }
        ZonedDateTime next = CronExpression.parse(expression).next(ZonedDateTime.ofInstant(last.get(), ZoneOffset.UTC));
        return next != null && !next.isAfter(ZonedDateTime.ofInstant(now, ZoneOffset.UTC));
    }

    private static int pollSeconds(Map<String, Object> config) {
        Object value = config.get("pollSeconds");
        if (value == null) {
            return DEFAULT_POLL_SECONDS;
        }
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (NumberFormatException ex) {
            return DEFAULT_POLL_SECONDS;
        }
    }

    private enum Cadence {
        CRON,
        INTERVAL
    }
}
