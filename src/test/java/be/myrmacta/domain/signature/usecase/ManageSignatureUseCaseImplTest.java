package be.myrmacta.domain.signature.usecase;

import be.myrmacta.domain.dossier.DossierTypeRightsFixtures;
import static be.myrmacta.domain.signature.SignatureFixtures.NOW;
import static be.myrmacta.domain.signature.SignatureFixtures.TENANT;
import static be.myrmacta.domain.signature.SignatureFixtures.external;
import static be.myrmacta.domain.signature.SignatureFixtures.internal;
import static be.myrmacta.domain.signature.SignatureFixtures.request;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import be.myrmacta.domain.dossier.DossierAccessPolicy;
import be.myrmacta.domain.dossier.model.AccessContext;
import be.myrmacta.domain.dossier.model.AccessDeniedException;
import be.myrmacta.domain.dossier.model.Dossier;
import be.myrmacta.domain.dossier.model.DossierNotFoundException;
import be.myrmacta.domain.dossier.model.DossierPermission;
import be.myrmacta.domain.dossier.model.DossierStatus;
import be.myrmacta.domain.dossier.model.DossierTypeAclEntry;
import be.myrmacta.domain.dossier.port.out.DossierRepository;
import be.myrmacta.domain.dossier.port.out.DossierTypeAclRepository;
import be.myrmacta.domain.signature.InMemorySignatureRepository;
import be.myrmacta.domain.signature.SignatureOutcomeHandler;
import be.myrmacta.domain.signature.model.SignatureMode;
import be.myrmacta.domain.signature.model.SignatureOutcome;
import be.myrmacta.domain.signature.model.SignatureProgression;
import be.myrmacta.domain.signature.model.SignatureRequest;
import be.myrmacta.domain.signature.model.SignatureStatus;
import be.myrmacta.domain.signature.model.Signer;
import be.myrmacta.domain.signature.model.SignerStatus;
import be.myrmacta.domain.signature.port.in.ManageSignatureUseCase;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Revue adversariale n°13 — lecture, annulation et renvoi d'une demande (TODO §72, US-4). */
class ManageSignatureUseCaseImplTest {

    private final InMemorySignatureRepository repository = spy(new InMemorySignatureRepository());
    private final DossierRepository dossiers = mock(DossierRepository.class);
    private final DossierAccessPolicy policy = mock(DossierAccessPolicy.class);
    private final SignatureOutcomeHandler outcomes = mock(SignatureOutcomeHandler.class);
    private final AccessContext.User actor = new AccessContext.User("manager", Set.of("ROLE_DOSSIER_MANAGER"));
    private final DossierTypeAclRepository acl = mock(DossierTypeAclRepository.class);
    private ManageSignatureUseCaseImpl useCase;
    private Dossier dossier;
    private UUID requestId;
    private UUID signerId;

    @BeforeEach
    void setUp() {
        var seeded = request(UUID.randomUUID(), SignatureMode.PARALLEL);
        dossier = dossier(seeded.dossierId(), TENANT);
        when(dossiers.findById(any())).thenReturn(Optional.of(dossier));
        useCase = useCase(policy, outcomes);
        requestId = seeded.id();
        Signer signer = external(requestId, 0, true, "a@example.org");
        signerId = signer.id();
        repository.insert(seeded, SignatureProgression.start(SignatureMode.PARALLEL, List.of(signer)).signers());
    }

    private ManageSignatureUseCaseImpl useCase(DossierAccessPolicy access, SignatureOutcomeHandler handler) {
        return new ManageSignatureUseCaseImpl(TENANT, repository, dossiers, access, handler,
                Clock.fixed(NOW, ZoneOffset.UTC), Duration.ofMinutes(1));
    }

    private static Dossier dossier(UUID id, String tenant) {
        return new Dossier(id, tenant, "DOS-1", "SINISTRE", "Dossier", DossierStatus.OUVERT, Map.of(), null, 0L,
                "test", NOW, null, null, null, null, null);
    }

