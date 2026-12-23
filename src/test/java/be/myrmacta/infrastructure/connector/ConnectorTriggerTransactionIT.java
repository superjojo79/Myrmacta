package be.myrmacta.infrastructure.connector;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import be.myrmacta.domain.connector.model.ConnectorInstanceData;
import be.myrmacta.domain.connector.port.out.ConnectorInstanceRepository;
import be.myrmacta.domain.dossier.model.DossierType;
import be.myrmacta.domain.dossier.port.out.DossierTypeRepository;
import be.myrmacta.domain.workflow.port.out.OutboxRepository;
import be.myrmacta.infrastructure.config.TenantProperties;
import be.myrmacta.infrastructure.connector.builtin.FlowableSignalConnector;
import be.myrmacta.support.OidcClientTestConfiguration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.flowable.engine.RuntimeService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.UnexpectedRollbackException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * TODO §16 et §186 (D-TRIGGER-TX) — un déclencheur qui échoue après la création du dossier n'en laisse aucun : ni orphelin sans
 * workflow, ni doublon à la nouvelle tentative. L'application et la base sont réelles ; seule l'écriture dans l'outbox échoue à la
 * demande.
 */
@SpringBootTest(properties = {
    "flowable.async-executor-activate=false",
    "app.connector.scheduler.poll-delay=24h"
})
@AutoConfigureMockMvc
@Import(OidcClientTestConfiguration.class)
class ConnectorTriggerTransactionIT {

    private static final String SIGNAL = "connectorSmokeSignal";
    private static final String SECRET = "trigger-tx-secret-0123456789abcdef";

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private TenantProperties tenant;
    @Autowired private ConnectorInstanceRepository instances;
    @Autowired private DossierTypeRepository dossierTypes;
    @Autowired private ConnectorTriggerJob job;
    @Autowired private FlowableSignalConnector signalConnector;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private RuntimeService runtimeService;
    @MockitoSpyBean private OutboxRepository outbox;

    private final List<UUID> created = new ArrayList<>();
    private String typeCode;
    private String waiting;

    @BeforeEach
    void dossierType() {
        typeCode = "TRGTX" + (System.nanoTime() % 1_000_000);
        dossierTypes.save(new DossierType(UUID.randomUUID(), tenant.id(), typeCode, "Déclencheurs", "wf", true, true, List.of(),
                null, false, 1, "test", "test"));
    }

    @AfterEach
    void removeInstances() {
        created.forEach(id -> instances.softDelete(id, tenant.id()));
    }

    @Test
    void webhookFailingOnTheSecondItemLeavesNoDossierAtAll() {
        ConnectorInstanceData instance = instance("http-rest", Map.of(
                "webhookAuthType", "SHARED_SECRET_TOKEN", "webhookSecret", SECRET,
                "processKey", "p", "dossierTypeCode", typeCode));
        doCallRealMethod().doThrow(new IllegalStateException("outbox down")).when(outbox).savePending(any());

        catchThrowable(() -> mockMvc.perform(
                post("/api/webhooks/{id}", instance.id())
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .header("X-Webhook-Token", SECRET)
                        .contentType("application/json")
                        .content("[{\"n\":1},{\"n\":2}]"))
                .andReturn());

        verify(outbox, times(2)).savePending(any()); // la requête est bien allée jusqu'au second élément
        assertThat(dossiersOf(instance)).isZero();
    }

    @Test
    void scheduledTriggerFailureLeavesNoDossier() {
        ConnectorInstanceData instance = instance("scheduler", Map.of(
                "cronExpression", "0 * * * * *", "processKey", "p", "dossierTypeCode", typeCode));
        doThrow(new IllegalStateException("outbox down")).when(outbox).savePending(any());

        job.processScheduler(Instant.now());

        assertThat(dossiersOf(instance)).isZero();
    }

    @Test
    void signalTriggerCreatesItsDossierAndItsOutboxEvent() {
        ConnectorInstanceData instance = signalInstance();

        emit(instance);

        assertThat(dossiersOf(instance)).isEqualTo(1);
        assertThat(outboxEventsOf(instance)).isEqualTo(1);
    }

    /** La base refuse : le signal est dans la transaction du process émetteur, tout est annulé et rien n'est perdu. */
    @Test
    void signalTriggerDatabaseFailureRollsBackTheEmitterToo() {
        ConnectorInstanceData instance = signalInstance();
        doThrow(new IllegalStateException("outbox down")).when(outbox).savePending(any());

        assertThatThrownBy(() -> emit(instance)).isInstanceOf(UnexpectedRollbackException.class);

        assertThat(dossiersOf(instance)).isZero();
        assertThat(runtimeService.createProcessInstanceQuery().processInstanceId(waiting).count()).isEqualTo(1);
    }

    /** Un déclencheur mal configuré est journalisé sans bloquer le process qui a émis le signal. */
    @Test
    void misconfiguredSignalTriggerDoesNotFailTheEmitter() {
        ConnectorInstanceData instance = instance(FlowableSignalConnector.TYPE, Map.of(
                "signalName", SIGNAL, "processKey", "p", "dossierTypeCode", "NOPE" + typeCode));

        emit(instance);

        assertThat(dossiersOf(instance)).isZero();
        assertThat(runtimeService.createProcessInstanceQuery().processInstanceId(waiting).count()).isZero();
    }

    @Test
    void signalOfARolledBackTransactionCreatesNothing() {
        ConnectorInstanceData instance = signalInstance();

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            emit(instance);
            status.setRollbackOnly();
        });

        assertThat(dossiersOf(instance)).isZero();
    }

    /** Un process réel attend le signal : sans abonné, le moteur ne publie pas l'événement. */
    private void emit(ConnectorInstanceData instance) {
        waiting = runtimeService.startProcessInstanceByKeyAndTenantId(
                "signalCatchSmoke", "trigger-tx-" + UUID.randomUUID(), Map.of(), tenant.id()).getId();
        signalConnector.execute(instance, Map.of());
    }

    private ConnectorInstanceData signalInstance() {
        return instance(FlowableSignalConnector.TYPE, Map.of(
                "signalName", SIGNAL, "processKey", "p", "dossierTypeCode", typeCode));
    }

    private ConnectorInstanceData instance(String type, Map<String, Object> config) {
        ConnectorInstanceData instance = instances.save(
                new ConnectorInstanceData(UUID.randomUUID(), tenant.id(), "tx " + type, type, true, config));
        created.add(instance.id());
        return instance;
    }

    private int dossiersOf(ConnectorInstanceData instance) {
        return jdbc.queryForObject("select count(*) from dossier where created_by = ?", Integer.class, "trigger:" + instance.id());
    }

    private int outboxEventsOf(ConnectorInstanceData instance) {
        return jdbc.queryForObject("select count(*) from outbox_event where cast(payload as varchar) like ?", Integer.class,
                "%" + instance.id() + "%");
    }
}
