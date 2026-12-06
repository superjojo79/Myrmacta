package be.myrmacta.domain.signature.usecase;

import static be.myrmacta.domain.signature.SignatureFixtures.NOW;
import static be.myrmacta.domain.signature.SignatureFixtures.external;
import static be.myrmacta.domain.signature.SignatureFixtures.TENANT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import be.myrmacta.domain.signature.InMemorySignatureRepository;
import be.myrmacta.domain.signature.SignatureOutcomeHandler;
import be.myrmacta.domain.signature.model.SignatureMode;
import be.myrmacta.domain.signature.model.SignatureOutcome;
import be.myrmacta.domain.signature.model.SignatureRequest;
import be.myrmacta.domain.signature.model.SignatureStatus;
import be.myrmacta.domain.signature.model.Signer;
import be.myrmacta.domain.signature.model.SignerStatus;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** TODO §72 — annulation (process disparu, attente interrompue) et échéance : motif, signataires, comptage. */
class CancelAndExpireSignatureRequestsUseCaseImplTest {

    private final InMemorySignatureRepository repository = new InMemorySignatureRepository();
    private final SignatureOutcomeHandler handler = mock(SignatureOutcomeHandler.class);
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

    private int sequence;

    private SignatureRequest pending(String process) {
        UUID id = UUID.randomUUID();
        // une seule demande en attente par (process, activité) : chaque demande a sa propre activité
        SignatureRequest request = new SignatureRequest(id, TENANT, UUID.randomUUID(), process, "signStep" + sequence++, UUID.randomUUID(),
                "storage/doc.pdf", "a".repeat(64), "stub", null, SignatureMode.PARALLEL, SignatureStatus.PENDING, null, true, null,
                NOW.plusSeconds(86_400), null, 0, NOW, null, "flowable-delegate", 0L);
        repository.insert(request, List.of(external(request.id(), 1, true, "a@b.be"), external(request.id(), 2, false, "c@d.be")));
        return request;
    }

    @SuppressWarnings("unchecked")
    private static List<Signer> signersOf(ArgumentCaptor<List<Signer>> captor) {
        return captor.getValue();
    }

