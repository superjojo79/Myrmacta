package be.myrmacta.infrastructure.web.promotion;

import be.myrmacta.domain.promotion.port.in.UiAppQueryUseCase;
import io.swagger.v3.oas.annotations.Hidden;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.HtmlUtils;

/**
 * Portail applicatif (§169) : {@code /app/<id>} sert la coquille HTML de l'interface {@code <id>} à un utilisateur connecté (chaîne
 * BFF : session OIDC, même origine ; CSP propre aux chemins {@code /app/**}). Toute route sous {@code /app/<id>/} est une route de
 * l'interface (le renderer la résout côté navigateur). Identifiant inconnu ou mal formé : 404 identique, jamais le SPA
 * d'administration. L'identifiant est validé avant d'entrer dans la page.
 */
@Hidden
@RestController
class UiPortalController {

    private static final java.util.regex.Pattern FIELD = java.util.regex.Pattern.compile("\\{\\{(BASE|ROOT|ID)}}");

    private final UiAppQueryUseCase apps;
    private final String shell;
    private final String contextPath;

    UiPortalController(UiAppQueryUseCase apps, Environment environment) {
        this.apps = apps;
        this.contextPath = environment.getProperty("server.servlet.context-path", "").replaceAll("/+$", "");
        try {
            this.shell = new String(new ClassPathResource("app-portal/shell.html").getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** {@code /app} seul n'est l'interface d'aucun identifiant : même 404 que pour un identifiant inconnu. */
    @GetMapping({"/app", "/app/"})
    ResponseEntity<String> noInterface() {
        return notFound();
    }

    private static ResponseEntity<String> notFound() {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).cacheControl(CacheControl.noStore()).build();
    }

    @GetMapping({"/app/{id}", "/app/{id}/", "/app/{id}/{*route}"})
    ResponseEntity<String> shell(@PathVariable("id") String id) {
        if (!apps.exists(id)) {
            return notFound();
        }
        String root = HtmlUtils.htmlEscape(contextPath);
        // une seule passe : une valeur substituée n'est jamais relue comme un nouveau champ
        String html = FIELD.matcher(shell).replaceAll(field -> java.util.regex.Matcher.quoteReplacement(
                switch (field.group(1)) {
                    case "BASE" -> root + "/app/" + id + "/";
                    case "ROOT" -> root;
                    default -> id;
                }));
        return ResponseEntity.ok().contentType(new MediaType("text", "html", StandardCharsets.UTF_8))
                .cacheControl(CacheControl.noStore()).body(html);
    }
}
