package be.myrmacta.infrastructure.tenant;

import be.myrmacta.infrastructure.config.OidcAccessProperties;
import be.myrmacta.infrastructure.config.TenantProperties;
import be.myrmacta.infrastructure.security.oidc.OidcRoles;
import java.util.Objects;
import java.util.Optional;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;

/**
 * Règle unique « l'utilisateur peut entrer dans cette instance ». Partagée par {@link TenantResolutionFilter} (chaque
 * requête) et par l'enregistrement dans l'annuaire au retour de connexion (TODO §104, A6), qui s'exécute avant que le filtre
 * ne voie l'utilisateur.
 *
 * <p>Issue #185 (§176) — la claim et sa valeur sont réglables. Dès que la claim n'est plus {@code tenant_id}, elle prouve
 * seulement l'annuaire : au moins un rôle reconnu est exigé en plus. Tout se lit dans l'ID token signé, jamais dans la
 * réponse UserInfo (que {@link OidcUser#getClaims()} mélange au jeton).
 */
public final class TenantMembership {

    /** Motif d'un refus, pour le journal. */
    public enum Refusal {
        TENANT_CLAIM_MISSING,
        TENANT_MISMATCH,
        NO_RECOGNISED_ROLE
    }

    private final String claim;
    private final String expected;
    private final boolean roleRequired;
    private final OidcRoles roles;

    public TenantMembership(TenantProperties tenantProperties) {
        this(tenantProperties, OidcAccessProperties.defaults());
    }

    public TenantMembership(TenantProperties tenantProperties, OidcAccessProperties access) {
        Objects.requireNonNull(tenantProperties, "tenantProperties");
        Objects.requireNonNull(access, "access");
        this.claim = access.tenantClaim();
        this.expected = access.tenantClaimValue() != null ? access.tenantClaimValue() : tenantProperties.id();
        this.roleRequired = !OidcAccessProperties.DEFAULT_TENANT_CLAIM.equals(claim);
        this.roles = new OidcRoles(access);
    }

    public boolean belongs(OidcUser user) {
        return refusal(user).isEmpty();
    }

    public Optional<Refusal> refusal(OidcUser user) {
        String claimed = claimedTenantId(user);
        if (claimed == null) {
            return Optional.of(Refusal.TENANT_CLAIM_MISSING);
        }
        if (!expected.equals(claimed)) {
            return Optional.of(Refusal.TENANT_MISMATCH);
        }
        if (roleRequired && roles.from(user.getIdToken().getClaims()).isEmpty()) {
            return Optional.of(Refusal.NO_RECOGNISED_ROLE);
        }
        return Optional.empty();
    }

    /** Vrai tant que la claim d'appartenance est {@code tenant_id}. */
    public boolean readsDefaultClaim() {
        return !roleRequired;
    }

    /** Valeur de la claim d'appartenance dans l'ID token. */
    public String claimedTenantId(OidcUser user) {
        return user.getIdToken().getClaimAsString(claim);
    }
}
