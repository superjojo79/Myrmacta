package be.myrmacta.infrastructure.security.oidc;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.infrastructure.config.OidcAccessProperties;
import be.myrmacta.infrastructure.config.OidcAccessProperties.Roles;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Issue #185 — une configuration dangereuse empêche le démarrage. */
class OidcStartupGuardTest {

    private static final String ENTRA = "https://login.microsoftonline.com/3f1c2b9a-0000-0000-0000-000000000000/v2.0";

    private static OidcStartupGuard guard(OidcAccessProperties properties, String issuer) {
        return new OidcStartupGuard(properties, issuer);
    }

    @Test
    void theDefaultsAndACompleteDirectConfigurationStart() {
        assertThatCode(() -> guard(OidcAccessProperties.defaults(), "https://kc.example.org/realms/common").afterPropertiesSet())
                .doesNotThrowAnyException();
        assertThatCode(() -> guard(new OidcAccessProperties("tid", "dir", "roles", null), ENTRA).afterPropertiesSet())
                .doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(strings = {"common", "organizations", "consumers", "COMMON"})
    void anIssuerOpenToSeveralDirectoriesIsRefused(String segment) {
        var issuer = "https://login.microsoftonline.com/" + segment + "/v2.0";

        assertThatThrownBy(() -> guard(OidcAccessProperties.defaults(), issuer).afterPropertiesSet())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("OIDC_ISSUER_URI");
    }

    @Test
    void aChangedTenantClaimWithoutAnExpectedValueIsRefused() {
        assertThatThrownBy(() -> guard(new OidcAccessProperties("tid", " ", "roles", null), ENTRA).afterPropertiesSet())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("APP_SECURITY_OIDC_TENANT_CLAIM_VALUE");
    }

    @Test
    void aTableThatLeadsNobodyToTenantAdminIsRefused() {
        var table = new Roles(List.of(" "), null, null, null);

        assertThatThrownBy(() -> guard(new OidcAccessProperties("tid", "dir", "roles", table), ENTRA).afterPropertiesSet())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("APP_SECURITY_OIDC_ROLES_TENANT_ADMIN");
    }
}
