package be.myrmacta.domain.signature.usecase;

import static be.myrmacta.domain.signature.SignatureFixtures.NOW;
import static be.myrmacta.domain.signature.SignatureFixtures.TENANT;
import static be.myrmacta.domain.signature.SignatureFixtures.capabilities;
import static be.myrmacta.domain.signature.SignatureFixtures.internal;
import static be.myrmacta.domain.signature.SignatureFixtures.request;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import be.myrmacta.domain.document.port.out.DocumentStoragePort;
import be.myrmacta.domain.dossier.DossierAccessPolicy;
import be.myrmacta.domain.dossier.DossierTypeRightsFixtures;
import be.myrmacta.domain.dossier.model.AccessContext;
import be.myrmacta.domain.dossier.model.Dossier;
import be.myrmacta.domain.dossier.model.DossierElement;
import be.myrmacta.domain.dossier.model.DossierStatus;
import be.myrmacta.domain.dossier.model.ElementType;
import be.myrmacta.domain.dossier.port.out.DossierElementRepository;
import be.myrmacta.domain.dossier.port.out.DossierRepository;
import be.myrmacta.domain.dossier.port.out.DossierTypeAclRepository;
import be.myrmacta.domain.signature.InMemorySignatureRepository;
import be.myrmacta.domain.signature.SignatureWorkingDocuments;
import be.myrmacta.domain.signature.model.SignatureMode;
import be.myrmacta.domain.signature.model.SignatureRequest;
import be.myrmacta.domain.signature.model.SignatureStatus;
import be.myrmacta.domain.signature.model.Signer;
import be.myrmacta.domain.signature.model.SignerStatus;
import be.myrmacta.domain.signature.port.in.CardSignatureUseCase;
import be.myrmacta.domain.signature.port.in.DecideSignatureUseCase;
import be.myrmacta.domain.signature.port.in.GetSignatureUseCase;
import be.myrmacta.domain.signature.port.in.MySignaturesUseCase;
import be.myrmacta.domain.signature.port.out.SignaturePort;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** « Mes signatures » : lien demandé à l'ouverture, seulement à son tour (TODO §109, D-SIGNATURE-LINK). */
class MySignaturesUseCaseImplTest {

    private final InMemorySignatureRepository repository = new InMemorySignatureRepository();
    private final DossierRepository dossiers = mock(DossierRepository.class);
    private final SignaturePort port = mock(SignaturePort.class);
    private final DecideSignatureUseCase decide = mock(DecideSignatureUseCase.class);
    private final be.myrmacta.domain.signature.port.in.SubmitSignedDocumentUseCase submit =
            mock(be.myrmacta.domain.signature.port.in.SubmitSignedDocumentUseCase.class);
    private final be.myrmacta.domain.signature.port.in.CardSignatureUseCase card =
            mock(be.myrmacta.domain.signature.port.in.CardSignatureUseCase.class);
    private final DossierElementRepository elements = mock(DossierElementRepository.class);
    private final DocumentStoragePort storage = mock(DocumentStoragePort.class);
    private final be.myrmacta.domain.signature.port.out.SignatureAvailabilityPort availability =
            mock(be.myrmacta.domain.signature.port.out.SignatureAvailabilityPort.class);
    private MySignaturesUseCaseImpl useCase;
    private SignatureRequest request;
    private final AccessContext.User bob = AccessContext.user("bob", Set.of("TENANT_ADMIN"));

    @BeforeEach
    void setUp() {
        request = request(UUID.randomUUID(), SignatureMode.SEQUENTIAL).withProviderReference("yousign:1")
                .withSimulation(false, "ELECTRONIC");
        when(dossiers.findById(request.dossierId())).thenReturn(Optional.of(new Dossier(request.dossierId(), TENANT,
                "DOS-1", "SINISTRE", "Dossier", DossierStatus.OUVERT, Map.of(), null, 0L, "test", NOW, null, null,
                null, null, null)));
        useCase = new MySignaturesUseCaseImpl(TENANT, repository, dossiers, new DossierAccessPolicy(DossierTypeRightsFixtures.personalOnly(mock(DossierTypeAclRepository.class))),
                elements, storage, decide,
                port, Clock.fixed(NOW, ZoneOffset.UTC),
                mock(be.myrmacta.domain.signature.port.out.SignedUploadRepository.class),
                submit, card, availability);
        when(port.capabilities()).thenReturn(capabilities(true));
    }

