package be.myrmacta.domain.promotion.port.out;

import java.util.Map;
import java.util.Set;

/** Groupes autorisés par interface (§169, A3b.1) : réglage d'administration, indépendant des fichiers de l'interface. */
public interface UiAppAccessRepository {

    /** Codes des groupes autorisés ; vide si aucun. */
    Set<String> groups(String tenantId, String appId);

    /** Les groupes autorisés de chaque interface du tenant (celles sans groupe sont absentes). */
    Map<String, Set<String>> all(String tenantId);

    /** Remplace les groupes autorisés de l'interface (ensemble vide : retire tout accès). */
    void replace(String tenantId, String appId, Set<String> groupCodes);
}
