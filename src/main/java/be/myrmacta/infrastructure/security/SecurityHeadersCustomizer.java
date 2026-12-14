package be.myrmacta.infrastructure.security;

import be.myrmacta.infrastructure.config.SecurityHeadersProperties;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import org.springframework.core.env.Environment;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.header.writers.ContentSecurityPolicyHeaderWriter;
import org.springframework.security.web.header.writers.DelegatingRequestMatcherHeaderWriter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.NegatedRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.security.web.header.writers.StaticHeadersWriter;
import org.springframework.stereotype.Component;

/**
 * Paquet d'en-têtes A4 (D-MECHANISM = B) : CSP / XFO / nosniff / Referrer-Policy / HSTS.
 * Kill switch {@code enabled=false} : no-op (D-SWITCH-OFF = A) -- refusé au démarrage hors
 * profils {@code local}/{@code test} par {@link SecurityHeadersEnvironmentPostProcessor}.
 * HSTS (A4-HSTS-001) : requête secure <strong>et</strong> pair TCP immédiat de confiance
 * (unwrap des wrappers {@code X-Forwarded-*}), voir {@link TrustedProxyCidrMatcher}.
 */
@Component
public class SecurityHeadersCustomizer {

    /** Chemin de collecte des rapports CSP -- endpoint anonyme, voir {@code CspReportController}. */
    public static final String CSP_REPORT_PATH = "/api/security/csp-reports";

    static final String CSP_REPORT_GROUP = "csp-endpoint";

    public static final String CONTENT_SECURITY_POLICY =
            "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline';"
                    + " img-src 'self' data: blob:; font-src 'self' data:; connect-src 'self';"
                    + " frame-src 'self' blob:; worker-src 'self' blob:;"
                    + " frame-ancestors 'none'; object-src 'none'; base-uri 'self'";

    /** Chemin du portail applicatif (§169) : ses réponses portent {@link #APP_CONTENT_SECURITY_POLICY}. */
    public static final String APP_PORTAL_PATTERN = "/app/**";

    /**
     * CSP du portail applicatif : plus stricte que l'administration (aucun style en ligne : le thème est un fichier servi, jamais
     * un attribut), rien d'autre que l'origine pour scripts, images, polices et appels, aucune soumission de formulaire ailleurs.
     */
    public static final String APP_CONTENT_SECURITY_POLICY =
            "default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self' data:; font-src 'self';"
                    + " connect-src 'self'; form-action 'self'; frame-ancestors 'none'; object-src 'none'; base-uri 'self'";

    static final long HSTS_MAX_AGE_SECONDS = 31_536_000L;
    static final boolean HSTS_INCLUDE_SUBDOMAINS = true;
    static final boolean HSTS_PRELOAD = false;

    private final SecurityHeadersProperties properties;
    private final Environment environment;
    private final TrustedProxyCidrMatcher trustedProxyMatcher;
    private final String reportUri;
    private final String effectiveContentSecurityPolicy;
    private final String effectiveAppContentSecurityPolicy;

    public SecurityHeadersCustomizer(SecurityHeadersProperties properties, Environment environment) {
        this.properties = properties;
        this.environment = environment;
        this.trustedProxyMatcher = new TrustedProxyCidrMatcher(properties.trustedProxyCidrs());
        this.reportUri = environment.getProperty("server.servlet.context-path", "") + CSP_REPORT_PATH;
        this.effectiveContentSecurityPolicy = CONTENT_SECURITY_POLICY
                + "; report-uri " + reportUri
                + "; report-to " + CSP_REPORT_GROUP;
        this.effectiveAppContentSecurityPolicy = APP_CONTENT_SECURITY_POLICY
                + "; report-uri " + reportUri
                + "; report-to " + CSP_REPORT_GROUP;
    }

    public void apply(HttpSecurity http) throws Exception {
        if (!properties.enabled()) {
            return;
        }
        boolean hsts = hstsEnabled();
        http.headers(headers -> {
            // Un seul en-tête CSP par réponse : celui du portail applicatif pour /app/**, celui de l'application ailleurs.
            PathPatternRequestMatcher.Builder paths = PathPatternRequestMatcher.withDefaults();
            RequestMatcher appPortal = new OrRequestMatcher(paths.matcher("/app"), paths.matcher(APP_PORTAL_PATTERN));
            headers.addHeaderWriter(new DelegatingRequestMatcherHeaderWriter(
                    appPortal, new ContentSecurityPolicyHeaderWriter(effectiveAppContentSecurityPolicy)));
            headers.addHeaderWriter(new DelegatingRequestMatcherHeaderWriter(
                    new NegatedRequestMatcher(appPortal), new ContentSecurityPolicyHeaderWriter(effectiveContentSecurityPolicy)));
            headers.frameOptions(frame -> frame.deny());
            headers.contentTypeOptions(Customizer.withDefaults());
            headers.referrerPolicy(referrer -> referrer.policy(ReferrerPolicy.STRICT_ORIGIN_WHEN_CROSS_ORIGIN));
            headers.addHeaderWriter(new StaticHeadersWriter(
                    "Reporting-Endpoints", CSP_REPORT_GROUP + "=\"" + reportUri + "\""));
            if (hsts) {
                headers.httpStrictTransportSecurity(hstsConfig -> hstsConfig
                        .maxAgeInSeconds(HSTS_MAX_AGE_SECONDS)
                        .includeSubDomains(HSTS_INCLUDE_SUBDOMAINS)
                        .preload(HSTS_PRELOAD)
                        .requestMatcher(this::shouldWriteHsts));
            } else {
                headers.httpStrictTransportSecurity(hstsConfig -> hstsConfig.disable());
            }
        });
    }

    /** Valeur effective de la CSP (directives + {@code report-uri}/{@code report-to}). */
    String effectiveContentSecurityPolicy() {
        return effectiveContentSecurityPolicy;
    }

    /** Valeur effective de la CSP du portail applicatif (directives + {@code report-uri}/{@code report-to}). */
    String effectiveAppContentSecurityPolicy() {
        return effectiveAppContentSecurityPolicy;
    }

    boolean hstsEnabled() {
        return !environment.matchesProfiles("local", "test");
    }

    /**
     * HSTS seulement si Spring voit une requête HTTPS (y compris via
     * {@code X-Forwarded-Proto}) <strong>et</strong> que le pair TCP immédiat (avant unwrap
     * {@code ForwardedHeaderFilter}) est dans {@code app.security.headers.trusted-proxy-cidrs}.
     */
    boolean shouldWriteHsts(HttpServletRequest request) {
        return request.isSecure() && isTrustedImmediatePeer(request);
    }

    boolean isTrustedImmediatePeer(HttpServletRequest request) {
        return trustedProxyMatcher.matches(immediateTcpPeer(request));
    }

    /**
     * Adresse du pair TCP : on descend les {@link HttpServletRequestWrapper}
     * pour ignorer {@code X-Forwarded-For} posé par {@code ForwardedHeaderFilter}.
     */
    static String immediateTcpPeer(HttpServletRequest request) {
        HttpServletRequest current = request;
        while (current instanceof HttpServletRequestWrapper wrapper) {
            ServletRequest inner = wrapper.getRequest();
            if (!(inner instanceof HttpServletRequest httpInner)) {
                break;
            }
            current = httpInner;
        }
        return current.getRemoteAddr();
    }
}
