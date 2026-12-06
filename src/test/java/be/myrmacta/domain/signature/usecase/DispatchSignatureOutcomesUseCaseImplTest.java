package be.myrmacta.domain.signature.usecase;

import static be.myrmacta.domain.signature.SignatureFixtures.NOW;
import static be.myrmacta.domain.signature.SignatureFixtures.request;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import be.myrmacta.domain.connector.model.CallbackAmbiguousCorrelationException;
import be.myrmacta.domain.connector.model.CallbackNoMatchingInstanceException;
import be.myrmacta.domain.signature.InMemorySignatureRepository;
import be.myrmacta.domain.signature.model.SignatureMode;
import be.myrmacta.domain.signature.model.SignatureOutcome;
import be.myrmacta.domain.signature.model.SignatureRequest;
import be.myrmacta.domain.signature.port.out.SignatureMetricsPort;
import be.myrmacta.domain.signature.port.out.SignedArtifactDownload;
import be.myrmacta.domain.workflow.port.out.WorkflowEnginePort;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** S-DISP-1 à 4, S-OUT-3 — répartiteur d'issue avec reprise (TODO §72, D-SIGNATURE-DISPATCH). */
class DispatchSignatureOutcomesUseCaseImplTest {

    private final InMemorySignatureRepository repository = new InMemorySignatureRepository();
    private final WorkflowEnginePort engine = mock(WorkflowEnginePort.class);
    private final SignatureMetricsPort metrics = mock(SignatureMetricsPort.class);
    private final SignedArtifactDownload artifacts = mock(SignedArtifactDownload.class);
    private DispatchSignatureOutcomesUseCaseImpl useCase;
    private int seq;

    @BeforeEach
    void setUp() {
        useCase = new DispatchSignatureOutcomesUseCaseImpl(repository, engine, metrics, artifacts,
                Clock.fixed(NOW, ZoneOffset.UTC), 3, 50);
    }

    private SignatureRequest closed(SignatureOutcome outcome) {
        SignatureRequest r = request(UUID.randomUUID(), SignatureMode.PARALLEL, "proc-" + (++seq));
        repository.insert(r, List.of());
        SignatureRequest terminal = r.closed(outcome, null, NOW);
        repository.updateRequest(terminal);
        return repository.findById(r.id()).orElseThrow();
    }

    @Test
    void resumesTheProcessWithTheOutcomeAndMarksTheRequestDispatchedOnce() {
        SignatureRequest r = closed(SignatureOutcome.SIGNED);

        assertThat(useCase.dispatch(r.id())).isTrue();

        ArgumentCaptor<Map<String, Object>> vars = ArgumentCaptor.forClass(Map.class);
        verify(engine).correlateMessageOnExecution(eq("signatureCompleted"), eq("signatureRequestId"), eq(r.id().toString()),
                vars.capture());
        assertThat(vars.getValue()).containsEntry("signatureOutcome", "SIGNED")
                .containsEntry("signatureRequestId", r.id().toString());
        assertThat(repository.findById(r.id()).orElseThrow().outcomeDispatchedAt()).isEqualTo(NOW);
        // idempotence : un second appel (ou le job) ne reprend pas deux fois
        assertThat(useCase.dispatch(r.id())).isTrue();
        assertThat(useCase.dispatchPending()).isZero();
        verify(engine, times(1)).correlateMessageOnExecution(anyString(), anyString(), any(), any());
    }

    @Test
    void processNotYetSubscribedIsRetriedUntilItSucceeds() {
        // S-DISP-1
        SignatureRequest r = closed(SignatureOutcome.FAILED);
        doThrow(new CallbackNoMatchingInstanceException("signatureCompleted", "signatureRequestId", r.id().toString()))
                .when(engine).correlateMessageOnExecution(anyString(), anyString(), any(), any());

        assertThat(useCase.dispatch(r.id())).isFalse();
        assertThat(repository.findById(r.id()).orElseThrow().dispatchAttempts()).isEqualTo(1);
        assertThat(repository.findById(r.id()).orElseThrow().outcomeDispatchedAt()).isNull();
        verify(metrics).dispatchRetry();

        doNothing().when(engine).correlateMessageOnExecution(anyString(), anyString(), any(), any());
        assertThat(useCase.dispatchPending()).isEqualTo(1);
        assertThat(repository.findById(r.id()).orElseThrow().outcomeDispatchedAt()).isEqualTo(NOW);
    }

