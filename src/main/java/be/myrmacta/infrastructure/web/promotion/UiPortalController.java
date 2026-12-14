package be.myrmacta.infrastructure.web.promotion;

import be.myrmacta.domain.promotion.model.UiAppFile;
import be.myrmacta.domain.promotion.model.UiAppViewer;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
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
import org.springframework.web.context.request.WebRequest;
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

    /**
     * Un fichier de l'interface en place ({@code ui/}) : seuls les types de la liste blanche sont servis, le type vient de l'extension
     * (jamais du contenu) et le chemin doit être exactement celui d'un fichier de l'interface. Un SVG est servi en bac à sable
     * (aucun script, aucune ressource), même ouvert directement.
     */
    @GetMapping("/app/{id}/_ui/{*path}")
    ResponseEntity<byte[]> file(
            @PathVariable("id") String id, @PathVariable("path") String path, WebRequest request, Authentication authentication) {
        String relative = path.startsWith("/") ? path.substring(1) : path;
        String type = contentType(relative);
        java.util.Optional<UiAppFile> file = type == null ? java.util.Optional.empty() : apps.file(id, relative, viewer(authentication));
        if (file.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).cacheControl(CacheControl.noStore()).build();
        }
        String etag = "\"" + file.get().etag() + "\"";
        // mêmes en-têtes sur le 304 que sur le 200 : un navigateur les fusionne dans sa copie (CSP du SVG comprise)
        boolean notModified = request.checkNotModified(etag);
        ResponseEntity.BodyBuilder response = ResponseEntity.status(notModified ? HttpStatus.NOT_MODIFIED : HttpStatus.OK).eTag(etag)
                .cacheControl(CacheControl.noCache().cachePrivate()).header("Cross-Origin-Resource-Policy", "same-origin");
        if (type.startsWith("image/svg")) {
            response.header("Content-Security-Policy", "sandbox; default-src 'none'; style-src 'none'; frame-ancestors 'none'");
        }
        if (notModified) {
            return response.build();
        }
        return response.contentType(MediaType.parseMediaType(type)).body(file.get().text().getBytes(StandardCharsets.UTF_8));
    }

    @org.springframework.web.bind.annotation.ExceptionHandler(be.myrmacta.domain.promotion.model.UiAppBusyException.class)
    ResponseEntity<Void> busy() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).header("Retry-After", "2").cacheControl(CacheControl.noStore()).build();
    }

    /** L'utilisateur connecté (sujet OIDC) et s'il administre le tenant ; sans principal OIDC, personne : tout est refusé. */
    private static UiAppViewer viewer(Authentication authentication) {
        if (authentication == null || !(authentication.getPrincipal() instanceof OidcUser user)) {
            return new UiAppViewer(null, false);
        }
        boolean admin = authentication.getAuthorities().stream().anyMatch(a -> "ROLE_TENANT_ADMIN".equals(a.getAuthority()));
        return new UiAppViewer(user.getSubject(), admin);
    }

    /** Le type d'un fichier servi d'après son extension, ou {@code null} : seul ce que {@code ui/} contient est servi. */
    static String contentType(String path) {
        int dot = path.lastIndexOf('.');
        String extension = dot < 0 ? "" : path.substring(dot + 1).toLowerCase(java.util.Locale.ROOT);
        return switch (extension) {
            case "yaml", "yml" -> "text/yaml;charset=UTF-8";
            case "json" -> "application/json";
            case "svg" -> "image/svg+xml";
            default -> null;
        };
    }

    @GetMapping({"/app/{id}", "/app/{id}/", "/app/{id}/{*route}"})
    ResponseEntity<String> shell(@PathVariable("id") String id, Authentication authentication) {
        if (!apps.exists(id, viewer(authentication))) {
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
