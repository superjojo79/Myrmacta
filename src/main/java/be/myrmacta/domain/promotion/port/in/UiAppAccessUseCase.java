package be.myrmacta.domain.promotion.port.in;

import be.myrmacta.domain.promotion.model.UiAppAccess;
import java.util.List;
import java.util.Set;

/** Administration de l'accès aux interfaces applicatives : quels groupes ouvrent quelle interface (§169, A3b.1). */
public interface UiAppAccessUseCase {

    /** Plafond de groupes autorisés par interface. */
    int MAX_GROUPS = 50;

    /** Les interfaces en place, triées par identifiant, avec leurs groupes autorisés. */
    List<UiAppAccess> list();

    /**
     * Remplace les groupes autorisés de l'interface. Refus : interface absente ({@code UiAppNotFoundException}), plus de
     * {@link #MAX_GROUPS} groupes, code mal formé ou groupe inexistant ({@code IllegalArgumentException}).
     */
    UiAppAccess setGroups(String appId, Set<String> groupCodes);
}
