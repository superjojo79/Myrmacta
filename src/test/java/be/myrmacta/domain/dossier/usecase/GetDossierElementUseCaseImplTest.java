package be.myrmacta.domain.dossier.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import be.myrmacta.domain.dossier.DossierAccessPolicy;
import be.myrmacta.domain.dossier.model.AccessContext;
import be.myrmacta.domain.dossier.model.AccessDeniedException;
import be.myrmacta.domain.dossier.model.Dossier;
import be.myrmacta.domain.dossier.model.DossierElement;
import be.myrmacta.domain.dossier.model.DossierElementNotFoundException;
import be.myrmacta.domain.dossier.model.DossierNotFoundException;
import be.myrmacta.domain.dossier.model.ElementType;
import be.myrmacta.domain.dossier.port.out.DossierElementRepository;
import be.myrmacta.domain.dossier.port.out.DossierRepository;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Lecture d'un élément : il doit exister dans ce tenant, son dossier aussi, et l'acteur doit pouvoir voir le dossier. */
class GetDossierElementUseCaseImplTest {

    private final DossierElementRepository elements = mock(DossierElementRepository.class);
    private final DossierRepository dossiers = mock(DossierRepository.class);
    private final DossierAccessPolicy policy = mock(DossierAccessPolicy.class);
    private final GetDossierElementUseCaseImpl useCase = new GetDossierElementUseCaseImpl("t1", elements, dossiers, policy);
    private final AccessContext ctx = AccessContext.user("alice", Set.of("USER"));

    private static DossierElement element(UUID id, UUID dossierId) {
        return new DossierElement(id, dossierId, "t1", ElementType.NOTE, "N", null, Map.of(), "alice", Instant.EPOCH, null);
    }

    @Test
    void returnsTheElementOnceTheDossierIsVisible() {
        UUID id = UUID.randomUUID();
        UUID dossierId = UUID.randomUUID();
        DossierElement element = element(id, dossierId);
        Dossier dossier = mock(Dossier.class);
        when(dossier.tenantId()).thenReturn("t1");
        when(elements.findByIdAndTenantId(id, "t1")).thenReturn(Optional.of(element));
        when(dossiers.findById(dossierId)).thenReturn(Optional.of(dossier));

        assertThat(useCase.get(id, ctx)).isSameAs(element);
        verify(policy).assertCanView(dossier, ctx);
    }

    @Test
    void failsOnAnUnknownElement() {
        UUID id = UUID.randomUUID();
        when(elements.findByIdAndTenantId(id, "t1")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> useCase.get(id, ctx)).isInstanceOf(DossierElementNotFoundException.class).hasMessageContaining(id.toString());
        verify(policy, never()).assertCanView(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void failsWhenTheDossierIsMissingOrBelongsToAnotherTenant() {
        UUID id = UUID.randomUUID();
        UUID dossierId = UUID.randomUUID();
        when(elements.findByIdAndTenantId(id, "t1")).thenReturn(Optional.of(element(id, dossierId)));
        when(dossiers.findById(dossierId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> useCase.get(id, ctx)).isInstanceOf(DossierNotFoundException.class).hasMessageContaining(dossierId.toString());

        Dossier foreign = mock(Dossier.class);
        when(foreign.tenantId()).thenReturn("other");
        when(dossiers.findById(dossierId)).thenReturn(Optional.of(foreign));
        assertThatThrownBy(() -> useCase.get(id, ctx)).isInstanceOf(DossierNotFoundException.class);
        verify(policy, never()).assertCanView(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void propagatesAnAccessRefusal() {
        UUID id = UUID.randomUUID();
        UUID dossierId = UUID.randomUUID();
        Dossier dossier = mock(Dossier.class);
        when(dossier.tenantId()).thenReturn("t1");
        when(elements.findByIdAndTenantId(id, "t1")).thenReturn(Optional.of(element(id, dossierId)));
        when(dossiers.findById(dossierId)).thenReturn(Optional.of(dossier));
        doThrow(new AccessDeniedException("no")).when(policy).assertCanView(dossier, ctx);
        assertThatThrownBy(() -> useCase.get(id, ctx)).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void rejectsNullArgumentsAndCollaborators() {
        assertThatThrownBy(() -> useCase.get(null, ctx)).hasMessage("id");
        assertThatThrownBy(() -> useCase.get(UUID.randomUUID(), null)).hasMessage("ctx");
        assertThatThrownBy(() -> new GetDossierElementUseCaseImpl(null, elements, dossiers, policy)).hasMessage("tenantId");
        assertThatThrownBy(() -> new GetDossierElementUseCaseImpl("t", null, dossiers, policy)).hasMessage("elementRepository");
        assertThatThrownBy(() -> new GetDossierElementUseCaseImpl("t", elements, null, policy)).hasMessage("dossierRepository");
        assertThatThrownBy(() -> new GetDossierElementUseCaseImpl("t", elements, dossiers, null)).hasMessage("accessPolicy");
    }
}
