package be.myrmacta.infrastructure.security.oidc;

import be.myrmacta.infrastructure.config.OidcAccessProperties;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.authority.mapping.GrantedAuthoritiesMapper;
import org.springframework.security.oauth2.core.oidc.user.OidcUserAuthority;
import org.springframework.stereotype.Component;

/**
 * Mappe la claim des rôles de l'ID token vers des autorités {@code ROLE_*} : {@code realm_access.roles} (Keycloak) par
 * défaut, réglable par {@link OidcAccessProperties} (issue #185). Jamais la réponse UserInfo.
 */
@Component
public class RealmAccessAuthoritiesMapper implements GrantedAuthoritiesMapper {

    private final OidcRoles roles;

    @Autowired
    public RealmAccessAuthoritiesMapper(OidcAccessProperties access) {
        this.roles = new OidcRoles(access);
    }

    RealmAccessAuthoritiesMapper() {
        this(OidcAccessProperties.defaults());
    }

    @Override
    public Collection<? extends GrantedAuthority> mapAuthorities(
            Collection<? extends GrantedAuthority> authorities) {
        Set<GrantedAuthority> mapped = new HashSet<>();
        for (GrantedAuthority authority : authorities) {
            if (authority instanceof OidcUserAuthority oidcUserAuthority) {
                roles.from(oidcUserAuthority.getIdToken().getClaims())
                        .forEach(role -> mapped.add(new SimpleGrantedAuthority("ROLE_" + role)));
            } else {
                mapped.add(authority);
            }
        }
        return mapped;
    }
}
