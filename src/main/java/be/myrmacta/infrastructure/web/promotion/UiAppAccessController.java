package be.myrmacta.infrastructure.web.promotion;

import be.myrmacta.domain.promotion.model.UiAppNotFoundException;
import be.myrmacta.domain.promotion.port.in.UiAppAccessUseCase;
import be.myrmacta.infrastructure.security.SecurityAuditLog;
import be.myrmacta.infrastructure.web.dossier.AccessContextFactory;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Administration de l'accès aux interfaces applicatives (§169, A3b.1) : réservée à l'administrateur du tenant. */
@RestController
@PreAuthorize("hasRole('TENANT_ADMIN')")
class UiAppAccessController {

    private final UiAppAccessUseCase useCase;
    private final AccessContextFactory accessContextFactory;

    UiAppAccessController(UiAppAccessUseCase useCase, AccessContextFactory accessContextFactory) {
        this.useCase = useCase;
        this.accessContextFactory = accessContextFactory;
    }

    record UiAppAccessResponse(String id, int version, List<String> groups) {}

    record UiAppAccessRequest(List<String> groups) {}

    @GetMapping("/api/ui-apps")
    List<UiAppAccessResponse> list() {
        return useCase.list().stream().map(UiAppAccessController::response).toList();
    }

    @PutMapping("/api/ui-apps/{id}/access")
    UiAppAccessResponse setAccess(@PathVariable("id") String id, @RequestBody UiAppAccessRequest request, Authentication authentication) {
        if (request == null || request.groups() == null) {
            throw new IllegalArgumentException("groups are required");
        }
        if (request.groups().size() > be.myrmacta.domain.promotion.port.in.UiAppAccessUseCase.MAX_GROUPS) {
            throw new IllegalArgumentException("too many groups");
        }
        String actor = accessContextFactory.user(authentication).userId();
        var updated = useCase.setGroups(id, new HashSet<>(request.groups()));
        SecurityAuditLog.uiAppAccess(actor, updated.appId(), updated.groups().size());
        return response(updated);
    }

    private static UiAppAccessResponse response(be.myrmacta.domain.promotion.model.UiAppAccess access) {
        return new UiAppAccessResponse(access.appId(), access.version(), access.groups().stream().sorted().toList());
    }

    @ExceptionHandler(UiAppNotFoundException.class)
    ResponseEntity<Map<String, String>> notFound() {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "ui app not found"));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> invalid(IllegalArgumentException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("error", "invalid ui app access request"));
    }
}
