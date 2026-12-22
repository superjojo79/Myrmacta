package be.myrmacta.infrastructure.web.promotion;

import be.myrmacta.domain.promotion.model.UiAppFile;
import be.myrmacta.domain.promotion.model.UiAppViewer;
import org.springframework.security.core.Authentication;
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
        if (relative.isEmpty()) {
            return index(id, authentication);
        }
        String type = contentType(relative);
        java.util.Optional<UiAppFile> file = type == null ? java.util.Optional.empty() : apps.file(id, relative, UiAppViewers.of(authentication));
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

    /**
     * {@code GET /app/<id>/_ui} : les chemins des fichiers servis de l'interface (même liste blanche de types que les fichiers), en JSON
     * {@code {"files":[…]}}, pour que le renderer retrouve ses écrans et ses langues. Même contrôle d'accès, même 404 que les fichiers.
     */
    private ResponseEntity<byte[]> index(String id, Authentication authentication) {
        java.util.Optional<java.util.List<String>> paths = apps.paths(id, UiAppViewers.of(authentication));
        if (paths.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).cacheControl(CacheControl.noStore()).build();
        }
        String json = paths.get().stream().filter(p -> contentType(p) != null)
                .map(p -> "\"" + p.replace("\\", "\\\\").replace("\"", "\\\"") + "\"")
                .collect(java.util.stream.Collectors.joining(",", "{\"files\":[", "]}"));
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).cacheControl(CacheControl.noStore())
                .header("Cross-Origin-Resource-Policy", "same-origin").body(json.getBytes(StandardCharsets.UTF_8));
    }

    @org.springframework.web.bind.annotation.ExceptionHandler(be.myrmacta.domain.promotion.model.UiAppBusyException.class)
    ResponseEntity<Void> busy() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).header("Retry-After", "2").cacheControl(CacheControl.noStore()).build();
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
        if (!apps.exists(id, UiAppViewers.of(authentication))) {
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
