package be.myrmacta.infrastructure.mcp.tool;

import be.myrmacta.domain.connector.contract.ConnectorContract;
import be.myrmacta.domain.connector.contract.ContractDraft;
import be.myrmacta.domain.connector.contract.OpenApiImportResult;
import be.myrmacta.domain.connector.model.ConnectorValidationException;
import be.myrmacta.domain.connector.port.in.ImportOpenApiContractUseCase;
import be.myrmacta.domain.connector.port.in.ManageConnectorContractUseCase;
import be.myrmacta.domain.dossier.model.AccessContext;
import be.myrmacta.infrastructure.config.TenantProperties;
import be.myrmacta.infrastructure.mcp.McpAccessContextFactory;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;

/**
 * Gestion du contrat d'une instance {@code http-rest} par MCP (TODO §158, D-CONTRACT-DESIGN-AID) : lecture de la révision
 * active ou d'une ancienne, journal des révisions, pose d'une révision (JSON Schema) et import OpenAPI. Mêmes règles et
 * mêmes droits que l'API d'administration : tout passe par les cas d'usage, rien n'est écrit sans validation, et un import ne
 * lit aucune ressource externe. Aucun appel au service REST n'est fait.
 */
@Component
public class ConnectorContractTool {

    private final ManageConnectorContractUseCase contracts;
    private final ImportOpenApiContractUseCase importer;
    private final TenantProperties tenantProperties;
    private final McpAccessContextFactory accessContextFactory;
    private final ObjectMapper mapper;
    private final ObjectReader strictReader;

    public ConnectorContractTool(
            ManageConnectorContractUseCase contracts,
            ImportOpenApiContractUseCase importer,
            TenantProperties tenantProperties,
            McpAccessContextFactory accessContextFactory,
            ObjectMapper mapper) {
        this.contracts = Objects.requireNonNull(contracts, "contracts");
        this.importer = Objects.requireNonNull(importer, "importer");
        this.tenantProperties = Objects.requireNonNull(tenantProperties, "tenantProperties");
        this.accessContextFactory = Objects.requireNonNull(accessContextFactory, "accessContextFactory");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
        this.strictReader = mapper
                .readerFor(ContractDraft.class)
                .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    }

    @McpTool(
            name = "get_connector_contract",
            description = "Read the contract (JSON Schema operations) of an http-rest connector instance: the active "
                    + "revision, or a given revision number. Returns revision, sha256, author, schemas and operations.")
    public Map<String, Object> getConnectorContract(
            @McpToolParam(required = true, description = "Connector instance id (UUID)") String instanceId,
            @McpToolParam(required = false, description = "Revision number; absent: the active revision") Integer revision) {
        UUID id = UUID.fromString(instanceId);
        AccessContext.User actor = accessContextFactory.currentActor();
        ConnectorContract contract = revision == null
                ? contracts.get(id, tenantProperties.id(), actor)
                : contracts.getRevision(id, tenantProperties.id(), revision, actor);
        Map<String, Object> view = summary(contract);
        view.put("schemas", contract.content().schemas());
        view.put("operations", contract.content().operations());
        return view;
    }

    @McpTool(
            name = "list_connector_contract_revisions",
            description = "List the revisions of the contract of an http-rest connector instance, most recent first "
                    + "(revision, active, sha256, author, date, operation count).")
    public Map<String, Object> listConnectorContractRevisions(
            @McpToolParam(required = true, description = "Connector instance id (UUID)") String instanceId) {
        List<Map<String, Object>> rows = contracts
                .history(UUID.fromString(instanceId), tenantProperties.id(), accessContextFactory.currentActor())
                .stream()
                .map(contract -> {
                    Map<String, Object> row = summary(contract);
                    row.put("operations", contract.content().operations().size());
                    return row;
                })
                .toList();
        return Map.of("revisions", rows);
    }