    @Test
    void aLateAttemptCountedByAnotherExecutorWhileWeCorrelatedNeverLeavesTheOutcomeUndispatched() {
        // D5 (revue) : la corrélation a réussi (le process a repris) mais, avant que nous enregistrions « distribué », un autre
        // exécutant a reçu « aucune instance » (souscription déjà consommée) et compté une tentative : notre CAS de version
        // échoue. On relit et on réapplique — sinon outcomeDispatchedAt reste nul et une fausse alerte dispatchGaveUp suit.
        SignatureRequest r = closed(SignatureOutcome.FAILED);
        org.mockito.Mockito.doAnswer(inv -> {
                    // L'autre exécutant incrémente les tentatives pendant notre appel (version +1).
                    SignatureRequest current = repository.findById(r.id()).orElseThrow();
                    repository.updateRequest(current.withDispatchAttempts(current.dispatchAttempts() + 1));
                    return null;
                })
                .when(engine).correlateMessageOnExecution(anyString(), anyString(), any(), any());

        assertThat(useCase.dispatch(r.id())).isTrue();

        SignatureRequest after = repository.findById(r.id()).orElseThrow();
        assertThat(after.outcomeDispatchedAt()).isEqualTo(NOW);
    }

    @Test
    void noMatchingInstanceBecauseAnotherExecutorAlreadyDispatchedIsNotCountedAsAFailedAttempt() {
        SignatureRequest r = closed(SignatureOutcome.FAILED);
        org.mockito.Mockito.doAnswer(inv -> {
                    // Pendant l'appel perdant, l'autre exécutant enregistre la distribution.
                    repository.updateRequest(repository.findById(r.id()).orElseThrow().dispatched(NOW));
                    throw new CallbackNoMatchingInstanceException("signatureCompleted", "signatureRequestId", r.id().toString());
                })
                .when(engine).correlateMessageOnExecution(anyString(), anyString(), any(), any());

        assertThat(useCase.dispatchPending()).isZero();

        assertThat(repository.findById(r.id()).orElseThrow().dispatchAttempts()).isZero();
        assertThat(repository.findById(r.id()).orElseThrow().outcomeDispatchedAt()).isEqualTo(NOW);
        verify(metrics, never()).dispatchRetry();
        verify(metrics, never()).dispatchGaveUp();
    }

    @Test
    void givesUpAtTheCeilingWithAnAlertAndStopsPicking() {
        // S-DISP-3
        SignatureRequest r = closed(SignatureOutcome.EXPIRED);
        doThrow(new CallbackNoMatchingInstanceException("m", "k", "v"))
                .when(engine).correlateMessageOnExecution(anyString(), anyString(), any(), any());

        for (int i = 0; i < 6; i++) {
            useCase.dispatchPending();
        }

        assertThat(repository.findById(r.id()).orElseThrow().dispatchAttempts()).isEqualTo(3);
        verify(metrics, times(3)).dispatchRetry();
        verify(metrics, times(1)).dispatchGaveUp();
        verify(engine, times(3)).correlateMessageOnExecution(anyString(), anyString(), any(), any());
        assertThat(repository.findById(r.id())).isPresent();
    }

    @Test
    void ambiguousCorrelationIsNeverResolvedSilently() {
        SignatureRequest r = closed(SignatureOutcome.DECLINED);
        doThrow(new CallbackAmbiguousCorrelationException("m", "k", "v", 2))
                .when(engine).correlateMessageOnExecution(anyString(), anyString(), any(), any());

        assertThat(useCase.dispatch(r.id())).isFalse();
        assertThat(repository.findById(r.id()).orElseThrow().outcomeDispatchedAt()).isNull();
    }

    @Test
    void severalRequestsAreCorrelatedByTheirOwnId() {
        // S-DISP-4 : la corrélation ne mélange pas les issues
        SignatureRequest a = closed(SignatureOutcome.SIGNED);
        SignatureRequest b = closed(SignatureOutcome.DECLINED);

        assertThat(useCase.dispatchPending()).isEqualTo(2);

        verify(engine).correlateMessageOnExecution(eq("signatureCompleted"), eq("signatureRequestId"), eq(a.id().toString()),
                eq(Map.of("signatureOutcome", "SIGNED", "signatureRequestId", a.id().toString())));
        verify(engine).correlateMessageOnExecution(eq("signatureCompleted"), eq("signatureRequestId"), eq(b.id().toString()),
                eq(Map.of("signatureOutcome", "DECLINED", "signatureRequestId", b.id().toString())));
    }

    @Test
    void pendingOrUnknownRequestsAreNotDispatched() {
        SignatureRequest pending = request(UUID.randomUUID(), SignatureMode.PARALLEL, "proc-pending");
        repository.insert(pending, List.of());

        assertThat(useCase.dispatch(pending.id())).isFalse();
        assertThat(useCase.dispatch(UUID.randomUUID())).isFalse();
        verify(engine, never()).correlateMessageOnExecution(anyString(), anyString(), any(), any());
    }

    @Test
    void artifactDownloadFailureRetriesWithoutCorrelating() {
        SignatureRequest r = closed(SignatureOutcome.SIGNED);
        doThrow(new IllegalStateException("provider down")).when(artifacts).ensure(any());

        assertThat(useCase.dispatch(r.id())).isFalse();

        verify(engine, never()).correlateMessageOnExecution(anyString(), anyString(), any(), any());
        assertThat(repository.findById(r.id()).orElseThrow().dispatchAttempts()).isEqualTo(1);
        assertThat(repository.findById(r.id()).orElseThrow().outcomeDispatchedAt()).isNull();
        verify(metrics).dispatchRetry();
    }

