package be.myrmacta.infrastructure.security.oidc;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Issue #185, critère 1 : sans réglage, la forme Keycloak se comporte comme avant. */
class OidcKeycloakShapeLoginTest extends AbstractOidcLoginTest {

    @Test
    void tenantIdAndRealmRolesOpenASession() throws Exception {
        var login = logIn(Map.of("tenant_id", "tenant_dev", "realm_access", Map.of("roles", List.of("WORKFLOW_ADMIN"))),
                Map.of());

        assertThat(login.callback().getResponse().getStatus()).isEqualTo(302);
        assertThat(me(login)).contains("\"roles\":[\"WORKFLOW_ADMIN\"]");
    }

    @Test
    void aUserOfTheTenantWithoutAnyRoleStillGetsIn() throws Exception {
        var login = logIn(Map.of("tenant_id", "tenant_dev"), Map.of());

        assertThat(login.callback().getResponse().getStatus()).isEqualTo(302);
        assertThat(meStatus(login)).isEqualTo(200);
    }

    @Test
    void theTenantClaimIsNeverTakenFromUserInfo() throws Exception {
        assertRefused(logIn(Map.of("realm_access", Map.of("roles", List.of("TENANT_ADMIN"))),
                Map.of("tenant_id", "tenant_dev")));
    }
}
