package be.myrmacta.infrastructure.security.oidc;

import be.myrmacta.infrastructure.config.OidcAccessProperties;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** Rôles humains qu'un jeu de claims donne, selon {@link OidcAccessProperties}. */
public final class OidcRoles {

    /** Au-delà, les valeurs ne sont pas examinées (un annuaire peut émettre des centaines de groupes). */
    private static final int MAX_VALUES = 1_000;

    private final String claim;
    private final Map<String, List<String>> table;

    public OidcRoles(OidcAccessProperties properties) {
        this.claim = properties.rolesClaim();
        var roles = properties.roles();
        this.table = Map.of(
                "TENANT_ADMIN", roles.tenantAdmin(),
                "WORKFLOW_ADMIN", roles.workflowAdmin(),
                "DOSSIER_MANAGER", roles.dossierManager(),
                "DOSSIER_VIEWER", roles.dossierViewer());
    }

    /** Noms de rôles sans préfixe {@code ROLE_}. */
    public Set<String> from(Map<String, Object> claims) {
        Set<String> values = values(lookUp(claims)).stream()
                .limit(MAX_VALUES)
                .filter(String.class::isInstance)
                .map(String.class::cast)
                .collect(Collectors.toSet());
        return table.entrySet().stream()
                .filter(role -> role.getValue().stream()
                        .anyMatch(accepted -> values.contains(accepted) || values.contains("ROLE_" + accepted)))
                .map(Map.Entry::getKey)
                .collect(Collectors.toUnmodifiableSet());
    }

    private Object lookUp(Map<String, Object> claims) {
        if (claims.containsKey(claim)) {
            return claims.get(claim);
        }
        Object current = claims;
        for (String segment : claim.split("\\.")) {
            if (!(current instanceof Map<?, ?> map)) {
                return null;
            }
            current = map.get(segment);
        }
        return current;
    }

    private Collection<?> values(Object found) {
        if (found instanceof Collection<?> collection) {
            return collection;
        }
        // Un texte seul n'est admis que sur une claim réglée : la forme Keycloak a toujours exigé une liste.
        if (found instanceof String single && !OidcAccessProperties.DEFAULT_ROLES_CLAIM.equals(claim)) {
            return List.of(single);
        }
        return List.of();
    }
}
