package be.myrmacta.infrastructure.web.overlay;

import be.myrmacta.domain.overlay.model.OverlayLimits;
import be.myrmacta.domain.overlay.model.OverlayManifest;
import be.myrmacta.domain.overlay.model.OverlayRescan;
import be.myrmacta.domain.overlay.port.in.ManageOverlaysUseCase;
import be.myrmacta.infrastructure.security.SecurityAuditLog;
import be.myrmacta.infrastructure.web.dossier.AccessContextFactory;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * TODO §163 (D-OVERLAY-ADMIN) — administration des overlays signés : réservée à l'administrateur du tenant (BFF, CSRF). Aucune
 * route ne reçoit de paquet : on relit le répertoire de l'opérateur, on retire, on révoque. Les messages d'erreur sont fixes et
 * ne recopient jamais la valeur saisie.
 */
@RestController
@PreAuthorize("hasRole('TENANT_ADMIN')")
class OverlayAdminController {

    private final ManageOverlaysUseCase useCase;
    private final AccessContextFactory accessContextFactory;

    OverlayAdminController(ManageOverlaysUseCase useCase, AccessContextFactory accessContextFactory) {
        this.useCase = useCase;
        this.accessContextFactory = accessContextFactory;
    }

    record LimitsResponse(int memoryPages, long timeoutMillis, int maxInputBytes, int maxDeposits, long maxDepositBytes, int maxResultBytes) {}

    record OverlayResponse(String id, String version, int apiVersion, String signer, String wasmSha256, String description, LimitsResponse limits) {}

    record OverviewResponse(boolean enabled, List<OverlayResponse> installed, List<String> revokedKeys, List<String> revokedHashes) {}

    record RescanResponse(List<String> loaded, List<String> unchanged, List<String> removed, Map<String, String> rejected) {}

    record RevocationRequest(String kind, String value) {}

    record RevocationResponse(List<String> unloaded) {}

    @GetMapping("/api/overlays")
    OverviewResponse overlayOverview() {
        ManageOverlaysUseCase.Overview overview = useCase.overview();
        return new OverviewResponse(
                overview.enabled(),
                overview.installed().stream().map(OverlayAdminController::response).toList(),
                List.copyOf(overview.revoked().keys()),
                List.copyOf(overview.revoked().hashes()));
    }

    @PostMapping("/api/overlays/rescan")
    RescanResponse rescanOverlays(Authentication authentication) {
        String actor = accessContextFactory.user(authentication).userId();
        OverlayRescan result = useCase.rescan();
        SecurityAuditLog.overlayAdmin(actor, "rescan", result.loaded().size() + result.removed().size());
        return new RescanResponse(result.loaded(), result.unchanged(), result.removed(), new java.util.TreeMap<>(result.rejected()));
    }

    @DeleteMapping("/api/overlays/{id}")
    ResponseEntity<Void> unloadOverlay(@PathVariable("id") String id, Authentication authentication) {
        String actor = accessContextFactory.user(authentication).userId();
        useCase.unload(id);
        SecurityAuditLog.overlayAdmin(actor, "unload", 1);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/api/overlays/revocations")
    RevocationResponse revokeOverlay(@RequestBody RevocationRequest request, Authentication authentication) {
        if (request == null || request.kind() == null || request.value() == null) {
            throw new IllegalArgumentException("kind and value are required");
        }
        String actor = accessContextFactory.user(authentication).userId();
        List<String> unloaded = switch (request.kind()) {
            case "hash" -> useCase.revokeHash(request.value());
            case "key" -> useCase.revokeKey(request.value());
            default -> throw new IllegalArgumentException("kind must be hash or key");
        };
        SecurityAuditLog.overlayAdmin(actor, "revoke-" + request.kind(), unloaded.size());
        return new RevocationResponse(unloaded);
    }

    private static OverlayResponse response(OverlayManifest m) {
        OverlayLimits l = m.limits();
        return new OverlayResponse(m.id(), m.version(), m.apiVersion(), m.signer(), m.wasmSha256(), m.description(),
                new LimitsResponse(l.memoryPages(), l.timeoutMillis(), l.maxInputBytes(), l.maxDeposits(), l.maxDepositBytes(), l.maxResultBytes()));
    }

    @ExceptionHandler(ManageOverlaysUseCase.OverlaysDisabledException.class)
    ResponseEntity<Map<String, String>> disabled() {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", "overlays are disabled on this instance"));
    }

    @ExceptionHandler(ManageOverlaysUseCase.OverlayNotFoundException.class)
    ResponseEntity<Map<String, String>> notFound() {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "overlay not loaded"));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> invalid() {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("error", "invalid overlay request"));
    }

    @ExceptionHandler(ManageOverlaysUseCase.OverlayDirectoryUnavailableException.class)
    ResponseEntity<Map<String, String>> unavailable() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("error", "overlay directory unavailable"));
    }
}
