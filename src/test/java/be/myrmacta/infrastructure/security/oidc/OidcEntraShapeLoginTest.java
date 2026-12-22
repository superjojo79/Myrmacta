package be.myrmacta.infrastructure.security.oidc;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

/** Issue #185, critères 2 et 3 : jeton à la forme d'Entra ID ({@code tid}, app roles, pas de {@code tenant_id}). */
@TestPropertySource(properties = {
    "app.security.oidc.tenant-claim=tid",
    "app.security.oidc.tenant-claim-value=3f1c2b9a-1111-2222-3333-444444444444",
    "app.security.oidc.roles-claim=roles",
    "app.security.oidc.roles.tenant-admin=Myrmacta.Admin",
    "app.security.oidc.roles.dossier-viewer=Myrmacta.Viewer,Myrmacta.Reader"
})
class OidcEntraShapeLoginTest extends AbstractOidcLoginTest {

    private static final String DIRECTORY = "3f1c2b9a-1111-2222-3333-444444444444";

    @Test
    void aUserWithAnAppRoleGetsInWithThatRole() throws Exception {
        var login = logIn(Map.of("tid", DIRECTORY, "roles", List.of("Myrmacta.Reader")), Map.of());

        assertThat(login.callback().getResponse().getStatus()).isEqualTo(302);
        assertThat(me(login)).contains("\"roles\":[\"DOSSIER_VIEWER\"]").contains("\"id\":\"pairwise-sub-1\"");
    }

    @Test
    void anotherDirectoryIsRefused() throws Exception {
        assertRefused(logIn(Map.of("tid", "another", "roles", List.of("Myrmacta.Admin")), Map.of()));
    }

    @Test
    void aMissingDirectoryClaimIsRefusedEvenWhenUserInfoHasIt() throws Exception {
        assertRefused(logIn(Map.of("roles", List.of("Myrmacta.Admin")), Map.of("tid", DIRECTORY)));
    }

    @Test
    void noRecognisedRoleIsRefused() throws Exception {
        assertRefused(logIn(Map.of("tid", DIRECTORY, "roles", List.of("TENANT_ADMIN", "Other")), Map.of()));
    }

    @Test
    void rolesFoundOnlyInUserInfoAreRefused() throws Exception {
        assertRefused(logIn(Map.of("tid", DIRECTORY), Map.of("roles", List.of("Myrmacta.Admin"))));
    }

    @Test
    void theKeycloakClaimsNoLongerOpenTheInstance() throws Exception {
        assertRefused(logIn(
                Map.of("tenant_id", "tenant_dev", "realm_access", Map.of("roles", List.of("TENANT_ADMIN"))), Map.of()));
    }
}