    @Test
    void cancelsEveryPendingRequestOfAGoneProcessAndCountsTheOnesClosed() {
        SignatureRequest first = pending("proc-gone");
        SignatureRequest second = pending("proc-gone");
        pending("proc-other");
        when(handler.close(any(), any(), any(), anyString())).thenReturn(true, false);
        CancelSignatureRequestsForProcessUseCaseImpl useCase = new CancelSignatureRequestsForProcessUseCaseImpl(repository, handler, clock);

        assertThat(useCase.cancelForProcess("proc-gone")).isEqualTo(1);

        ArgumentCaptor<SignatureRequest> requests = ArgumentCaptor.forClass(SignatureRequest.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Signer>> signers = ArgumentCaptor.forClass(List.class);
        verify(handler, org.mockito.Mockito.times(2))
                .close(requests.capture(), signers.capture(), eq(SignatureOutcome.CANCELLED), eq("PROCESS_GONE"));
        assertThat(requests.getAllValues()).extracting(SignatureRequest::id).containsExactlyInAnyOrder(first.id(), second.id());
        // le process a disparu : la demande est marquée répartie d'emblée
        assertThat(requests.getAllValues()).allSatisfy(r -> assertThat(r.outcomeDispatchedAt()).isEqualTo(NOW));
        assertThat(signers.getAllValues()).allSatisfy(list -> assertThat(list)
                .hasSize(2)
                .allSatisfy(s -> assertThat(s.status()).isEqualTo(SignerStatus.REVOKED)));
    }

    @Test
    void cancelsNothingWhenTheProcessHasNoPendingRequest() {
        CancelSignatureRequestsForProcessUseCaseImpl useCase = new CancelSignatureRequestsForProcessUseCaseImpl(repository, handler, clock);
        assertThat(useCase.cancelForProcess("absent")).isZero();
        verify(handler, never()).close(any(), any(), any(), anyString());
    }

    @Test
    void cancelsAnInterruptedWaitOnlyForAPendingRequest() {
        SignatureRequest request = pending("proc-1");
        when(handler.close(any(), any(), any(), anyString())).thenReturn(true);
        CancelSignatureRequestsForProcessUseCaseImpl useCase = new CancelSignatureRequestsForProcessUseCaseImpl(repository, handler, clock);

        assertThat(useCase.cancelInterruptedWait(request.id())).isTrue();
        ArgumentCaptor<SignatureRequest> requests = ArgumentCaptor.forClass(SignatureRequest.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Signer>> signers = ArgumentCaptor.forClass(List.class);
        verify(handler).close(requests.capture(), signers.capture(), eq(SignatureOutcome.CANCELLED), eq("WAIT_INTERRUPTED"));
        assertThat(requests.getValue().outcomeDispatchedAt()).isEqualTo(NOW);
        assertThat(signersOf(signers)).allSatisfy(s -> assertThat(s.status()).isEqualTo(SignerStatus.REVOKED));

        when(handler.close(any(), any(), any(), anyString())).thenReturn(false);
        assertThat(useCase.cancelInterruptedWait(request.id())).isFalse();
    }

    @Test
    void ignoresAnUnknownOrAlreadyClosedRequestWhenAWaitIsInterrupted() {
        CancelSignatureRequestsForProcessUseCaseImpl useCase = new CancelSignatureRequestsForProcessUseCaseImpl(repository, handler, clock);
        assertThat(useCase.cancelInterruptedWait(UUID.randomUUID())).isFalse();

        SignatureRequest done = pending("proc-2");
        repository.requests.put(done.id(), done.closed(SignatureOutcome.SIGNED, null, NOW));
        assertThat(repository.findById(done.id()).orElseThrow().status()).isNotEqualTo(SignatureStatus.PENDING);
        assertThat(useCase.cancelInterruptedWait(done.id())).isFalse();
        verify(handler, never()).close(any(), any(), any(), anyString());
    }

    @Test
    void expiresDueRequestsWithTheDeadlineReasonAndCountsTheOnesClosed() {
        SignatureRequest late = pending("p1");
        SignatureRequest alsoLate = pending("p2");
        when(handler.close(any(), any(), any(), anyString())).thenReturn(true, false);
        Clock afterDeadline = Clock.fixed(NOW.plus(Duration.ofDays(2)), ZoneOffset.UTC);
        ExpireSignatureRequestsUseCaseImpl useCase = new ExpireSignatureRequestsUseCaseImpl(repository, handler, afterDeadline, 10);

        assertThat(useCase.expireDue()).isEqualTo(1);

        ArgumentCaptor<SignatureRequest> requests = ArgumentCaptor.forClass(SignatureRequest.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Signer>> signers = ArgumentCaptor.forClass(List.class);
        verify(handler, org.mockito.Mockito.times(2))
                .close(requests.capture(), signers.capture(), eq(SignatureOutcome.EXPIRED), eq("DEADLINE"));
        assertThat(requests.getAllValues()).extracting(SignatureRequest::id).containsExactlyInAnyOrder(late.id(), alsoLate.id());
        assertThat(signers.getAllValues()).allSatisfy(list -> assertThat(list)
                .allSatisfy(s -> assertThat(s.status()).isEqualTo(SignerStatus.EXPIRED)));
    }

    @Test
    void expiresNothingBeforeTheDeadlineAndRespectsTheBatchSize() {
        pending("p1");
        pending("p2");
        ExpireSignatureRequestsUseCaseImpl early = new ExpireSignatureRequestsUseCaseImpl(repository, handler, clock, 10);
        assertThat(early.expireDue()).isZero();
        verify(handler, never()).close(any(), any(), any(), anyString());

        when(handler.close(any(), any(), any(), anyString())).thenReturn(true);
        Clock afterDeadline = Clock.fixed(NOW.plus(Duration.ofDays(2)), ZoneOffset.UTC);
        assertThat(new ExpireSignatureRequestsUseCaseImpl(repository, handler, afterDeadline, 1).expireDue()).isEqualTo(1);
    }

    @Test
    void everyRequestClosedForAGoneProcessIsCounted() {
        pending("proc-all");
        pending("proc-all");
        when(handler.close(any(), any(), any(), anyString())).thenReturn(true);

        assertThat(new CancelSignatureRequestsForProcessUseCaseImpl(repository, handler, clock)
                .cancelForProcess("proc-all")).isEqualTo(2);
    }
}
