package be.myrmacta.infrastructure.web.connector;

import be.myrmacta.domain.connector.model.ConnectorInstanceData;
import be.myrmacta.domain.connector.port.in.ManageConnectorInstanceUseCase;
import be.myrmacta.domain.connector.port.out.ConnectorCatalog;
import be.myrmacta.domain.mailroom.model.EboxPartitionCheck;
import be.myrmacta.domain.mailroom.port.out.EboxPartitionNotices;
import be.myrmacta.domain.mailroom.model.EboxMessageFailure;
import be.myrmacta.domain.mailroom.port.out.EboxReadJournal;
import be.myrmacta.infrastructure.config.TenantProperties;
import be.myrmacta.infrastructure.web.ListSorts;
import be.myrmacta.infrastructure.web.PageQueryParser;
import be.myrmacta.infrastructure.web.PageResponse;
import be.myrmacta.infrastructure.web.dossier.AccessContextFactory;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** CRUD administrateur des connecteurs (BFF Order 3, {@code TENANT_ADMIN} + CSRF). */
@RestController
@RequestMapping("/api/connectors")
@PreAuthorize("hasRole('TENANT_ADMIN')")
public class ConnectorAdminController {

    private final TenantProperties tenantProperties;
    private final ManageConnectorInstanceUseCase manageUseCase;
    private final ConnectorCatalog connectorCatalog;
    private final AccessContextFactory accessContextFactory;
    private final EboxPartitionNotices partitionNotices;
    private final EboxReadJournal eboxJournal;

    public ConnectorAdminController(
            TenantProperties tenantProperties,
            ManageConnectorInstanceUseCase manageUseCase,
            ConnectorCatalog connectorCatalog,
            AccessContextFactory accessContextFactory,
            EboxPartitionNotices partitionNotices,
            EboxReadJournal eboxJournal) {
        this.tenantProperties = tenantProperties;
        this.manageUseCase = manageUseCase;
        this.connectorCatalog = connectorCatalog;
        this.accessContextFactory = accessContextFactory;
        this.partitionNotices = partitionNotices;
        this.eboxJournal = eboxJournal;
    }

    @PostMapping
    public ResponseEntity<ConnectorResponse> create(
            @RequestBody CreateConnectorRequest request, Authentication authentication) {
        ConnectorInstanceData created = manageUseCase.create(
                new ManageConnectorInstanceUseCase.CreateCommand(
                        tenantProperties.id(),
                        request.name(),
                        request.connectorType(),
                        request.enabled() == null || request.enabled(),
                        request.config() == null ? Map.of() : request.config()),
                accessContextFactory.user(authentication));
        return ResponseEntity
                .created(URI.create("/api/connectors/" + created.id()))
                .body(respond(created));
    }

    @GetMapping
    public PageResponse<ConnectorResponse> list(
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size,
            @RequestParam(required = false) String sort,
            Authentication authentication) {
        var instances = manageUseCase.list(
                tenantProperties.id(),
                PageQueryParser.parse(page, size, sort, ListSorts.CONNECTORS),
                accessContextFactory.user(authentication));
        Map<UUID, EboxPartitionCheck> checks = partitionNotices.findByInstanceIds(
                instances.content().stream().map(ConnectorInstanceData::id).toList());
        return PageResponse.from(instances.map(data -> ConnectorResponse.from(data, connectorCatalog, checks.get(data.id()))));
    }

    /**
     * TODO §165 (D-EBOX-FAILURE) — messages eBox que cette instance n'arrive pas à prendre en charge. Réservé à
     * l'administration ; le motif est un code, pas le contenu du message.
     */
    @GetMapping("/{id}/ebox-failures")
    public List<EboxFailureResponse> eboxFailures(@PathVariable UUID id, Authentication authentication) {
        ConnectorInstanceData instance = manageUseCase.get(id, tenantProperties.id(), accessContextFactory.user(authentication));
        if (!"ebox-inbound".equals(instance.connectorType())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return eboxJournal.failures(tenantProperties.id(), id, 50).stream().map(EboxFailureResponse::from).toList();
    }

    public record EboxFailureResponse(String registryId, String messageId, int failureCount, Instant lastFailureAt, String reason) {
        static EboxFailureResponse from(EboxMessageFailure failure) {
            return new EboxFailureResponse(failure.registryId(), failure.messageId(), failure.failureCount(),
                    failure.lastFailureAt(), failure.reason());
        }
    }

    @GetMapping("/{id}")
    public ConnectorResponse get(@PathVariable UUID id, Authentication authentication) {
        return respond(manageUseCase.get(id, tenantProperties.id(), accessContextFactory.user(authentication)));
    }

    @PatchMapping("/{id}")
    public ConnectorResponse update(
            @PathVariable UUID id, @RequestBody UpdateConnectorRequest request, Authentication authentication) {
        if (request == null) {
            throw new IllegalArgumentException("Request body is required");
        }
        ConnectorInstanceData updated = manageUseCase.update(
                new ManageConnectorInstanceUseCase.UpdateCommand(
                        id,
                        tenantProperties.id(),
                        request.name(),
                        request.enabled(),
                        request.config(),
                        Boolean.TRUE.equals(request.restore())),
                accessContextFactory.user(authentication));
        return respond(updated);
    }

    private ConnectorResponse respond(ConnectorInstanceData data) {
        return ConnectorResponse.from(data, connectorCatalog, partitionNotices.find(data.id()).orElse(null));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> softDelete(@PathVariable UUID id, Authentication authentication) {
        manageUseCase.softDelete(id, tenantProperties.id(), accessContextFactory.user(authentication));
        return ResponseEntity.noContent().build();
    }

}
