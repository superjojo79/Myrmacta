package be.myrmacta.infrastructure.web.dossier;

import be.myrmacta.domain.dossier.model.DossierPermission;
import be.myrmacta.domain.dossier.port.in.ManageDossierTypeGroupAccessUseCase;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/dossier-types/{code}/group-acl")
@PreAuthorize("hasRole('TENANT_ADMIN')")
public class DossierTypeGroupAclController {

    private final ManageDossierTypeGroupAccessUseCase useCase;
    private final AccessContextFactory accessContextFactory;

    public DossierTypeGroupAclController(
            ManageDossierTypeGroupAccessUseCase useCase, AccessContextFactory accessContextFactory) {
        this.useCase = useCase;
        this.accessContextFactory = accessContextFactory;
    }

    @GetMapping
    public List<DossierTypeGroupAccessResponse> listDossierTypeGroupAccess(
            @PathVariable String code, Authentication authentication) {
        return useCase.list(code, accessContextFactory.user(authentication)).stream()
                .map(entry -> new DossierTypeGroupAccessResponse(entry.groupCode(), entry.permission()))
                .toList();
    }

    @PostMapping
    public ResponseEntity<Void> grantDossierTypeGroupAccess(
            @PathVariable String code,
            @RequestBody GrantDossierTypeGroupAccessRequest request,
            Authentication authentication) {
        if (request.groupCode() == null || request.groupCode().isBlank()) {
            throw new IllegalArgumentException("groupCode is required");
        }
        if (request.permission() == null) {
            throw new IllegalArgumentException("permission is required");
        }
        useCase.grant(code, request.groupCode(), request.permission(), accessContextFactory.user(authentication));
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/{groupCode}")
    public ResponseEntity<Void> revokeDossierTypeGroupAccess(
            @PathVariable String code, @PathVariable String groupCode, Authentication authentication) {
        useCase.revoke(code, groupCode, accessContextFactory.user(authentication));
        return ResponseEntity.noContent().build();
    }

    record GrantDossierTypeGroupAccessRequest(String groupCode, DossierPermission permission) {}

    record DossierTypeGroupAccessResponse(String groupCode, DossierPermission permission) {}
}
