package be.myrmacta.infrastructure.security.oidc;

import static org.assertj.core.api.Assertions.assertThat;

import be.myrmacta.infrastructure.config.OidcAccessProperties;
import be.myrmacta.infrastructure.config.OidcAccessProperties.Roles;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Issue #185 — lecture réglable des rôles dans le jeton. */
class OidcRolesTest {

    private static final Roles ENTRA = new Roles(
            List.of("Myrmacta.Admin"), List.of("Myrmacta.Designer"),
            List.of("Myrmacta.Manager", "8b2f4c1e-0000-0000-0000-000000000001"), List.of("Myrmacta.Viewer"));

    private static OidcRoles roles(String claim, Roles table) {
        return new OidcRoles(new OidcAccessProperties("tid", "dir", claim, table));
    }

    @Test
    void defaultsReadRealmAccessRolesByTheirName() {
        var defaults = new OidcRoles(OidcAccessProperties.defaults());

        assertThat(defaults.from(Map.of("realm_access", Map.of("roles", List.of("DOSSIER_VIEWER", "ROLE_TENANT_ADMIN")))))
                .containsExactlyInAnyOrder("DOSSIER_VIEWER", "TENANT_ADMIN");
        assertThat(defaults.from(Map.of("roles", List.of("TENANT_ADMIN")))).isEmpty();
        assertThat(defaults.from(Map.of("realm_access", Map.of("roles", "TENANT_ADMIN")))).isEmpty();
    }

    @Test
    void aSimpleClaimIsMappedThroughTheTable() {
        assertThat(roles("roles", ENTRA).from(Map.of("roles", List.of("Myrmacta.Admin", "8b2f4c1e-0000-0000-0000-000000000001"))))
                .containsExactlyInAnyOrder("TENANT_ADMIN", "DOSSIER_MANAGER");
    }

    @Test
    void aSingleTextIsAcceptedOnAConfiguredClaim() {
        assertThat(roles("role", ENTRA).from(Map.of("role", "Myrmacta.Viewer"))).containsExactly("DOSSIER_VIEWER");
    }

    @Test
    void aClaimNameWithDotsIsFirstReadAsIsThenAsAPath() {
        var table = roles("app.example/roles", ENTRA);
        assertThat(table.from(Map.of("app.example/roles", List.of("Myrmacta.Viewer")))).containsExactly("DOSSIER_VIEWER");

        var nested = roles("a.b.c", ENTRA);
        assertThat(nested.from(Map.of("a", Map.of("b", Map.of("c", List.of("Myrmacta.Viewer"))))))
                .containsExactly("DOSSIER_VIEWER");
        assertThat(nested.from(Map.of("a", "not an object"))).isEmpty();
    }

    @Test
    void unknownValuesNonTextsAndTheDefaultNamesOfAnOverriddenTableAreIgnored() {
        var values = new ArrayList<>();
        values.add(null);
        values.add(" ");
        values.add(42);
        values.add("TENANT_ADMIN");
        values.add("API_SERVICE");

        assertThat(roles("roles", ENTRA).from(Map.of("roles", values))).isEmpty();
    }

    @Test
    void theMachineRoleCannotBeReachedThroughTheTable() {
        var table = new Roles(List.of("API_SERVICE"), List.of(), List.of(), List.of());

        assertThat(roles("roles", table).from(Map.of("roles", List.of("API_SERVICE")))).containsExactly("TENANT_ADMIN");
    }

    @Test
    void atMostOneThousandValuesAreExamined() {
        var values = new ArrayList<String>();
        for (int i = 0; i < 999; i++) {
            values.add("other-" + i);
        }
        values.add("Myrmacta.Viewer");
        assertThat(roles("roles", ENTRA).from(Map.of("roles", values))).containsExactly("DOSSIER_VIEWER");

        values.add(0, "one-more");
        assertThat(roles("roles", ENTRA).from(Map.of("roles", values))).isEmpty();
    }
}