    @McpTool(
            name = "define_connector_contract",
            description = "Set a new active revision of the contract of an http-rest connector instance from a contract "
                    + "object {schemas?: {Name: JSON Schema}, operations: [{operationId, method, pathTemplate, summary?, "
                    + "pathParams?, query?, headers?, requestBody?: {contentType, schema, required?}, responses?: {status: "
                    + "{contentType, schema}}}]}. Schemas use a restricted JSON Schema subset; $ref only as "
                    + "#/schemas/Name. Previous revisions stay readable. dryRun=true validates without storing and lists exposedReadsRedefined: the operations exposed to the "
                    + "application interface that this contract would redefine.")
    public Map<String, Object> defineConnectorContract(
            @McpToolParam(required = true, description = "Connector instance id (UUID)") String instanceId,
            @McpToolParam(required = true, description = "The contract: {schemas?, operations}") Map<String, Object> contract,
            @McpToolParam(required = false, description = "Validate without storing; default false") Boolean dryRun) {
        UUID id = UUID.fromString(instanceId);
        AccessContext.User actor = accessContextFactory.currentActor();
        ContractDraft draft = read(contract);
        if (Boolean.TRUE.equals(dryRun)) {
            contracts.validate(id, tenantProperties.id(), draft, actor);
            return Map.of("dryRun", true, "valid", true, "operations", draft.operations().size(),
                    "exposedReadsRedefined", contracts.exposedReadsRedefinedBy(id, tenantProperties.id(), draft, actor));
        }
        ConnectorContract stored = contracts.replace(id, tenantProperties.id(), draft, actor);
        Map<String, Object> view = summary(stored);
        view.put("dryRun", false);
        view.put("operations", stored.content().operations().size());
        return view;
    }

    @McpTool(
            name = "import_openapi_contract",
            description = "Import an OpenAPI 3.0/3.1 document (JSON or YAML text, 2 MiB max) as the contract of an http-rest "
                    + "connector instance. dryRun defaults to TRUE: returns the operations that would be imported, the "
                    + "ones skipped (with reason) and warnings, and stores nothing; call again with dryRun=false to freeze "
                    + "a new revision. Optional filters: tag, operationIds. servers and securitySchemes are ignored "
                    + "(URL and secrets stay in the instance config); remote $ref are refused; nothing is fetched.")
    public Map<String, Object> importOpenApiContract(
            @McpToolParam(required = true, description = "Connector instance id (UUID)") String instanceId,
            @McpToolParam(required = true, description = "The OpenAPI document, as JSON or YAML text") String document,
            @McpToolParam(required = false, description = "Keep only operations carrying this tag") String tag,
            @McpToolParam(required = false, description = "Keep only these operationIds") List<String> operationIds,
            @McpToolParam(required = false, description = "Preview only (default true); false stores a revision")
                    Boolean dryRun) {
        UUID id = UUID.fromString(instanceId);
        AccessContext.User actor = accessContextFactory.currentActor();
        byte[] bytes = document == null ? new byte[0] : document.getBytes(StandardCharsets.UTF_8);
        var ids = operationIds == null ? java.util.Set.<String>of() : new LinkedHashSet<>(operationIds);
        boolean preview = dryRun == null || dryRun;
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("dryRun", preview);
        if (preview) {
            report(view, importer.preview(id, tenantProperties.id(), bytes, tag, ids, actor));
            return view;
        }
        var applied = importer.apply(id, tenantProperties.id(), bytes, tag, ids, actor);
        view.putAll(summary(applied.contract()));
        report(view, applied.result());
        return view;
    }

    private static void report(Map<String, Object> view, OpenApiImportResult result) {
        view.put(
                "operations",
                result.draft().operations().stream()
                        .map(op -> {
                            Map<String, Object> row = new LinkedHashMap<>();
                            row.put("operationId", op.operationId());
                            row.put("method", op.method());
                            row.put("pathTemplate", op.pathTemplate());
                            row.put("summary", op.summary());
                            return row;
                        })
                        .toList());
        view.put("schemas", result.draft().schemas().size());
        view.put("skipped", result.skipped());
        view.put("warnings", result.warnings());
        view.put("ignoredServers", result.ignoredServers());
        view.put("ignoredSecuritySchemes", result.ignoredSecuritySchemes());
    }

    private static Map<String, Object> summary(ConnectorContract contract) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("revision", contract.revision());
        view.put("active", contract.active());
        view.put("sha256", contract.sha256());
        view.put("createdBy", contract.createdBy());
        view.put("createdAt", contract.createdAt().toString());
        return view;
    }

    private ContractDraft read(Map<String, Object> contract) {
        if (contract == null) {
            throw new ConnectorValidationException("contract: required");
        }
        try {
            return strictReader.readValue(mapper.writeValueAsBytes(contract));
        } catch (JacksonException e) {
            String message = e.getOriginalMessage() == null ? "invalid contract" : e.getOriginalMessage();
            throw new ConnectorValidationException(
                    "contract: unreadable (" + (message.length() > 300 ? message.substring(0, 300) : message) + ")");
        }
    }
}