    /** Politique réelle : l'admin gère, le lecteur consulte, un tiers est refusé. */
    private ManageSignatureUseCaseImpl enforcing() {
        when(acl.find(TENANT, "SINISTRE", "viewer")).thenReturn(Optional.of(
                new DossierTypeAclEntry(TENANT, "SINISTRE", "viewer", DossierPermission.VIEW)));
        return useCase(new DossierAccessPolicy(DossierTypeRightsFixtures.personalOnly(acl)), outcomes);
    }

    private void invited(java.time.Instant at) {
        Signer signer = repository.findSigners(requestId).getFirst();
        repository.updateSigner(signer.withToken("hash").invited(at));
    }

    private void persistClose() {
        doAnswer(inv -> repository.update(
                ((SignatureRequest) inv.getArgument(0)).closed(inv.getArgument(2), inv.getArgument(3), NOW),
                inv.getArgument(1)))
                .when(outcomes).close(any(), any(), any(), anyString());
    }

    @Test
    void resendRightAfterAnInvitationIsRefused() {
        invited(NOW.minusSeconds(10));

        assertThatThrownBy(() -> useCase.resend(requestId, signerId, actor))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Invitation sent too recently; retry in a moment");
        assertThat(repository.findSigners(requestId).getFirst().tokenHash()).isEqualTo("hash");
    }

    @Test
    void resendAfterTheMinimalIntervalInvalidatesTheOldLink() {
        invited(NOW.minusSeconds(120));

        ManageSignatureUseCase.View view = useCase.resend(requestId, signerId, actor);

        assertThat(view.request().id()).isEqualTo(requestId);
        assertThat(view.canManage()).isTrue();
        assertThat(view.signers().getFirst().tokenHash()).isNull();
        assertThat(repository.findSigners(requestId).getFirst().tokenHash()).isNull();
        assertThat(repository.findSigners(requestId).getFirst().inviteSentAt()).isNull();
    }

    @Test
    void resendExactlyAtTheMinimalIntervalIsAllowed() {
        invited(NOW.minus(Duration.ofMinutes(1)));

        useCase.resend(requestId, signerId, actor);

        assertThat(repository.findSigners(requestId).getFirst().tokenHash()).isNull();
    }

    @Test
    void resendWhileAnInvitationIsAlreadyWaitingToBeSentIsANoOp() {
        // pas encore invité : le job enverra un seul e-mail, quel que soit le nombre de clics
        Signer waiting = repository.findSigners(requestId).getFirst().withInviteAttempts(2);
        repository.updateSigner(waiting);

        ManageSignatureUseCase.View view = useCase.resend(requestId, signerId, actor);
        useCase.resend(requestId, signerId, actor);

        Signer after = repository.findSigners(requestId).getFirst();
        assertThat(after.inviteSentAt()).isNull();
        assertThat(after.tokenHash()).isNull();
        assertThat(after.inviteAttempts()).isEqualTo(2);
        assertThat(view.request().id()).isEqualTo(requestId);
        assertThat(view.signers().getFirst().inviteAttempts()).isEqualTo(2);
    }

    @Test
    void resendOfAnInternalSignerNotifiesWithoutResettingAToken() {
        SignatureRequest pending = request(UUID.randomUUID(), SignatureMode.PARALLEL, "proc-internal");
        Signer bob = internal(pending.id(), 0, true, "bob");
        repository.insert(pending, SignatureProgression.start(SignatureMode.PARALLEL, List.of(bob)).signers());

        ManageSignatureUseCase.View view = useCase.resend(pending.id(), bob.id(), actor);

        verify(outcomes).notifyNewlyPending(pending, List.of(repository.findSignerById(bob.id()).orElseThrow()));
        assertThat(view.signers()).extracting(Signer::userId).containsExactly("bob");
        assertThat(view.signers().getFirst().status()).isEqualTo(SignerStatus.PENDING);
    }

