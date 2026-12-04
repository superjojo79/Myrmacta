package be.myrmacta.domain.assistant.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import be.myrmacta.domain.assistant.model.AssistantExceptions.ConversationNotFoundException;
import be.myrmacta.domain.assistant.model.ChatMessage;
import be.myrmacta.domain.assistant.model.Conversation;
import be.myrmacta.domain.assistant.port.in.ManageConversationsUseCase.ConversationView;
import be.myrmacta.domain.assistant.port.out.ConversationRepository;
import be.myrmacta.domain.dossier.TenantAdminGuard;
import be.myrmacta.domain.dossier.model.AccessContext;
import be.myrmacta.domain.dossier.model.AccessDeniedException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** TODO §86 (LC3) — ses conversations seulement, rôle de conception exigé, suppression datée par l'horloge. */
class ManageConversationsUseCaseImplTest {

    private static final Instant NOW = Instant.parse("2026-12-04T10:00:00Z");
    private static final AccessContext.User ADMIN = AccessContext.user("alice", Set.of("WORKFLOW_ADMIN"));
    private static final AccessContext.User NOBODY = AccessContext.user("bob", Set.of("USER"));

    private final ConversationRepository repository = mock(ConversationRepository.class);
    private final ManageConversationsUseCaseImpl useCase =
            new ManageConversationsUseCaseImpl("t1", new TenantAdminGuard(), repository, Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void refusesAnActorWithoutADesignRole() {
        UUID id = UUID.randomUUID();
        assertThatThrownBy(() -> useCase.list(NOBODY)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> useCase.get(NOBODY, id)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> useCase.delete(NOBODY, id)).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(repository);
    }

    @Test
    void listsTheActorsOwnConversationsUpToFifty() {
        Conversation conversation = new Conversation(UUID.randomUUID(), "t1", "alice", "T", NOW, NOW, 0, 0, 0);
        when(repository.listByOwner("t1", "alice", 50)).thenReturn(List.of(conversation));
        assertThat(useCase.list(ADMIN)).containsExactly(conversation);
    }

    @Test
    void getsAConversationWithItsMessagesOrFailsWhenItIsNotTheActors() {
        UUID id = UUID.randomUUID();
        Conversation conversation = new Conversation(id, "t1", "alice", "T", NOW, NOW, 1, 0, 0);
        List<ChatMessage> messages = List.of(mock(ChatMessage.class));
        when(repository.findByIdAndOwner(id, "t1", "alice")).thenReturn(Optional.of(conversation));
        when(repository.messages(id)).thenReturn(messages);
        ConversationView view = useCase.get(ADMIN, id);
        assertThat(view.conversation()).isSameAs(conversation);
        assertThat(view.messages()).isSameAs(messages);

        UUID other = UUID.randomUUID();
        when(repository.findByIdAndOwner(other, "t1", "alice")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> useCase.get(ADMIN, other)).isInstanceOf(ConversationNotFoundException.class);
    }

    @Test
    void deletesTheActorsConversationAtTheClockTimeOrFails() {
        UUID id = UUID.randomUUID();
        when(repository.deleteByIdAndOwner(id, "t1", "alice", NOW)).thenReturn(true);
        useCase.delete(ADMIN, id);

        UUID other = UUID.randomUUID();
        when(repository.deleteByIdAndOwner(other, "t1", "alice", NOW)).thenReturn(false);
        assertThatThrownBy(() -> useCase.delete(ADMIN, other)).isInstanceOf(ConversationNotFoundException.class);
    }

    @Test
    void usesTheSystemClockByDefaultAndRequiresItsCollaborators() {
        UUID id = UUID.randomUUID();
        ManageConversationsUseCaseImpl withDefaultClock = new ManageConversationsUseCaseImpl("t1", new TenantAdminGuard(), repository);
        when(repository.deleteByIdAndOwner(org.mockito.ArgumentMatchers.eq(id), org.mockito.ArgumentMatchers.eq("t1"),
                org.mockito.ArgumentMatchers.eq("alice"), any())).thenReturn(true);
        withDefaultClock.delete(ADMIN, id);

        assertThatThrownBy(() -> new ManageConversationsUseCaseImpl(null, new TenantAdminGuard(), repository, Clock.systemUTC()))
                .hasMessage("tenantId");
        assertThatThrownBy(() -> new ManageConversationsUseCaseImpl("t", null, repository, Clock.systemUTC())).hasMessage("guard");
        assertThatThrownBy(() -> new ManageConversationsUseCaseImpl("t", new TenantAdminGuard(), null, Clock.systemUTC()))
                .hasMessage("repository");
        assertThatThrownBy(() -> new ManageConversationsUseCaseImpl("t", new TenantAdminGuard(), repository, null)).hasMessage("clock");
    }
}
