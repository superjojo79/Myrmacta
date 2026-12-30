package be.myrmacta.domain.parcours.usecase;

import be.myrmacta.domain.dossier.TenantAdminGuard;
import be.myrmacta.domain.dossier.model.AccessContext;
import be.myrmacta.domain.parcours.ParcoursCompiler;
import be.myrmacta.domain.parcours.model.Parcours;
import be.myrmacta.domain.parcours.model.ParcoursConflictException;
import be.myrmacta.domain.parcours.model.ParcoursNotFoundException;
import be.myrmacta.domain.parcours.port.in.ManageParcoursUseCase;
import be.myrmacta.domain.parcours.port.out.ConnectorRequestParser;
import be.myrmacta.domain.parcours.port.out.ParcoursRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** TODO §88 (LC5) — gestion des parcours : rôle de conception, version attendue, définition toujours compilable. */
public final class ManageParcoursUseCaseImpl implements ManageParcoursUseCase {

    private final String tenantId;
    private final Clock clock;
    private final TenantAdminGuard guard;
    private final ParcoursRepository repository;
    private final ConnectorRequestParser requestParser;

    public ManageParcoursUseCaseImpl(String tenantId, Clock clock, TenantAdminGuard guard, ParcoursRepository repository,
            ConnectorRequestParser requestParser) {
        this.tenantId = Objects.requireNonNull(tenantId, "tenantId");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.guard = Objects.requireNonNull(guard, "guard");
        this.repository = Objects.requireNonNull(repository, "repository");
        this.requestParser = Objects.requireNonNull(requestParser, "requestParser");
    }

    @Override
    public List<Parcours> list(AccessContext.User actor) {
        guard.requireTenantOrWorkflowAdminOrApiService(actor);
        return repository.list(tenantId);
    }

    @Override
    public Parcours get(AccessContext.User actor, String key) {
        guard.requireTenantOrWorkflowAdminOrApiService(actor);
        return repository.findByKey(tenantId, key).orElseThrow(() -> new ParcoursNotFoundException(key));
    }

    @Override
    public Parcours save(AccessContext.User actor, SaveCommand command) {
        guard.requireTenantOrWorkflowAdminOrApiService(actor);
        Instant now = clock.instant();
        Optional<Parcours> existing = repository.findByKey(tenantId, command.key());
        Parcours candidate;
        if (existing.isEmpty()) {
            if (command.expectedVersion() != null) {
                throw new ParcoursNotFoundException(command.key());
            }
            candidate = new Parcours(UUID.randomUUID(), tenantId, command.key(), command.label(), command.definition(), 1,
                    actor.userId(), actor.userId(), now, now, null, null);
        } else {
            Parcours current = existing.get();
            if (command.expectedVersion() == null || command.expectedVersion() != current.version()) {
                throw new ParcoursConflictException(command.key());
            }
            candidate = new Parcours(current.id(), tenantId, current.key(), command.label(), command.definition(), current.version() + 1,
                    current.createdBy(), actor.userId(), current.createdAt(), now, current.lastCompiledAt(), current.lastCompiledSha256());
        }
        // Un parcours enregistré a un graphe toujours compilable : on refuse ici un graphe incohérent, avec l'étape
        // fautive nommée. Précision (#315, B2) : la requête d'un connecteur est validée comme expression acceptée,
        // mais le contenu des autres formules n'est évalué qu'à l'exécution — pas un refus à l'enregistrement.
        ParcoursCompiler.compile(candidate.key(), candidate.label(), candidate.definition(), key -> null, requestParser);
        if (!repository.save(candidate, command.expectedVersion())) {
            throw new ParcoursConflictException(command.key());
        }
        return candidate;
    }

    @Override
    public void delete(AccessContext.User actor, String key, Integer expectedVersion) {
        guard.requireTenantOrWorkflowAdminOrApiService(actor);
        if (expectedVersion == null) {
            if (!repository.delete(tenantId, key)) {
                throw new ParcoursNotFoundException(key);
            }
            return;
        }
        if (!repository.deleteIfVersion(tenantId, key, expectedVersion)) {
            // la clé n'existe plus, ou une autre modification est passée entre-temps : on les distingue pour que l'UI le dise
            if (repository.findByKey(tenantId, key).isEmpty()) {
                throw new ParcoursNotFoundException(key);
            }
            throw new ParcoursConflictException(key);
        }
    }
}