    @Test
    void myTurnReturnsTheProviderLink() {
        repository.insert(request, List.of(internal(request.id(), 0, true, "bob").withStatus(SignerStatus.PENDING)));
        when(port.signingUrl("yousign:1", 0)).thenReturn(Optional.of("https://yousign.app/signatures/abc"));

        List<MySignaturesUseCase.Item> items = useCase.list(bob);

        assertThat(items).hasSize(1);
        assertThat(items.getFirst().myTurn()).isTrue();
        assertThat(items.getFirst().hosted()).isTrue();
        assertThat(items.getFirst().signingUrl()).isNull();
        verify(port, never()).signingUrl(any(), anyInt());
        assertThat(useCase.signingUrl(bob, items.getFirst().signerId())).isEqualTo("https://yousign.app/signatures/abc");
    }

    @Test
    void waitingSignerDoesNotAskForALink() {
        repository.insert(request, List.of(internal(request.id(), 1, true, "bob").withStatus(SignerStatus.WAITING)));

        List<MySignaturesUseCase.Item> items = useCase.list(bob);

        assertThat(items.getFirst().myTurn()).isFalse();
        assertThat(items.getFirst().hosted()).isTrue();
        assertThat(items.getFirst().signingUrl()).isNull();
        verify(port, never()).signingUrl(any(), anyInt());
    }

    @Test
    void listingDoesNotCallTheProviderOncePerRequest() {
        for (int index = 0; index < 3; index++) {
            SignatureRequest pending = request(UUID.randomUUID(), SignatureMode.PARALLEL, "proc-list-" + index)
                    .withProviderReference("yousign:" + index)
                    .withSimulation(false, "ELECTRONIC");
            when(dossiers.findById(pending.dossierId())).thenReturn(Optional.of(new Dossier(pending.dossierId(), TENANT,
                    "DOS-" + index, "SINISTRE", "Dossier", DossierStatus.OUVERT, Map.of(), null, 0L, "test", NOW, null,
                    null, null, null, null)));
            repository.insert(pending, List.of(internal(pending.id(), 0, true, "bob").withStatus(SignerStatus.PENDING)));
        }

        assertThat(useCase.list(bob)).hasSize(3);
        verify(port, never()).signingUrl(any(), anyInt());
    }

    @Test
    void providerFailureLeavesTheLinkEmpty() {
        repository.insert(request, List.of(internal(request.id(), 0, true, "bob").withStatus(SignerStatus.PENDING)));
        when(port.signingUrl(any(), anyInt())).thenThrow(new IllegalStateException("https://evil.example/secret-token"));

        UUID signerId = useCase.list(bob).getFirst().signerId();

        assertThat(useCase.signingUrl(bob, signerId)).isNull();
    }

    @Test
    void signedUploadProviderFlagsItsItemsAndDelegatesTheUploadForTheSignerOnHisTurn() {
        when(port.capabilities()).thenReturn(be.myrmacta.domain.signature.SignatureFixtures.eidCapabilities());
        repository.insert(request, List.of(internal(request.id(), 0, true, "bob").withStatus(SignerStatus.PENDING)));
        when(availability.signedUploadEnabled()).thenReturn(true);
        MySignaturesUseCase.Item item = useCase.list(bob).getFirst();
        assertThat(item.signedUpload()).isTrue();
        when(availability.signedUploadEnabled()).thenReturn(false);
        assertThat(useCase.list(bob).getFirst().signedUpload()).isFalse();
        when(availability.cardBridges()).thenReturn(List.of("web-eid"));
        assertThat(useCase.list(bob).getFirst().cardBridges()).containsExactly("web-eid");
        assertThat(item.hosted()).isFalse();
        var upload = be.myrmacta.domain.signature.port.in.SubmitSignedDocumentUseCase.Upload.of("%PDF-".getBytes());

        useCase.submitSigned(bob, item.signerId(), upload);

        verify(submit).submitInternal("bob", item.signerId(), upload);
    }

