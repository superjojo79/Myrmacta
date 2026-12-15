package be.myrmacta.infrastructure.web.promotion;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;

class UiAppViewersTest {

    private static OAuth2AuthenticationToken oidc(String subject, String... roles) {
        OidcIdToken token = new OidcIdToken("t", Instant.now(), Instant.now().plusSeconds(60), Map.of("sub", subject));
        var authorities = java.util.Arrays.stream(roles).map(r -> new SimpleGrantedAuthority("ROLE_" + r)).toList();
        return new OAuth2AuthenticationToken(new DefaultOidcUser(authorities, token), authorities, "oidc");
    }

    @Test
    void anOidcUserKeepsItsSubjectAndIsAdminOnlyWithTheTenantAdminRole() {
        var member = UiAppViewers.of(oidc("u1", "DOSSIER_MANAGER"));
        assertThat(member.userId()).isEqualTo("u1");
        assertThat(member.admin()).isFalse();
        var admin = UiAppViewers.of(oidc("u2", "DOSSIER_MANAGER", "TENANT_ADMIN"));
        assertThat(admin.userId()).isEqualTo("u2");
        assertThat(admin.admin()).isTrue();
        assertThat(UiAppViewers.of(oidc("u3", "WORKFLOW_ADMIN")).admin()).isFalse();
    }

    @Test
    void withoutAnOidcPrincipalNobodyIsViewing() {
        assertThat(UiAppViewers.of(null).userId()).isNull();
        assertThat(UiAppViewers.of(null).admin()).isFalse();
        var other = new UsernamePasswordAuthenticationToken("svc", "x", List.of(new SimpleGrantedAuthority("ROLE_TENANT_ADMIN")));
        assertThat(UiAppViewers.of(other).userId()).isNull();
        assertThat(UiAppViewers.of(other).admin()).isFalse();
    }
}
