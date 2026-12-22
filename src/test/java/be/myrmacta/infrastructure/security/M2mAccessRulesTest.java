package be.myrmacta.infrastructure.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.infrastructure.config.M2mSecurityProperties;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;

/** Issue #185 (§176, lot 4) : refus de démarrer et contrôle d'audience hors connexion directe. */
class M2mAccessRulesTest {

    private static final String ISSUER = "https://login.microsoftonline.com/3f1c/v2.0";

    private static M2mSecurityProperties direct(String issuer, String secret, List<String> clients, String audience,
            String value) {
        return new M2mSecurityProperties(issuer, secret, clients, audience, "tid", value);
    }

    private static void refused(M2mSecurityProperties properties, String because) {
        assertThatThrownBy(() -> M2mAccessRules.verify(properties))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(because);
    }

    @Test
    void aCompleteDirectConfigurationStarts() {
        assertThatCode(() -> M2mAccessRules.verify(direct(ISSUER, "", List.of("daemon"), "api", "3f1c")))
                .doesNotThrowAnyException();
    }

    @Test
    void aDirectConfigurationMissingAProtectionDoesNotStart() {
        refused(direct(ISSUER, "", List.of("daemon"), " ", "3f1c"), "APP_SECURITY_M2M_AUDIENCE");
        refused(direct(ISSUER, "", List.of("daemon"), "api", null), "APP_SECURITY_M2M_TENANT_CLAIM_VALUE");
        refused(direct(ISSUER, "", List.of(), "api", "3f1c"), "M2M_TRUSTED_CLIENT_IDS");
        refused(direct("https://login.microsoftonline.com/common/v2.0", "", List.of("daemon"), "api", "3f1c"),
                "OAUTH2_ISSUER_URI");
    }

    /** Un secret partagé ne remplace pas l'émetteur : la connexion directe exige des jetons signés par l'annuaire. */
    @Test
    void aDirectConfigurationOnASharedSecretDoesNotStart() {
        refused(direct("", "a-shared-secret", List.of("daemon"), "api", "3f1c"), "M2M_JWT_SECRET");
    }

    /** Lot 2 : une instance Entra sans appels machine laisse ces réglages vides. */
    @Test
    void machineCallsLeftOffStart() {
        assertThatCode(() -> M2mAccessRules.verify(direct("", "", List.of(), null, null))).doesNotThrowAnyException();
        assertThatCode(() -> M2mAccessRules.verify(new M2mSecurityProperties(null, null, null)))
                .doesNotThrowAnyException();
    }

    @Test
    void theDefaultFormAsksNothingMore() {
        assertThatCode(() -> M2mAccessRules.verify(new M2mSecurityProperties(ISSUER, "", List.of())))
                .doesNotThrowAnyException();
    }

    @Test
    void machineSettingsForgottenOnADirectInstanceDoNotStart() {
        var forgotten = new M2mSecurityProperties(ISSUER, "", List.of("daemon"));

        assertThatThrownBy(() -> M2mAccessRules.verifyAgainstBrowserLogin(forgotten, "tid", ISSUER))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("APP_SECURITY_M2M_TENANT_CLAIM");
    }

    @Test
    void keycloakMachinesAndCompleteDirectSettingsStart() {
        var keycloak = new M2mSecurityProperties(ISSUER, "", List.of("m2m"));

        assertThatCode(() -> {
            M2mAccessRules.verifyAgainstBrowserLogin(keycloak, "tenant_id", ISSUER);
            M2mAccessRules.verifyAgainstBrowserLogin(keycloak, "tid", "https://another.example.org");
            M2mAccessRules.verifyAgainstBrowserLogin(new M2mSecurityProperties("", "", List.of()), "tid", ISSUER);
            M2mAccessRules.verifyAgainstBrowserLogin(direct(ISSUER, "", List.of("d"), "api", "3f1c"), "tid", ISSUER);
        }).doesNotThrowAnyException();
    }

    private static boolean accepted(M2mSecurityProperties properties, Map<String, Object> claims) {
        var jwt = Jwt.withTokenValue("t").header("alg", "RS256").issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(60)).claim("iss", ISSUER);
        claims.forEach(jwt::claim);
        return !M2mAccessRules.validator(properties, ISSUER).validate(jwt.build()).hasErrors();
    }

    @Test
    void withoutAnAudienceAKeycloakTokenIsAcceptedAsBefore() {
        assertThat(accepted(new M2mSecurityProperties(ISSUER, "", List.of("m2m")), Map.of("sub", "x"))).isTrue();
    }

    @Test
    void anAudienceSetOnAKeycloakInstanceIsEnforced() {
        var properties = new M2mSecurityProperties(ISSUER, "", List.of("m2m"), "myrmacta", null, null);

        assertThat(accepted(properties, Map.of("aud", List.of("account", "myrmacta")))).isTrue();
        assertThat(accepted(properties, Map.of("aud", List.of("account")))).isFalse();
        assertThat(accepted(properties, Map.of("sub", "x"))).isFalse();
    }
}