    @Test
    void aMissBecauseTheOutcomeWasJustDispatchedDoesNotCountARetry() {
        SignatureRequest signed = closed(SignatureOutcome.FAILED);
        org.mockito.Mockito.doAnswer(inv -> {
                    SignatureRequest current = repository.findById(signed.id()).orElseThrow();
                    repository.requests.put(signed.id(), current.dispatched(NOW));
                    throw new CallbackNoMatchingInstanceException(
                            "signatureCompleted", "signatureRequestId", signed.id().toString());
                })
                .when(engine).correlateMessageOnExecution(anyString(), anyString(), any(), any());

        assertThat(useCase.dispatch(signed.id())).isFalse();

        SignatureRequest after = repository.findById(signed.id()).orElseThrow();
        assertThat(after.outcomeDispatchedAt()).isEqualTo(NOW);
        assertThat(after.dispatchAttempts()).isZero();
        verify(metrics, never()).dispatchRetry();
    }

    @Test
    void recordingTheDispatchGivesUpAfterThreeLostCompareAndSets() {
        LosingUpdates losing = new LosingUpdates();
        SignatureRequest signed = terminal(losing, SignatureOutcome.SIGNED);
        losing.failuresLeft = 3;
        DispatchSignatureOutcomesUseCaseImpl local = dispatcher(losing);

        assertThat(local.dispatch(signed.id())).isFalse();
        assertThat(losing.findById(signed.id()).orElseThrow().outcomeDispatchedAt()).isNull();
        assertThat(losing.failedUpdates).isEqualTo(3);
    }

    @Test
    void aDispatchAlreadyRecordedByTheOtherExecutorStillCountsAsDone() {
        WonByOther won = new WonByOther();
        SignatureRequest signed = terminal(won, SignatureOutcome.DECLINED);
        won.armed = true;

        assertThat(dispatcher(won).dispatch(signed.id())).isTrue();
        assertThat(won.findById(signed.id()).orElseThrow().outcomeDispatchedAt()).isEqualTo(NOW);
    }

    @Test
    void aRequestThatDisappearsWhileBeingRecordedIsNotReportedAsDispatched() {
        Vanishing vanishing = new Vanishing();
        SignatureRequest signed = terminal(vanishing, SignatureOutcome.EXPIRED);
        vanishing.armed = true;

        assertThat(dispatcher(vanishing).dispatch(signed.id())).isFalse();
        assertThat(vanishing.findById(signed.id())).isEmpty();
    }

    private DispatchSignatureOutcomesUseCaseImpl dispatcher(InMemorySignatureRepository repo) {
        return new DispatchSignatureOutcomesUseCaseImpl(repo, engine, metrics, artifacts,
                Clock.fixed(NOW, ZoneOffset.UTC), 3, 50);
    }

    private static SignatureRequest terminal(InMemorySignatureRepository repo, SignatureOutcome outcome) {
        SignatureRequest created = request(UUID.randomUUID(), SignatureMode.PARALLEL, "proc-local");
        repo.insert(created, List.of());
        repo.updateRequest(created.closed(outcome, null, NOW));
        return repo.findById(created.id()).orElseThrow();
    }

    /** Les compare-and-set qui posent « distribué » échouent, sans appliquer l'horodatage. */
    private static final class LosingUpdates extends InMemorySignatureRepository {
        private int failuresLeft;
        private int failedUpdates;

        @Override
        public synchronized boolean updateRequest(SignatureRequest next) {
            if (failuresLeft > 0 && next.outcomeDispatchedAt() != null) {
                failuresLeft--;
                failedUpdates++;
                SignatureRequest current = requests.get(next.id());
                if (current != null) {
                    requests.put(next.id(), current.withVersion(current.version() + 1));
                }
                return false;
            }
            return super.updateRequest(next);
        }
    }

    /** Un autre exécutant gagne le compare-and-set et laisse la demande déjà distribuée. */
    private static final class WonByOther extends InMemorySignatureRepository {
        private boolean armed;

        @Override
        public synchronized boolean updateRequest(SignatureRequest next) {
            if (armed && next.outcomeDispatchedAt() != null) {
                SignatureRequest current = requests.get(next.id());
                requests.put(next.id(), current.dispatched(NOW).withVersion(current.version() + 1));
                return false;
            }
            return super.updateRequest(next);
        }
    }

    /** La demande disparaît entre la corrélation et l'enregistrement. */
    private static final class Vanishing extends InMemorySignatureRepository {
        private boolean armed;

        @Override
        public synchronized boolean updateRequest(SignatureRequest next) {
            if (armed) {
                requests.remove(next.id());
                return false;
            }
            return super.updateRequest(next);
        }
    }
}
