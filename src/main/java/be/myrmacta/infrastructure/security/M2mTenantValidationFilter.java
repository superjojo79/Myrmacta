package be.myrmacta.infrastructure.security;

import be.myrmacta.infrastructure.config.M2mSecurityProperties;
import be.myrmacta.infrastructure.config.TenantProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Chaîne M2M ({@code /api/m2m/**}) : refuse les JWT dont le claim d'appartenance ({@code tenant_id}, ou celui d'une
 * connexion directe, issue #185) ne porte pas la valeur attendue (DD-M2M). Mismatch / absent → 403.
 */
public class M2mTenantValidationFilter extends OncePerRequestFilter {

    private final String claim;
    private final String expected;

    public M2mTenantValidationFilter(TenantProperties tenantProperties, M2mSecurityProperties m2m) {
        this.claim = m2m.tenantClaim();
        this.expected = m2m.tenantClaimValue() != null ? m2m.tenantClaimValue() : tenantProperties.id();
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof Jwt jwt) {
            String claimedTenantId = jwt.getClaimAsString(claim);
            if (!expected.equals(claimedTenantId)) {
                SecurityAuditLog.tenantMismatch(request, claimedTenantId);
                SecurityContextHolder.clearContext();
                response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                return;
            }
        }
        filterChain.doFilter(request, response);
    }
}
