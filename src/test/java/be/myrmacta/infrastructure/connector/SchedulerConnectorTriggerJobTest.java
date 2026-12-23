package be.myrmacta.infrastructure.connector;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import be.myrmacta.domain.connector.model.ConnectorInstanceData;
import be.myrmacta.domain.connector.port.in.ConnectorTriggerRuntime;
import be.myrmacta.domain.connector.port.out.ConnectorInstanceRepository;
import be.myrmacta.domain.connector.port.out.ConnectorScheduleStateRepository;
import be.myrmacta.infrastructure.config.InboundConnectorProperties;
import be.myrmacta.infrastructure.config.TenantProperties;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SchedulerConnectorTriggerJobTest {

    private static final String TENANT = "tenant_dev";
    private static final Instant NOW = Instant.parse("2026-09-01T12:00:30Z");

    private ConnectorInstanceRepository connectorInstanceRepository;
    private ConnectorScheduleStateRepository scheduleStateRepository;
    private ConnectorTriggerRuntime connectorTriggerRuntime;
    private ConnectorTriggerJob job;

    @BeforeEach
    void setUp() {
        connectorInstanceRepository = mock(ConnectorInstanceRepository.class);
        scheduleStateRepository = mock(ConnectorScheduleStateRepository.class);
        when(scheduleStateRepository.claimTrigger(any(), any(), any())).thenReturn(true);
        connectorTriggerRuntime = mock(ConnectorTriggerRuntime.class);
        job = new ConnectorTriggerJob(
                connectorInstanceRepository,
                scheduleStateRepository,
                connectorTriggerRuntime,
                new TenantProperties(TENANT),
                InboundConnectorProperties.defaults());
    }

    @Test
    void process_instanceDueEveryMinute_triggersAndUpdatesState() {
        ConnectorInstanceData instance = schedulerInstance("0 * * * * *");
        when(connectorInstanceRepository.listByTenantId(TENANT)).thenReturn(List.of(instance));
        when(scheduleStateRepository.findLastTriggeredAt(instance.id()))
                .thenReturn(Optional.of(Instant.parse("2026-09-01T11:59:00Z")));

        job.processScheduler(NOW);

        verify(connectorTriggerRuntime).onIncomingEvent(instance, Map.of());
        verify(scheduleStateRepository).claimTrigger(eq(instance.id()), any(), eq(NOW));
    }

    @Test
    void process_instanceNotYetDue_neverTriggers() {
        ConnectorInstanceData instance = schedulerInstance("0 0 0 1 1 *");
        when(connectorInstanceRepository.listByTenantId(TENANT)).thenReturn(List.of(instance));
        when(scheduleStateRepository.findLastTriggeredAt(instance.id()))
                .thenReturn(Optional.of(Instant.parse("2026-09-01T11:59:00Z")));

        job.processScheduler(NOW);

        verify(connectorTriggerRuntime, never()).onIncomingEvent(any(), any());
        verify(scheduleStateRepository, never()).claimTrigger(eq(instance.id()), any(), any());
    }

    @Test
    void process_neverTriggeredBefore_isTreatedAsDue() {
        ConnectorInstanceData instance = schedulerInstance("0 0 0 1 1 *");
        when(connectorInstanceRepository.listByTenantId(TENANT)).thenReturn(List.of(instance));
        when(scheduleStateRepository.findLastTriggeredAt(instance.id())).thenReturn(Optional.empty());

        job.processScheduler(NOW);

        verify(connectorTriggerRuntime).onIncomingEvent(instance, Map.of());
        verify(scheduleStateRepository).claimTrigger(eq(instance.id()), any(), eq(NOW));
    }

    @Test
    void process_twoInstancesOneDueOneNot_onlyDueOneTriggers() {
        ConnectorInstanceData due = schedulerInstance("0 * * * * *");
        ConnectorInstanceData notDue = schedulerInstance("0 0 0 1 1 *");
        when(connectorInstanceRepository.listByTenantId(TENANT)).thenReturn(List.of(due, notDue));
        when(scheduleStateRepository.findLastTriggeredAt(any())).thenReturn(Optional.empty());
        when(scheduleStateRepository.findLastTriggeredAt(notDue.id()))
                .thenReturn(Optional.of(Instant.parse("2026-09-01T11:59:00Z")));

        job.processScheduler(NOW);

        verify(connectorTriggerRuntime).onIncomingEvent(due, Map.of());
        verify(connectorTriggerRuntime, never()).onIncomingEvent(notDue, Map.of());
    }

    @Test
    void process_recoversStaleProcessingBeforePollNotApplicable_scheduledMethodDelegatesToProcess() {
        // process(Instant) is the unit under test above; @Scheduled poll() only supplies Instant.now(),
        // exercised here just to prove it delegates without throwing.
        when(connectorInstanceRepository.listByTenantId(TENANT)).thenReturn(List.of());

        job.pollScheduler();

        verify(connectorInstanceRepository).listByTenantId(TENANT);
    }

    private static ConnectorInstanceData schedulerInstance(String cronExpression) {
        return new ConnectorInstanceData(
                UUID.randomUUID(),
                TENANT,
                "Scheduler smoke",
                "scheduler",
                true,
                Map.of(
                        "cronExpression", cronExpression,
                        "processKey", "smokeProcess",
                        "dossierTypeCode", "CLAIM"));
    }

    // ---- TODO §79 (D5) : le créneau est pris avant le déclenchement ---------------------------------------------------

    @Test
    void process_slotClaimedByAnotherExecutor_doesNotTrigger() {
        ConnectorInstanceData instance = schedulerInstance("0 * * * * *");
        when(connectorInstanceRepository.listByTenantId(TENANT)).thenReturn(List.of(instance));
        when(scheduleStateRepository.findLastTriggeredAt(instance.id()))
                .thenReturn(Optional.of(Instant.parse("2026-09-01T11:59:00Z")));
        when(scheduleStateRepository.claimTrigger(any(), any(), any())).thenReturn(false);

        job.processScheduler(NOW);

        verify(connectorTriggerRuntime, never()).onIncomingEvent(any(), any());
        verify(scheduleStateRepository, never()).releaseTrigger(any(), any(), any());
    }

    @Test
    void process_claimsWithTheObservedLastTriggerThenReleasesItWhenTheTriggerFails() {
        ConnectorInstanceData instance = schedulerInstance("0 * * * * *");
        Instant last = Instant.parse("2026-09-01T11:59:00Z");
        when(connectorInstanceRepository.listByTenantId(TENANT)).thenReturn(List.of(instance));
        when(scheduleStateRepository.findLastTriggeredAt(instance.id())).thenReturn(Optional.of(last));
        org.mockito.Mockito.doThrow(new RuntimeException("boom")).when(connectorTriggerRuntime).onIncomingEvent(any(), any());

        job.processScheduler(NOW);

        var order = org.mockito.Mockito.inOrder(scheduleStateRepository, connectorTriggerRuntime);
        order.verify(scheduleStateRepository).claimTrigger(instance.id(), last, NOW);
        order.verify(connectorTriggerRuntime).onIncomingEvent(any(), any());
        order.verify(scheduleStateRepository).releaseTrigger(instance.id(), last, NOW);
    }

    @Test
    void process_claimsWithAMicrosecondInstantSoReleaseCanFindItAgain() {
        // Revue D5 : H2 et PostgreSQL stockent des microsecondes ; un créneau pris à la nanoseconde ne se retrouverait pas par
        // égalité au moment de le rendre (le réessai serait perdu sur H2).
        ConnectorInstanceData instance = schedulerInstance("0 * * * * *");
        when(connectorInstanceRepository.listByTenantId(TENANT)).thenReturn(List.of(instance));
        when(scheduleStateRepository.findLastTriggeredAt(instance.id()))
                .thenReturn(Optional.of(Instant.parse("2026-09-01T11:59:00Z")));

        job.processScheduler(Instant.parse("2026-09-01T12:00:30.123456789Z"));

        verify(scheduleStateRepository).claimTrigger(eq(instance.id()), any(), eq(Instant.parse("2026-09-01T12:00:30.123456Z")));
    }

    @Test
    void process_oneInstanceWithAnInvalidCron_doesNotStopTheOthers() {
        ConnectorInstanceData broken = schedulerInstance("not-a-cron");
        ConnectorInstanceData healthy = schedulerInstance("0 * * * * *");
        when(connectorInstanceRepository.listByTenantId(TENANT)).thenReturn(List.of(broken, healthy));
        when(scheduleStateRepository.findLastTriggeredAt(any()))
                .thenReturn(Optional.of(Instant.parse("2026-09-01T11:59:00Z")));

        job.processScheduler(NOW);

        verify(connectorTriggerRuntime).onIncomingEvent(healthy, Map.of());
    }
}
