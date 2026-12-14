package be.myrmacta.infrastructure.web.connector;

import be.myrmacta.domain.connector.contract.ConnectorContract;
import be.myrmacta.domain.connector.contract.ContractDraft;
import be.myrmacta.domain.connector.model.ConnectorValidationException;
import be.myrmacta.domain.connector.contract.OpenApiImportResult;
import be.myrmacta.domain.connector.port.in.ImportOpenApiContractUseCase;
import be.myrmacta.domain.connector.port.in.ManageConnectorContractUseCase;
import be.myrmacta.infrastructure.config.TenantProperties;
import be.myrmacta.infrastructure.web.dossier.AccessContextFactory;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;

/**
 * Contrat d'une instance {@code http-rest} : catalogue d'opérations en JSON Schema (TODO §158, D-CONTRACT-ADMIN-API).
 * Écriture : {@code TENANT_ADMIN} + CSRF. Lecture : {@code TENANT_ADMIN} ou {@code WORKFLOW_ADMIN}.
 *
 * <p>Le corps est lu en octets, plafonné, puis relu <b>strictement</b> : un champ inconnu (faute de frappe dans
 * {@code responses}) est refusé au lieu d'être ignoré en silence.
 */
@RestController
@RequestMapping("/api/connectors/{id}/contract")
public class ConnectorContractController {

    /** Taille maximale du corps d'une révision. */
    static final int MAX_BODY_BYTES = 2 * 1024 * 1024;

    private final TenantProperties tenantProperties;
    private final ManageConnectorContractUseCase useCase;
    private final ImportOpenApiContractUseCase importUseCase;
    private final AccessContextFactory accessContextFactory;
    private final ObjectReader strictReader;