    @Test
    void resendRefusesAClosedRequestADecidedSignerOrASignerOfAnotherRequest() {
        invited(NOW.minusSeconds(120));
        repository.updateRequest(repository.findById(requestId).orElseThrow()
                .closed(SignatureOutcome.SIGNED, null, NOW));
        assertThatThrownBy(() -> useCase.resend(requestId, signerId, actor))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Signature request is not pending: SIGNED");

        repository.requests.put(requestId, request(requestId, SignatureMode.PARALLEL));
        repository.updateSigner(repository.findSigners(requestId).getFirst().withStatus(SignerStatus.SIGNED));
        assertThatThrownBy(() -> useCase.resend(requestId, signerId, actor))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Signer is not awaiting a signature: SIGNED");

        SignatureRequest other = request(UUID.randomUUID(), SignatureMode.PARALLEL, "proc-other");
        Signer stranger = external(other.id(), 0, true, "b@example.org");
        repository.insert(other, SignatureProgression.start(SignatureMode.PARALLEL, List.of(stranger)).signers());
        assertThatThrownBy(() -> useCase.resend(requestId, stranger.id(), actor))
                .isInstanceOf(DossierNotFoundException.class)
                .hasMessage("Signer not found: " + stranger.id());
        assertThatThrownBy(() -> useCase.resend(requestId, UUID.randomUUID(), actor))
                .isInstanceOf(DossierNotFoundException.class);
    }

    @Test
    void resendThatLosesTheCompareAndSetDoesNotPretendTheLinkWasReset() {
        invited(NOW.minusSeconds(120));
        doReturn(false).when(repository).updateSigner(any());

        assertThatThrownBy(() -> useCase.resend(requestId, signerId, actor))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Signer changed concurrently: " + signerId);
        assertThat(repository.findSigners(requestId).getFirst().tokenHash()).isEqualTo("hash");
    }