    @Test
    void cardSignatureStepsDelegateForTheSignerOnHisTurnAndRefuseOthers() {
        repository.insert(request, List.of(internal(request.id(), 0, true, "bob").withStatus(SignerStatus.PENDING)));
        UUID signerId = repository.findSigners(request.id()).getFirst().id();
        var input = new be.myrmacta.domain.signature.port.in.CardSignatureUseCase.CardInput(new byte[] {1}, List.of());
        var completion = new be.myrmacta.domain.signature.port.in.CardSignatureUseCase.Completion(
                new byte[] {1}, List.of(), NOW, "d", new byte[] {2});

        useCase.prepareCardSignature(bob, signerId, input);
        useCase.completeCardSignature(bob, signerId, completion);

        verify(card).prepareInternal("bob", signerId, input);
        verify(card).completeInternal("bob", signerId, completion);
        AccessContext.User eve = AccessContext.user("eve", Set.of("TENANT_ADMIN"));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> useCase.prepareCardSignature(eve, signerId, input))
                .isInstanceOf(be.myrmacta.domain.workflow.portal.model.PortalAccessDeniedException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> useCase.completeCardSignature(eve, signerId, completion))
                .isInstanceOf(be.myrmacta.domain.workflow.portal.model.PortalAccessDeniedException.class);
    }

    @Test
    void anotherUserOrAWaitingSignerCannotUpload() {
        repository.insert(request, List.of(internal(request.id(), 1, true, "bob").withStatus(SignerStatus.WAITING)));
        UUID signerId = repository.findSigners(request.id()).getFirst().id();
        var upload = be.myrmacta.domain.signature.port.in.SubmitSignedDocumentUseCase.Upload.of("%PDF-".getBytes());

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> useCase.submitSigned(bob, signerId, upload))
                .isInstanceOf(be.myrmacta.domain.workflow.portal.model.PortalAccessDeniedException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> useCase.submitSigned(
                        AccessContext.user("eve", Set.of("TENANT_ADMIN")), signerId, upload))
                .isInstanceOf(be.myrmacta.domain.workflow.portal.model.PortalAccessDeniedException.class);
        verify(submit, never()).submitInternal(any(), any(), any());
    }

    @Test
    void delegationReturnsTheDownstreamResultForTheSignerOnHisTurn() {
        repository.insert(request, List.of(internal(request.id(), 0, true, "bob").withStatus(SignerStatus.PENDING)));
        UUID signerId = repository.findSigners(request.id()).getFirst().id();
        DecideSignatureUseCase.Result decision = new DecideSignatureUseCase.Result(
                request.id(), SignerStatus.SIGNED, SignatureStatus.SIGNED);
        DecideSignatureUseCase.Result uploaded = new DecideSignatureUseCase.Result(
                request.id(), SignerStatus.SIGNED, SignatureStatus.PENDING);
        CardSignatureUseCase.Prepared prepared = new CardSignatureUseCase.Prepared(new byte[] {1}, "SHA-256", NOW, "d");
        DecideSignatureUseCase.Result completed = new DecideSignatureUseCase.Result(
                request.id(), SignerStatus.SIGNED, SignatureStatus.SIGNED);
        var upload = be.myrmacta.domain.signature.port.in.SubmitSignedDocumentUseCase.Upload.of("%PDF-".getBytes());
        var input = new CardSignatureUseCase.CardInput(new byte[] {1}, List.of());
        var completion = new CardSignatureUseCase.Completion(new byte[] {1}, List.of(), NOW, "d", new byte[] {2});
        when(decide.decideInternal("bob", signerId, DecideSignatureUseCase.Choice.SIGN, null)).thenReturn(decision);
        when(submit.submitInternal("bob", signerId, upload)).thenReturn(uploaded);
        when(card.prepareInternal("bob", signerId, input)).thenReturn(prepared);
        when(card.completeInternal("bob", signerId, completion)).thenReturn(completed);

        assertThat(useCase.decide(bob, signerId, DecideSignatureUseCase.Choice.SIGN, null)).isEqualTo(decision);
        assertThat(useCase.submitSigned(bob, signerId, upload)).isEqualTo(uploaded);
        assertThat(useCase.prepareCardSignature(bob, signerId, input)).isEqualTo(prepared);
        assertThat(useCase.completeCardSignature(bob, signerId, completion)).isEqualTo(completed);
    }

    @Test
    void aClosedExpiredOrUnreadableRequestIsAbsentFromTheListAndCannotBeOpened() {
        SignatureRequest closed = copy(request, SignatureStatus.SIGNED, request.deadlineAt(), request.sourceElementId());
        repository.insert(closed, List.of(internal(closed.id(), 0, true, "bob").withStatus(SignerStatus.PENDING)));
        assertThat(useCase.list(bob)).isEmpty();

        SignatureRequest due = copy(request, SignatureStatus.PENDING, NOW, request.sourceElementId());
        repository.requests.clear();
        repository.signers.clear();
        repository.insert(due, List.of(internal(due.id(), 0, true, "bob").withStatus(SignerStatus.PENDING)));
        UUID signerId = repository.findSigners(due.id()).getFirst().id();
        assertThat(useCase.list(bob)).isEmpty();
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> useCase.decide(bob, signerId, DecideSignatureUseCase.Choice.DECLINE, null))
                .isInstanceOf(be.myrmacta.domain.workflow.portal.model.PortalAccessDeniedException.class);
        verify(decide, never()).decideInternal(any(), any(), any(), any());

        SignatureRequest open = copy(due, SignatureStatus.PENDING, NOW.plusSeconds(60), due.sourceElementId());
        repository.requests.put(due.id(), open);
        when(dossiers.findById(open.dossierId())).thenReturn(Optional.of(dossier(open, "other-tenant", DossierStatus.OUVERT)));
        assertThat(useCase.list(bob)).isEmpty();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> useCase.signingUrl(bob, signerId))
                .isInstanceOf(be.myrmacta.domain.workflow.portal.model.PortalAccessDeniedException.class);

        when(dossiers.findById(open.dossierId())).thenReturn(Optional.of(dossier(open, TENANT, DossierStatus.CLOTURE)));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> useCase.signingUrl(bob, signerId))
                .isInstanceOf(be.myrmacta.domain.workflow.portal.model.PortalAccessDeniedException.class);
        verify(port, never()).signingUrl(any(), anyInt());

        when(dossiers.findById(open.dossierId())).thenReturn(Optional.of(dossier(open, TENANT, DossierStatus.OUVERT)));
        assertThat(useCase.list(AccessContext.user("bob", Set.of()))).isEmpty();
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> useCase.signingUrl(AccessContext.user("bob", Set.of()), signerId))
                .isInstanceOf(be.myrmacta.domain.workflow.portal.model.PortalAccessDeniedException.class);
    }

    @Test
    void theDocumentNameComesFromTheSourceElementOfThisDossier() {
        byte[] pdf = "%PDF-contrat".getBytes();
        SignatureRequest pending = copy(request, SignatureStatus.PENDING, request.deadlineAt(),
                request.sourceElementId(), SignatureWorkingDocuments.digestOf(pdf));
        repository.insert(pending, List.of(internal(pending.id(), 0, true, "bob").withStatus(SignerStatus.PENDING)));
        UUID signerId = repository.findSigners(pending.id()).getFirst().id();
        when(storage.retrieve(TENANT, pending.sourceStorageRef())).thenReturn(pdf);
        when(elements.findByIdAndTenantId(pending.sourceElementId(), TENANT)).thenReturn(Optional.of(
                element(pending, "Contrat n°1")));

        assertThat(useCase.list(bob)).singleElement().extracting(MySignaturesUseCase.Item::documentLabel)
                .isEqualTo("Contrat n°1");
        GetSignatureUseCase.DocumentContent content = useCase.document(bob, signerId);
        assertThat(content.content()).isEqualTo(pdf);
        assertThat(content.contentType()).isEqualTo("application/pdf");
        assertThat(content.filename()).isEqualTo("Contrat_n_1.pdf");

        when(elements.findByIdAndTenantId(pending.sourceElementId(), TENANT)).thenReturn(Optional.of(element(pending, "")));
        assertThat(useCase.document(bob, signerId).filename()).isEqualTo("document.pdf");

        when(elements.findByIdAndTenantId(pending.sourceElementId(), TENANT)).thenReturn(Optional.of(
                new DossierElement(pending.sourceElementId(), UUID.randomUUID(), TENANT, ElementType.PRODUCED_DOC,
                        "Autre", pending.sourceStorageRef(), Map.of(), "system", NOW, null)));
        assertThat(useCase.list(bob).getFirst().documentLabel()).isEqualTo("Document");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> useCase.document(bob, signerId))
                .isInstanceOf(be.myrmacta.domain.workflow.portal.model.PortalAccessDeniedException.class)
                .extracting(ex -> ((be.myrmacta.domain.workflow.portal.model.PortalAccessDeniedException) ex).internalReason())
                .asString().contains("source element gone");

        SignatureRequest withoutSource = copy(pending, SignatureStatus.PENDING, pending.deadlineAt(), null);
        repository.requests.put(pending.id(), withoutSource);
        org.mockito.Mockito.clearInvocations(elements);
        assertThat(useCase.list(bob).getFirst().documentLabel()).isEqualTo("Document");
        verify(elements, never()).findByIdAndTenantId(any(), any());
    }

    @Test
    void signingUrlIsNullWhenTheProviderDoesNotHostOrHasNoReference() {
        repository.insert(request, List.of(internal(request.id(), 0, true, "bob").withStatus(SignerStatus.PENDING)));
        UUID signerId = repository.findSigners(request.id()).getFirst().id();
        when(port.capabilities()).thenReturn(capabilities(false));

        assertThat(useCase.signingUrl(bob, signerId)).isNull();
        verify(port, never()).signingUrl(any(), anyInt());

        when(port.capabilities()).thenReturn(capabilities(true));
        repository.requests.put(request.id(), request.withProviderReference(null));
        assertThat(useCase.signingUrl(bob, signerId)).isNull();
        verify(port, never()).signingUrl(any(), anyInt());
    }

    private static SignatureRequest copy(SignatureRequest source, SignatureStatus status, java.time.Instant deadline,
            UUID sourceElementId) {
        return copy(source, status, deadline, sourceElementId, source.sourceDigest());
    }

    private static SignatureRequest copy(SignatureRequest source, SignatureStatus status, java.time.Instant deadline,
            UUID sourceElementId, String digest) {
        return new SignatureRequest(source.id(), source.tenantId(), source.dossierId(), source.processInstanceId(),
                source.activityId(), sourceElementId, source.sourceStorageRef(), digest,
                source.providerCode(), source.providerReference(), source.mode(), status, source.statusReason(),
                source.simulated(), source.assuranceLevel(), deadline, source.outcomeDispatchedAt(),
                source.dispatchAttempts(), source.createdAt(), source.completedAt(), source.createdBy(),
                source.version());
    }

    private static Dossier dossier(SignatureRequest source, String tenant, DossierStatus status) {
        return new Dossier(source.dossierId(), tenant, "DOS-1", "SINISTRE", "Dossier", status, Map.of(), null, 0L,
                "test", NOW, null, null, null, null, null);
    }

    private static DossierElement element(SignatureRequest source, String label) {
        return new DossierElement(source.sourceElementId(), source.dossierId(), TENANT, ElementType.PRODUCED_DOC, label,
                source.sourceStorageRef(), Map.of(), "system", NOW, null);
    }
}
