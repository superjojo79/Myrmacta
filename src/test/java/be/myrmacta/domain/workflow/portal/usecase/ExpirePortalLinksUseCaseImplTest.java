package be.myrmacta.domain.workflow.portal.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import be.myrmacta.domain.workflow.portal.PortalParticipantNotifier;
import be.myrmacta.domain.workflow.portal.model.PortalLink;
import be.myrmacta.domain.workflow.portal.model.PortalLinkStatus;
import be.myrmacta.domain.workflow.portal.port.out.PortalLinkRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** TODO §68 D-PORTAL-EXPIRY — passage à EXPIRED, notification une seule fois par lien (compare-and-set). */
class ExpirePortalLinksUseCaseImplTest {

    private static final Instant NOW = Instant.parse("2026-12-04T10:00:00Z");

    private final PortalLinkRepository repository = mock(PortalLinkRepository.class);
    private final PortalParticipantNotifier notifier = mock(PortalParticipantNotifier.class);
    private final ExpirePortalLinksUseCaseImpl useCase =
            new ExpirePortalLinksUseCaseImpl(repository, notifier, Clock.fixed(NOW, ZoneOffset.UTC), 25);

    private static PortalLink active() {
        return new PortalLink(UUID.randomUUID(), "t", UUID.randomUUID(), "task", "proc", "schema", "a@b.be", "hash",
                PortalLinkStatus.ACTIVE, null, 7, NOW.minusSeconds(60), 1, NOW.minusSeconds(86_400), NOW.minusSeconds(86_000),
                null, null, null, "alice", null);
    }

    @Test
    void expiresDueLinksNotifiesAndCountsOnlyTheOnesWeWon() {
        PortalLink won = active();
        PortalLink lost = active();
        when(repository.findActiveExpiringBefore(NOW, 25)).thenReturn(List.of(won, lost));
        when(repository.transition(any(), any())).thenReturn(true, false);

        assertThat(useCase.expireDue()).isEqualTo(1);

        ArgumentCaptor<PortalLink> next = ArgumentCaptor.forClass(PortalLink.class);
        verify(repository).transition(org.mockito.ArgumentMatchers.eq(won), next.capture());
        assertThat(next.getValue().status()).isEqualTo(PortalLinkStatus.EXPIRED);
        verify(notifier).notifyExpired(next.getValue());
        verify(notifier, org.mockito.Mockito.times(1)).notifyExpired(any());
    }

    @Test
    void doesNothingWhenNoLinkIsDue() {
        when(repository.findActiveExpiringBefore(NOW, 25)).thenReturn(List.of());
        assertThat(useCase.expireDue()).isZero();
        verify(notifier, never()).notifyExpired(any());
    }
}
