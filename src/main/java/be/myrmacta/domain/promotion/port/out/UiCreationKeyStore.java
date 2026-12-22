package be.myrmacta.domain.promotion.port.out;

import java.util.UUID;

/**
 * Clés d'idempotence des créations de dossier faites depuis une interface applicative (§170, A3c.2). Une clé est propre à un tenant,
 * une interface et un utilisateur : on la réserve avant de créer, on y attache le dossier dès qu'il existe, on la rend si rien n'est
 * resté. Les clés expirent après la même durée que celles des démarrages de processus.
 */
public interface UiCreationKeyStore {

    record Key(String tenantId, String appId, String userId, String idempotencyKey) {}

    enum State { RESERVED, IN_PROGRESS, DONE, MISMATCH }

    /** {@code dossierId} n'est renseigné que pour {@link State#DONE}. */
    record Reservation(State state, UUID dossierId) {}

    Reservation reserve(Key key, String dossierTypeCode);

    void bind(Key key, UUID dossierId);

    void release(Key key);
}
