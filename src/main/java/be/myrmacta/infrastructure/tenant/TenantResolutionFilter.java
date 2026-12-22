package be.myrmacta.infrastructure.tenant;

import be.myrmacta.infrastructure.config.OidcAccessProperties;
import be.myrmacta.infrastructure.config.TenantProperties;
import be.myrmacta.infrastructure.security.SecurityAuditLog;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Applique {@link TenantMembership} à chaque requête d'une session OIDC.
 * Refus → invalidation session + 403 (body vide).
 */
@Component
public class TenantResolutionFilter extends OncePerRequestFilter {

    private final TenantMembership tenantMembership;

    @Autowired
    public TenantResolutionFilter(TenantProperties tenantProperties, OidcAccessProperties access) {
        this.tenantMembership = new TenantMembership(tenantProperties, access);
    }

    TenantResolutionFilter(TenantProperties tenantProperties) {
        this(tenantProperties, OidcAccessProperties.defaults());
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof OidcUser user) {
            Optional<TenantMembership.Refusal> refusal = tenantMembership.refusal(user);
            if (refusal.isPresent()) {
                SecurityAuditLog.oidcAccessRefused(request, tenantMembership, user, refusal.get());
                HttpSession session = request.getSession(false);
                if (session != null) {
                    session.invalidate();
                }
                SecurityContextHolder.clearContext();
                response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                return;
            }
        }
        filterChain.doFilter(request, response);
    }
}
