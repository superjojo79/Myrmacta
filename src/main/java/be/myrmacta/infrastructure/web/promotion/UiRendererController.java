package be.myrmacta.infrastructure.web.promotion;

import be.myrmacta.infrastructure.config.UiRendererConfig.UiRendererAssets;
import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.WebRequest;

/**
 * Renderer du portail applicatif : deux fichiers fournis à l'exploitation ({@code app.ui.renderer.dir}), servis tels quels, sous la chaîne
 * BFF (session exigée) et la CSP du portail (script et style de même origine seulement). Aucun renderer configuré : 404.
 */
@Hidden
@RestController
class UiRendererController {

    private final UiRendererAssets assets;

    UiRendererController(UiRendererAssets assets) {
        this.assets = assets;
    }

    @GetMapping("/app-assets/renderer.js")
    ResponseEntity<byte[]> script(WebRequest request) {
        return serve(request, assets.js(), assets.jsEtag(), "text/javascript;charset=UTF-8");
    }

    @GetMapping("/app-assets/renderer.css")
    ResponseEntity<byte[]> style(WebRequest request) {
        return serve(request, assets.css(), assets.cssEtag(), "text/css;charset=UTF-8");
    }

    private ResponseEntity<byte[]> serve(WebRequest request, byte[] body, String etag, String type) {
        if (!assets.available()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).cacheControl(CacheControl.noStore()).build();
        }
        String quoted = "\"" + etag + "\"";
        boolean notModified = request.checkNotModified(quoted);
        ResponseEntity.BodyBuilder response = ResponseEntity.status(notModified ? HttpStatus.NOT_MODIFIED : HttpStatus.OK).eTag(quoted)
                .cacheControl(CacheControl.noCache().cachePrivate()).header("Cross-Origin-Resource-Policy", "same-origin");
        return notModified ? response.build() : response.contentType(MediaType.parseMediaType(type)).body(body);
    }
}