    public ConnectorContractController(
            TenantProperties tenantProperties,
            ManageConnectorContractUseCase useCase,
            ImportOpenApiContractUseCase importUseCase,
            AccessContextFactory accessContextFactory,
            ObjectMapper mapper) {
        this.tenantProperties = tenantProperties;
        this.useCase = useCase;
        this.importUseCase = importUseCase;
        this.accessContextFactory = accessContextFactory;
        this.strictReader = mapper.readerFor(ContractDraft.class).with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('TENANT_ADMIN','WORKFLOW_ADMIN')")
    public ContractResponse get(@PathVariable UUID id, Authentication authentication) {
        return ContractResponse.from(
                useCase.get(id, tenantProperties.id(), accessContextFactory.user(authentication)));
    }

    /** Nouvelle révision active ; avec {@code dryRun=true}, valide seulement. */
    @PutMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasRole('TENANT_ADMIN')")
    public Object replace(
            @PathVariable UUID id,
            @RequestParam(defaultValue = "false") boolean dryRun,
            @RequestBody byte[] body,
            Authentication authentication) {
        if (body.length > MAX_BODY_BYTES) {
            throw new ConnectorValidationException("contract: body exceeds " + MAX_BODY_BYTES + " bytes");
        }
        ContractDraft draft = read(body);
        var actor = accessContextFactory.user(authentication);
        if (dryRun) {
            useCase.validate(id, tenantProperties.id(), draft, actor);
            return Map.of(
                    "valid", true,
                    "operations", draft.operations().size(),
                    "exposedReadsRedefined", useCase.exposedReadsRedefinedBy(id, tenantProperties.id(), draft, actor));
        }
        return ContractResponse.from(useCase.replace(id, tenantProperties.id(), draft, actor));
    }

    /**
     * Importe un document OpenAPI 3.0/3.1 (JSON ou YAML, corps brut) : le contrat qui en est tiré est figé dans une nouvelle
     * révision. Avec {@code dryRun=true} (défaut), aperçu et rapport seulement : rien n'est enregistré. Le document n'est
     * jamais conservé, et aucune ressource externe n'est lue.
     */
    @PostMapping(path = "/import", consumes = MediaType.ALL_VALUE)
    @PreAuthorize("hasRole('TENANT_ADMIN')")
    public ImportResponse importOpenApi(
            @PathVariable UUID id,
            @RequestParam(defaultValue = "true") boolean dryRun,
            @RequestParam(required = false) String tag,
            @RequestParam(name = "operationId", required = false) List<String> operationIds,
            @RequestBody byte[] body,
            Authentication authentication) {
        if (body.length > MAX_BODY_BYTES) {
            throw new ConnectorValidationException("openapi: body exceeds " + MAX_BODY_BYTES + " bytes");
        }
        var actor = accessContextFactory.user(authentication);
        var ids = operationIds == null ? java.util.Set.<String>of() : new LinkedHashSet<>(operationIds);
        if (dryRun) {
            return ImportResponse.of(importUseCase.preview(id, tenantProperties.id(), body, tag, ids, actor), null, true);
        }
        var applied = importUseCase.apply(id, tenantProperties.id(), body, tag, ids, actor);
        return ImportResponse.of(applied.result(), applied.contract(), false);
    }

    @GetMapping("/revisions")
    @PreAuthorize("hasAnyRole('TENANT_ADMIN','WORKFLOW_ADMIN')")
    public List<RevisionSummary> revisions(@PathVariable UUID id, Authentication authentication) {
        return useCase.history(id, tenantProperties.id(), accessContextFactory.user(authentication)).stream()
                .map(RevisionSummary::from)
                .toList();
    }

    @GetMapping("/revisions/{revision}")
    @PreAuthorize("hasAnyRole('TENANT_ADMIN','WORKFLOW_ADMIN')")
    public ContractResponse revision(@PathVariable UUID id, @PathVariable int revision, Authentication authentication) {
        return ContractResponse.from(
                useCase.getRevision(id, tenantProperties.id(), revision, accessContextFactory.user(authentication)));
    }

    private ContractDraft read(byte[] body) {
        try {
            return strictReader.readValue(body);
        } catch (JacksonException e) {
            String message = e.getOriginalMessage() == null ? "invalid JSON" : e.getOriginalMessage();
            throw new ConnectorValidationException(
                    "contract: unreadable body (" + (message.length() > 300 ? message.substring(0, 300) : message) + ")");
        }
    }

    /** Révision complète. */
    public record ContractResponse(
            UUID instanceId,
            int revision,
            boolean active,
            String sha256,
            java.time.Instant createdAt,
            String createdBy,
            Map<String, Map<String, Object>> schemas,
            List<be.myrmacta.domain.connector.contract.ConnectorOperation> operations) {

        static ContractResponse from(ConnectorContract contract) {
            return new ContractResponse(
                    contract.instanceId(),
                    contract.revision(),
                    contract.active(),
                    contract.sha256(),
                    contract.createdAt(),
                    contract.createdBy(),
                    contract.schemas(),
                    contract.operations());
        }
    }

    /** Aperçu ou résultat d'un import : opérations reprises, écartées, avertissements. */
    public record ImportResponse(
            boolean dryRun,
            Integer revision,
            String sha256,
            List<OperationSummary> operations,
            List<OpenApiImportResult.SkippedOperation> skipped,
            List<String> warnings,
            int ignoredServers,
            int ignoredSecuritySchemes,
            int schemas) {

        static ImportResponse of(OpenApiImportResult result, ConnectorContract stored, boolean dryRun) {
            return new ImportResponse(
                    dryRun,
                    stored == null ? null : stored.revision(),
                    stored == null ? null : stored.sha256(),
                    result.draft().operations().stream()
                            .map(op -> new OperationSummary(op.operationId(), op.method(), op.pathTemplate(), op.summary()))
                            .toList(),
                    result.skipped(),
                    result.warnings(),
                    result.ignoredServers(),
                    result.ignoredSecuritySchemes(),
                    result.draft().schemas().size());
        }
    }

    public record OperationSummary(String operationId, String method, String pathTemplate, String summary) {}

    /** Ligne du journal des révisions. */
    public record RevisionSummary(
            int revision, boolean active, String sha256, java.time.Instant createdAt, String createdBy, int operations) {

        static RevisionSummary from(ConnectorContract contract) {
            return new RevisionSummary(
                    contract.revision(),
                    contract.active(),
                    contract.sha256(),
                    contract.createdAt(),
                    contract.createdBy(),
                    contract.operations().size());
        }
    }
}