    @Test
    void listingShowsEveryRequestAndWhetherTheActorMayManageThem() {
        ManageSignatureUseCaseImpl guarded = enforcing();
        AccessContext.User admin = AccessContext.user("admin", Set.of("TENANT_ADMIN"));
        AccessContext.User viewer = AccessContext.user("viewer", Set.of());

        ManageSignatureUseCase.Listing managed = guarded.list(dossier.id(), admin);
        ManageSignatureUseCase.Listing readOnly = guarded.list(dossier.id(), viewer);

        assertThat(managed.canManage()).isTrue();
        assertThat(managed.requests()).singleElement().satisfies(view -> {
            assertThat(view.canManage()).isTrue();
            assertThat(view.request().id()).isEqualTo(requestId);
            assertThat(view.signers()).extracting(Signer::email).containsExactly("a@example.org");
        });
        assertThat(readOnly.canManage()).isFalse();
        assertThat(readOnly.requests()).singleElement().satisfies(view -> assertThat(view.canManage()).isFalse());
        assertThatThrownBy(() -> guarded.list(dossier.id(), AccessContext.user("stranger", Set.of())))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void anUnknownOrForeignDossierOrRequestIsNotFound() {
        ManageSignatureUseCaseImpl guarded = enforcing();
        AccessContext.User admin = AccessContext.user("admin", Set.of("TENANT_ADMIN"));
        when(dossiers.findById(any())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> guarded.list(dossier.id(), admin))
                .isInstanceOf(DossierNotFoundException.class)
                .hasMessage("Dossier not found: " + dossier.id());

        when(dossiers.findById(any())).thenReturn(Optional.of(dossier(dossier.id(), "other-tenant")));
        assertThatThrownBy(() -> guarded.list(dossier.id(), admin))
                .isInstanceOf(DossierNotFoundException.class)
                .hasMessage("Dossier not found: " + dossier.id());

        when(dossiers.findById(any())).thenReturn(Optional.of(dossier));
        SignatureRequest foreign = new SignatureRequest(UUID.randomUUID(), "other-tenant", dossier.id(), "proc-x",
                "signStep", UUID.randomUUID(), "storage/doc.pdf", "a".repeat(64), "stub", null, SignatureMode.PARALLEL,
                SignatureStatus.PENDING, null, true, null, NOW.plusSeconds(86_400), null, 0, NOW, null,
                "flowable-delegate", 0L);
        repository.insert(foreign, List.of());
        assertThatThrownBy(() -> guarded.cancel(foreign.id(), admin, false))
                .isInstanceOf(DossierNotFoundException.class)
                .hasMessage("Signature request not found: " + foreign.id());
        assertThatThrownBy(() -> guarded.cancel(UUID.randomUUID(), admin, false))
                .isInstanceOf(DossierNotFoundException.class);
    }

    @Test
    void dryRunChecksThePendingRequestAndWritesNothing() {
        ManageSignatureUseCaseImpl guarded = enforcing();
        AccessContext.User admin = AccessContext.user("admin", Set.of("TENANT_ADMIN"));

        ManageSignatureUseCase.View view = guarded.cancel(requestId, admin, true);

        assertThat(view.request().status()).isEqualTo(SignatureStatus.PENDING);
        assertThat(view.canManage()).isTrue();
        assertThat(view.signers()).extracting(Signer::status).containsExactly(SignerStatus.PENDING);
        assertThat(repository.findById(requestId).orElseThrow().status()).isEqualTo(SignatureStatus.PENDING);
        verify(outcomes, never()).close(any(), any(), any(), anyString());
    }

    @Test
    void cancelRevokesTheSignersAndClosesTheRequest() {
        persistClose();
        ManageSignatureUseCaseImpl guarded = enforcing();
        AccessContext.User admin = AccessContext.user("admin", Set.of("TENANT_ADMIN"));

        ManageSignatureUseCase.View view = guarded.cancel(requestId, admin, false);

        assertThat(view.request().status()).isEqualTo(SignatureStatus.CANCELLED);
        assertThat(view.request().statusReason()).isEqualTo(ManageSignatureUseCaseImpl.REASON_CANCELLED_BY_USER);
        assertThat(view.signers()).extracting(Signer::status).containsExactly(SignerStatus.REVOKED);
        assertThat(repository.findById(requestId).orElseThrow().status()).isEqualTo(SignatureStatus.CANCELLED);
        verify(outcomes).close(any(), any(), org.mockito.ArgumentMatchers.eq(SignatureOutcome.CANCELLED),
                org.mockito.ArgumentMatchers.eq(ManageSignatureUseCaseImpl.REASON_CANCELLED_BY_USER));
    }

    @Test
    void cancelRefusesARequestThatIsNotPendingOrThatChangedConcurrently() {
        ManageSignatureUseCaseImpl guarded = enforcing();
        AccessContext.User admin = AccessContext.user("admin", Set.of("TENANT_ADMIN"));
        repository.updateRequest(repository.findById(requestId).orElseThrow()
                .closed(SignatureOutcome.SIGNED, null, NOW));

        assertThatThrownBy(() -> guarded.cancel(requestId, admin, false))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Signature request is not pending: SIGNED");
        verify(outcomes, never()).close(any(), any(), any(), anyString());

        repository.requests.put(requestId, request(requestId, SignatureMode.PARALLEL));
        when(outcomes.close(any(), any(), any(), anyString())).thenReturn(false);
        assertThatThrownBy(() -> guarded.cancel(requestId, admin, false))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Signature request changed concurrently: " + requestId);
        assertThat(repository.findById(requestId).orElseThrow().status()).isEqualTo(SignatureStatus.PENDING);
    }

    @Test
    void aViewerMayListButCannotCancelOrResend() {
        ManageSignatureUseCaseImpl guarded = enforcing();
        AccessContext.User viewer = AccessContext.user("viewer", Set.of());
        invited(NOW.minusSeconds(120));

        assertThat(guarded.list(dossier.id(), viewer).canManage()).isFalse();
        assertThatThrownBy(() -> guarded.cancel(requestId, viewer, false)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> guarded.resend(requestId, signerId, viewer)).isInstanceOf(AccessDeniedException.class);
        assertThat(repository.findById(requestId).orElseThrow().status()).isEqualTo(SignatureStatus.PENDING);
        assertThat(repository.findSigners(requestId).getFirst().tokenHash()).isEqualTo("hash");
        verify(outcomes, never()).close(any(), any(), any(), anyString());
        verify(outcomes, never()).notifyNewlyPending(any(), any());
    }
}
