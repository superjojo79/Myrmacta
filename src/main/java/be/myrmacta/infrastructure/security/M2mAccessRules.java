package be.myrmacta.infrastructure.security;

import be.myrmacta.infrastructure.config.M2mSecurityProperties;
import be.myrmacta.infrastructure.config.OidcAccessProperties;
import be.myrmacta.infrastructure.security.oidc.OidcStartupGuard;
import java.util.ArrayList;
import java.util.List;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtValidators;

/**
 * Issue #185 (§176) — ce qu'un jeton machine doit prouver pour être accepté par {@code /api/m2m/**}.
 *
 * <p>Avec la claim {@code tenant_id} (Keycloak), rien ne change : l'audience n'est contrôlée que si elle est réglée. En
 * connexion directe, l'annuaire délivre des jetons à n'importe laquelle de ses applications, pour n'importe laquelle de ses
 * API, et des jetons d'utilisateur à côté des jetons d'application. Le jeton doit donc être destiné à cette API
 * ({@code aud}), être un jeton d'application ({@code idtyp=app}, sans droit délégué) et venir d'un client listé
 * ({@code azp}). L'annuaire ({@link M2mTenantValidationFilter}) et le rôle {@code API_SERVICE} sont contrôlés ensuite.
 */
public final class M2mAccessRules {

    private M2mAccessRules() {}

    /** Refuse de démarrer sur une connexion directe à laquelle manque une protection. Sans appels machine, rien à vérifier. */
    public static void verify(M2mSecurityProperties properties) {
        boolean issuer = notBlank(properties.issuerUri());
        if (!properties.directAccess() || (!issuer && !notBlank(properties.jwtSecret()))) {
            return;
        }
        require(issuer, "OAUTH2_ISSUER_URI is required with a tenant claim other than tenant_id: a shared secret "
                + "(M2M_JWT_SECRET) cannot stand for a directory");
        require(!OidcStartupGuard.acceptsSeveralDirectories(properties.issuerUri()),
                "OAUTH2_ISSUER_URI accepts tokens from any directory (common, organizations or consumers): use the issuer of "
                        + "your own directory, which carries its identifier");
        require(properties.audience() != null, "app.security.m2m.audience (APP_SECURITY_M2M_AUDIENCE) is required: without "
                + "it a token issued for any other API of the directory would be accepted");
        require(properties.tenantClaimValue() != null, "app.security.m2m.tenant-claim-value "
                + "(APP_SECURITY_M2M_TENANT_CLAIM_VALUE) is required when the tenant claim is not tenant_id");
        require(!properties.trustedClientIds().isEmpty(), "app.security.m2m.trusted-client-ids (M2M_TRUSTED_CLIENT_IDS) is "
                + "required with a direct connection: list the client applications allowed to call this instance");
    }

    /** Validation du jeton par le décodeur : un refus répond 401. {@code issuer} nul : décodeur à secret partagé. */
    public static OAuth2TokenValidator<Jwt> validator(M2mSecurityProperties properties, String issuer) {
        List<OAuth2TokenValidator<Jwt>> validators = new ArrayList<>();
        validators.add(issuer == null ? JwtValidators.createDefault() : JwtValidators.createDefaultWithIssuer(issuer));
        if (properties.audience() != null) {
            validators.add(check("audience", jwt -> jwt.getAudience() != null
                    && jwt.getAudience().contains(properties.audience())));
        }
        if (properties.directAccess()) {
            validators.add(check("application token required (idtyp=app)", jwt -> "app".equals(jwt.getClaim("idtyp"))));
            validators.add(check("delegated permissions are not accepted (scp, scope)",
                    jwt -> !jwt.hasClaim("scp") && !jwt.hasClaim("scope")));
            validators.add(check("client application is not trusted (azp)", jwt -> {
                Object client = jwt.getClaim("azp");
                return client instanceof String azp && properties.trustedClientIds().contains(azp);
            }));
        }
        return new DelegatingOAuth2TokenValidator<>(validators);
    }

    /**
     * Configuration à moitié écrite : la connexion des agents est directe, les machines utilisent le même émetteur, mais leur
     * claim d'appartenance n'a pas été réglée. Aucune des protections ci-dessus ne serait posée.
     */
    public static void verifyAgainstBrowserLogin(M2mSecurityProperties properties, String browserTenantClaim,
            String browserIssuer) {
        boolean sameIssuer = notBlank(properties.issuerUri()) && notBlank(browserIssuer)
                && properties.issuerUri().strip().equalsIgnoreCase(browserIssuer.strip());
        require(properties.directAccess() || !sameIssuer
                        || OidcAccessProperties.DEFAULT_TENANT_CLAIM.equals(browserTenantClaim),
                "app.security.m2m.tenant-claim (APP_SECURITY_M2M_TENANT_CLAIM) is required: this instance logs users in "
                        + "directly and machines use the same issuer");
    }

    private static OAuth2TokenValidator<Jwt> check(String reason, java.util.function.Predicate<Jwt> accepted) {
        return jwt -> accepted.test(jwt)
                ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", reason, null));
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalStateException(message);
        }
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }
}
