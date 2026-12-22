package be.myrmacta.infrastructure.security.oidc;

import be.myrmacta.infrastructure.config.OidcAccessProperties;
import java.net.URI;
import java.util.Locale;
import java.util.Set;
import org.springframework.beans.factory.InitializingBean;

/** Issue #185 (§176) — refuse de démarrer sur une configuration qui ouvrirait l'instance ou la fermerait à tout administrateur. */
public final class OidcStartupGuard implements InitializingBean {

    private static final Set<String> SHARED_DIRECTORIES = Set.of("common", "organizations", "consumers");

    private final OidcAccessProperties properties;
    private final String issuerUri;

    public OidcStartupGuard(OidcAccessProperties properties, String issuerUri) {
        this.properties = properties;
        this.issuerUri = issuerUri;
    }

    @Override
    public void afterPropertiesSet() {
        if (acceptsSeveralDirectories(issuerUri)) {
            throw new IllegalStateException("OIDC_ISSUER_URI accepts accounts from any directory (common, organizations or "
                    + "consumers): use the issuer of your own directory, which carries its identifier");
        }
        if (!OidcAccessProperties.DEFAULT_TENANT_CLAIM.equals(properties.tenantClaim())
                && properties.tenantClaimValue() == null) {
            throw new IllegalStateException("app.security.oidc.tenant-claim-value (APP_SECURITY_OIDC_TENANT_CLAIM_VALUE) is "
                    + "required when the tenant claim is not " + OidcAccessProperties.DEFAULT_TENANT_CLAIM);
        }
        if (properties.roles().tenantAdmin().isEmpty()) {
            throw new IllegalStateException("app.security.oidc.roles.tenant-admin (APP_SECURITY_OIDC_ROLES_TENANT_ADMIN) is "
                    + "empty: nobody could administer this instance");
        }
    }

    /** Un segment {@code common} etc. de l'émetteur ; un realm Keycloak ({@code /realms/common}) n'en est pas un. */
    private static boolean acceptsSeveralDirectories(String issuer) {
        if (issuer == null || issuer.isBlank()) {
            return false;
        }
        String path = URI.create(issuer.strip()).getPath();
        String previous = "";
        for (String segment : (path == null ? "" : path).split("/")) {
            if (SHARED_DIRECTORIES.contains(segment.toLowerCase(Locale.ROOT)) && !"realms".equals(previous)) {
                return true;
            }
            previous = segment;
        }
        return false;
    }
}
