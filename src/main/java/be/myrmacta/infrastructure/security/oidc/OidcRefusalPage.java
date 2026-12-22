package be.myrmacta.infrastructure.security.oidc;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.springframework.http.HttpHeaders;
import org.springframework.web.util.HtmlUtils;

/**
 * Page du 403 au retour de connexion (issue #185) : sans elle, l'utilisateur refusé voit une page blanche. Aucune donnée
 * du jeton, aucun motif (il va au journal de sécurité), aucun script.
 */
final class OidcRefusalPage {

    private final Locale locale;

    OidcRefusalPage(Locale locale) {
        this.locale = locale;
    }

    void write(HttpServletRequest request, HttpServletResponse response) throws IOException {
        boolean english = "en".equals(locale.getLanguage());
        String title = english ? "Access denied" : "Accès refusé";
        String text = english
                ? "You are signed in, but this account is not allowed to use this application. Ask your administrator for access."
                : "Vous êtes connecté, mais ce compte n'est pas autorisé à utiliser cette application. Demandez l'accès à votre administrateur.";
        String hint = english
                ? "To use another account, first sign out of your identity provider, or open a private window."
                : "Pour utiliser un autre compte, déconnectez-vous d'abord de votre fournisseur d'identité, ou ouvrez une fenêtre privée.";
        String retry = english ? "Try again" : "Réessayer";

        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType("text/html");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.getWriter().write("""
                <!doctype html>
                <html lang="%s">
                <head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
                <title>%s</title>
                <style>body{font-family:system-ui,sans-serif;max-width:32rem;margin:15vh auto;padding:0 1rem;line-height:1.5}</style>
                </head>
                <body><main><h1>%s</h1><p>%s</p><p>%s</p><p><a href="%s">%s</a></p></main></body>
                </html>
                """.formatted(english ? "en" : "fr", title, title, text, hint,
                        HtmlUtils.htmlEscape(request.getContextPath() + "/"), retry));
    }
}
