package be.myrmacta.infrastructure.config;

import java.util.List;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Issue #185 (§176) — comment lire dans l'ID token l'appartenance à l'instance et les rôles. Les valeurs par défaut sont la
 * forme Keycloak ({@code tenant_id}, {@code realm_access.roles}) ; un autre fournisseur (Microsoft Entra ID) se règle ici,
 * sans code qui lui soit propre.
 *
 * @param tenantClaim claim qui prouve l'appartenance
 * @param tenantClaimValue valeur attendue ; absente avec la claim par défaut : {@code app.tenant.id}
 * @param rolesClaim claim des rôles : nom exact, sinon chemin séparé par des points
 * @param roles pour chaque rôle humain, les valeurs du jeton qui le donnent
 */
@ConfigurationProperties(prefix = "app.security.oidc")
public record OidcAccessProperties(
        @DefaultValue(OidcAccessProperties.DEFAULT_TENANT_CLAIM) String tenantClaim,
        String tenantClaimValue,
        @DefaultValue(OidcAccessProperties.DEFAULT_ROLES_CLAIM) String rolesClaim,
        @DefaultValue Roles roles) {

    public static final String DEFAULT_TENANT_CLAIM = "tenant_id";
    public static final String DEFAULT_ROLES_CLAIM = "realm_access.roles";

    @ConstructorBinding
    public OidcAccessProperties {
        tenantClaim = textOr(tenantClaim, DEFAULT_TENANT_CLAIM);
        tenantClaimValue = textOr(tenantClaimValue, null);
        rolesClaim = textOr(rolesClaim, DEFAULT_ROLES_CLAIM);
        roles = roles == null ? Roles.defaults() : roles;
    }

    public static OidcAccessProperties defaults() {
        return new OidcAccessProperties(null, null, null, null);
    }

    /**
     * Les quatre rôles humains seulement : le rôle machine {@code API_SERVICE} n'a pas d'entrée, aucune table ne peut le
     * donner à une session de navigateur. Liste absente : le nom du rôle ; liste vide : personne.
     */
    public record Roles(
            List<String> tenantAdmin,
            List<String> workflowAdmin,
            List<String> dossierManager,
            List<String> dossierViewer) {

        public Roles {
            tenantAdmin = values(tenantAdmin, "TENANT_ADMIN");
            workflowAdmin = values(workflowAdmin, "WORKFLOW_ADMIN");
            dossierManager = values(dossierManager, "DOSSIER_MANAGER");
            dossierViewer = values(dossierViewer, "DOSSIER_VIEWER");
        }

        static Roles defaults() {
            return new Roles(null, null, null, null);
        }

        private static List<String> values(List<String> configured, String roleName) {
            if (configured == null) {
                return List.of(roleName);
            }
            return configured.stream()
                    .filter(Objects::nonNull)
                    .map(String::strip)
                    .filter(value -> !value.isEmpty())
                    .toList();
        }
    }

    private static String textOr(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.strip();
    }
}
