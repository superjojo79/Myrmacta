package be.myrmacta.domain.signature.usecase;

import static be.myrmacta.domain.signature.SignatureFixtures.NOW;
import static be.myrmacta.domain.signature.SignatureFixtures.TENANT;
import static be.myrmacta.domain.signature.SignatureFixtures.internal;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import be.myrmacta.domain.document.port.out.DocumentStoragePort;
import be.myrmacta.domain.dossier.model.Dossier;
import be.myrmacta.domain.dossier.model.DossierStatus;
import be.myrmacta.domain.dossier.port.out.DossierRepository;
import be.myrmacta.domain.signature.InMemorySignatureRepository;
import be.myrmacta.domain.signature.InMemorySignedUploadRepository;
import be.myrmacta.domain.signature.SignatureAccessResolver;
import be.myrmacta.domain.signature.SignatureFixtures;
import be.myrmacta.domain.signature.SignatureWorkingDocuments;
import be.myrmacta.domain.signature.model.SignatureAnchorReadTimeoutException;
import be.myrmacta.domain.signature.model.SignatureMode;
import be.myrmacta.domain.signature.model.SignatureProgression;
import be.myrmacta.domain.signature.model.SignatureRequest;
import be.myrmacta.domain.signature.model.SignatureStatus;
import be.myrmacta.domain.signature.model.Signer;
import be.myrmacta.domain.signature.port.in.CardSignatureUseCase.CardInput;
import be.myrmacta.domain.signature.port.in.CardSignatureUseCase.Completion;
import be.myrmacta.domain.signature.port.in.SubmitSignedDocumentUseCase;
import be.myrmacta.domain.signature.port.out.SignaturePort;
import be.myrmacta.domain.workflow.portal.port.out.PortalTokenPort;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * TODO §164 (D-EID-ANCHOR-TIMEOUT) — le délai de lecture du repère traverse le cas d'usage tel quel, à la
 * préparation comme à l'assemblage, sans écriture et sans être repris pour une entrée illisible.
 */
class CardSignatureAnchorTimeoutTest {

    private static final byte[] SOURCE = "%PDF-source".getBytes();
    private static final byte[] CERT = {1, 2, 3};

    private final InMemorySignatureRepository repository = new InMemorySignatureRepository();
    private final InMemorySignedUploadRepository uploads = new InMemorySignedUploadRepository(repository);
    private final SignaturePort port = mock(SignaturePort.class);
    private final SubmitSignedDocumentUseCase submit = mock(SubmitSignedDocumentUseCase.class);
    private CardSignatureUseCaseImpl useCase;
    private String sourceDigest;

    @BeforeEach
    void setUp() {
        PortalTokenPort tokenPort = mock(PortalTokenPort.class);
        when(tokenPort.hash(any())).thenAnswer(inv -> "hash:" + inv.getArgument(0));
        DossierRepository dossiers = mock(DossierRepository.class);
        Dossier dossier = mock(Dossier.class);
        when(dossier.status()).thenReturn(DossierStatus.OUVERT);
        when(dossiers.findById(any())).thenReturn(Optional.of(dossier));
        when(port.capabilities()).thenReturn(SignatureFixtures.eidCapabilities());
        DocumentStoragePort storage = mock(DocumentStoragePort.class);
        when(storage.retrieve(TENANT, "source")).thenReturn(SOURCE);
        SignatureRequest request = new SignatureRequest(UUID.randomUUID(), TENANT, UUID.randomUUID(), "proc-1", "signStep",
                UUID.randomUUID(), "source", SignatureWorkingDocuments.digestOf(SOURCE), "eid", "eid:x",
                SignatureMode.PARALLEL, SignatureStatus.PENDING, null, false, "QES", NOW.plusSeconds(86_400), null, 0, NOW,
                null, "test", 0L);
        List<Signer> signers = SignatureProgression.start(SignatureMode.PARALLEL, List.of(
                        new Signer(UUID.randomUUID(), TENANT, request.id(), 0, be.myrmacta.domain.signature.model.SignerKind.EXTERNAL,
                                true, null, "Client", "a@example.org", "hash:tok", be.myrmacta.domain.signature.model.SignerStatus.WAITING,
                                null, 0, null, null, 0L),
                        internal(request.id(), 1, true, "bob")))
                .signers();
        repository.insert(request, signers);
        useCase = new CardSignatureUseCaseImpl(TENANT, new SignatureAccessResolver(repository, tokenPort, dossiers, Clock.fixed(NOW, ZoneOffset.UTC)),
                port, storage, uploads, submit, Clock.fixed(NOW, ZoneOffset.UTC));
        sourceDigest = SignatureWorkingDocuments.digestOf(SOURCE);
    }

    @Test
    void prepareAndCompleteFailWithTheDedicatedTimeoutAndWriteNothing() {
        when(port.prepareCardSignature(any())).thenThrow(new SignatureAnchorReadTimeoutException(new java.io.IOException("budget")));
        when(port.assembleCardSignature(any(), any())).thenThrow(new SignatureAnchorReadTimeoutException(new java.io.IOException("budget")));

        assertThatThrownBy(() -> useCase.prepareByToken("tok", new CardInput(CERT, List.of(new byte[] {4}))))
                .isInstanceOf(SignatureAnchorReadTimeoutException.class)
                .hasMessage("signature anchor read exceeded its time budget")
                .hasCauseInstanceOf(java.io.IOException.class);
        assertThatThrownBy(() -> useCase.completeByToken("tok",
                        new Completion(CERT, List.of(new byte[] {4}), NOW, sourceDigest, new byte[] {9})))
                .isInstanceOf(SignatureAnchorReadTimeoutException.class);
        assertThat(SignatureAnchorReadTimeoutException.CODE).isEqualTo("SIGNATURE_ANCHOR_READ_TIMEOUT");
        assertThat(SignatureAnchorReadTimeoutException.codeOf(
                new SignatureAnchorReadTimeoutException(new java.io.IOException("budget"))))
                .isEqualTo(SignatureAnchorReadTimeoutException.CODE);
        assertThat(SignatureAnchorReadTimeoutException.codeOf(new java.io.IOException("budget"))).isNull();
        assertThat(SignatureAnchorReadTimeoutException.codeOf(null)).isNull();
        assertThat(uploads.uploads).isEmpty();
        verify(submit, never()).submitAssembledByToken(any(), any());
    }
}
