package be.myrmacta.infrastructure.config;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

/**
 * Configuration de la chaîne Security M2M ({@code /api/m2m/**}, DD-M2M).
 *
 * <ul>
 *   <li>{@code issuer-uri} : émetteur JWT resource-server (production) ; vide en test.</li>
 *   <li>{@code jwt-secret} : secret HMAC HS256 optionnel — décodeur local pour tests/local
 *       sans IdP. Ignoré si {@code issuer-uri} est renseigné.</li>
 *   <li>{@code trusted-client-ids} : allowlist optionnelle des {@code client_id}/{@code sub} JWT
 *       M2M autorisés à recevoir le rôle {@code API_SERVICE} par {@code McpAccessContextFactory}
 *       (revue adversariale A3-M2). Vide (défaut) = comportement historique inchangé, tout JWT
 *       M2M authentifié reçoit {@code API_SERVICE} — le modèle « un seul client M2M de confiance »
 *       assumé par le lot A3. Renseignée, elle referme le risque qu'un futur second client M2M à
 *       portée réduite hérite silencieusement d'un accès admin de facto : seuls les
 *       {@code client_id}/{@code sub} listés ici obtiennent {@code API_SERVICE}, les autres sont
 *       rejetés (403).</li>
 * </ul>
 *
 * <p>Issue #185 (§176) — {@code tenant-claim} autre que {@code tenant_id} : connexion directe (Microsoft Entra ID). Le jeton
 * doit alors être un jeton d'application destiné à {@code audience}, et les clients de confiance se lisent dans {@code azp}
 * (voir {@code M2mAccessRules}).
 *
 * @param audience audience exigée ; facultative avec la claim par défaut, obligatoire en connexion directe
 * @param tenantClaim claim qui prouve l'appartenance
 * @param tenantClaimValue valeur attendue ; absente avec la claim par défaut : {@code app.tenant.id}
 */
@ConfigurationProperties(prefix = "app.security.m2m")
public record M2mSecurityProperties(
        String issuerUri,
        String jwtSecret,
        List<String> trustedClientIds,
        String audience,
        String tenantClaim,
        String tenantClaimValue) {

    @ConstructorBinding
    public M2mSecurityProperties {
        trustedClientIds = trustedClientIds == null ? List.of() : List.copyOf(trustedClientIds);
        audience = textOr(audience, null);
        tenantClaim = textOr(tenantClaim, OidcAccessProperties.DEFAULT_TENANT_CLAIM);
        tenantClaimValue = textOr(tenantClaimValue, null);
    }

    public M2mSecurityProperties(String issuerUri, String jwtSecret, List<String> trustedClientIds) {
        this(issuerUri, jwtSecret, trustedClientIds, null, null, null);
    }

    /** Connexion directe : la claim d'appartenance n'est plus celle que les realms provisionnés écrivent. */
    public boolean directAccess() {
        return !OidcAccessProperties.DEFAULT_TENANT_CLAIM.equals(tenantClaim);
    }

    private static String textOr(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.strip();
    }
}
