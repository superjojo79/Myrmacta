package be.myrmacta.infrastructure.web.promotion;

import be.myrmacta.domain.promotion.model.UiAppViewer;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;

/** L'utilisateur connecté vu du portail applicatif : sujet OIDC et administrateur du tenant ; sans principal OIDC, personne. */
final class UiAppViewers {

    private UiAppViewers() {}

    static UiAppViewer of(Authentication authentication) {
        if (authentication == null || !(authentication.getPrincipal() instanceof OidcUser user)) {
            return new UiAppViewer(null, false);
        }
        boolean admin = authentication.getAuthorities().stream().anyMatch(a -> "ROLE_TENANT_ADMIN".equals(a.getAuthority()));
        return new UiAppViewer(user.getSubject(), admin);
    }
}
